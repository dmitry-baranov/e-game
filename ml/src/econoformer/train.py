"""Reproducible supervised training, held-out seed evaluation and ablations."""
import argparse
import hashlib
import json
from pathlib import Path
import random
import numpy as np
import torch
from torch import nn
from torch.utils.data import DataLoader
from .data import read_rows, split_rows, BotDataset, RankPairs, TARGETS
from . import SCHEMA_VERSION, ENGINE_VERSION
from .model import EconoFormer

def move(b,device):
    return {k:v.to(device,non_blocking=True) for k,v in b.items()}

def loss_fn(pred,y,mean,std):
    reg = nn.functional.smooth_l1_loss(pred[:,:3],(y[:,:3]-mean)/std)
    risk = nn.functional.binary_cross_entropy_with_logits(pred[:,3],y[:,3])
    return reg + risk

def rank_loss(model, winner, loser, device):
    winner = move(winner, device)
    state = model.encode_state(winner)
    competitors = model.competitor_tokens(winner)
    good = model.score(state, winner["action"], competitors)[:, 1]
    bad = model.score(state, loser.to(device), competitors)[:, 1]
    margin = good - bad
    return nn.functional.softplus(-margin).mean(), (margin > 0).float().mean()


def rank_metrics(model, loader, device):
    model.eval()
    loss_total = correct_total = 0.0
    with torch.inference_mode():
        for winner, loser in loader:
            loss, correct = rank_loss(model, winner, loser, device)
            loss_total += float(loss) * len(loser)
            correct_total += float(correct) * len(loser)
    return {"pair_loss": loss_total / len(loader.dataset),
            "pair_accuracy": correct_total / len(loader.dataset)}


def evaluate(model,loader,device,mean,std):
    model.eval()
    true,preds=[],[]
    total=0.
    with torch.inference_mode():
        for b,y in loader:
            y=y.to(device)
            p=model(move(b,device))
            total+=float(loss_fn(p,y,mean,std))*len(y)
            out=torch.cat([(p[:,:3]*std+mean),p[:,3:].sigmoid()],dim=1)
            out[:,0].clamp_(min=0)
            out[:,2].clamp_(min=0)
            true.append(y.cpu().numpy())
            preds.append(out.cpu().numpy())
    y,p=np.concatenate(true),np.concatenate(preds)
    err=p-y
    return {"loss":total/len(y),"n":len(y),
            "mae":dict(zip(TARGETS[:3],np.abs(err[:,:3]).mean(0).tolist())),
            "rmse":dict(zip(TARGETS[:3],np.sqrt((err[:,:3]**2).mean(0)).tolist())),
            "risk_brier":float((err[:,3]**2).mean()),"risk_prevalence":float(y[:,3].mean()),
            "risk_mean_prediction":float(p[:,3].mean())}

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--data",default="data/bots.jsonl")
    ap.add_argument("--out",default="artifacts/full")
    ap.add_argument("--variant",choices=["full","pooled","no_history","no_competitors","action_attention"],default="full")
    ap.add_argument("--objective", choices=["forecast", "rank"], default="forecast",
                    help="rank adds pairwise learning on matched alternative rollouts")
    ap.add_argument("--width",type=int,default=64)
    ap.add_argument("--batch-size",type=int,default=64)
    ap.add_argument("--epochs",type=int,default=30)
    ap.add_argument("--patience",type=int,default=6)
    ap.add_argument("--lr",type=float,default=3e-4)
    ap.add_argument("--seed",type=int,default=42)
    ap.add_argument("--device",choices=["auto","cpu","cuda"],default="auto")
    ap.add_argument("--amp",action="store_true",help="BF16 autocast on supported CUDA devices")
    args=ap.parse_args()
    if min(args.batch_size,args.epochs,args.patience,args.width)<=0:
        ap.error("positive sizes required")
    random.seed(args.seed); np.random.seed(args.seed); torch.manual_seed(args.seed)
    if torch.cuda.is_available(): torch.cuda.manual_seed_all(args.seed)
    device=torch.device(("cuda" if torch.cuda.is_available() else "cpu") if args.device=="auto" else args.device)
    if device.type=="cuda" and not torch.cuda.is_available():
        raise RuntimeError("CUDA unavailable: install compatible PyTorch and driver")
    amp=args.amp and device.type=="cuda" and torch.cuda.is_bf16_supported()
    if args.amp and not amp: print("BF16 unavailable, using FP32")
    if device.type=="cuda": torch.cuda.reset_peak_memory_stats()
    rows=read_rows(args.data)
    train,val,test=split_rows(rows,args.seed)
    y=torch.tensor([r["target"][:3] for r in train],dtype=torch.float32)
    mean=y.mean(0).to(device)
    std=y.std(0,unbiased=False).clamp(min=1.).to(device)
    loaders=[DataLoader(BotDataset(r),batch_size=args.batch_size,shuffle=i==0,
                        pin_memory=device.type=="cuda") for i,r in enumerate((train,val,test))]
    pair_loaders = None
    if args.objective == "rank":
        pair_loaders = [DataLoader(RankPairs(rows), batch_size=args.batch_size, shuffle=i == 0)
                        for i, rows in enumerate((train, val, test))]
    trained_stages = sorted({r["snapshot"]["opened"] for r in train})
    model=EconoFormer(args.width,args.variant).to(device)
    opt=torch.optim.AdamW(model.parameters(),lr=args.lr)
    out=Path(args.out); out.mkdir(parents=True,exist_ok=True)
    ckpt=out/"model.pt"
    best=float("inf"); stale=0; history=[]
    print("device",device,"parameters",sum(p.numel() for p in model.parameters()),"splits",list(map(len,(train,val,test))))
    for epoch in range(1,args.epochs+1):
        model.train(); total=0.
        for b,y in loaders[0]:
            y=y.to(device); opt.zero_grad(set_to_none=True)
            with torch.autocast(device_type=device.type,dtype=torch.bfloat16,enabled=amp):
                p=model(move(b,device))
                loss=loss_fn(p.float(),y,mean,std)
            if not torch.isfinite(loss): raise RuntimeError("Non-finite loss")
            loss.backward(); nn.utils.clip_grad_norm_(model.parameters(),1.)
            opt.step(); total+=float(loss.detach())*len(y)
        if pair_loaders is not None:
            for winner, loser in pair_loaders[0]:
                opt.zero_grad(set_to_none=True)
                ranking_loss, _ = rank_loss(model, winner, loser, device)
                if not torch.isfinite(ranking_loss):
                    raise RuntimeError("Non-finite ranking loss")
                ranking_loss.backward()
                nn.utils.clip_grad_norm_(model.parameters(), 1.)
                opt.step()
        metrics=evaluate(model,loaders[1],device,mean,std)
        selection_loss = metrics["loss"]
        if pair_loaders is not None:
            metrics.update(rank_metrics(model, pair_loaders[1], device))
            selection_loss += metrics["pair_loss"]
        record={"epoch":epoch,"train_loss":total/len(train),"validation":metrics}
        history.append(record); print(json.dumps(record),flush=True)
        if selection_loss < best:
            best=selection_loss; stale=0
            torch.save({"schema_version":SCHEMA_VERSION,"engine_version":ENGINE_VERSION,
                        "trained_stages":trained_stages,"objective":args.objective,"config":{"width":args.width,"variant":args.variant},
                        "state_dict":model.state_dict(),"mean":mean.cpu(),"std":std.cpu(),"epoch":epoch},ckpt)
        else:
            stale+=1
            if stale>=args.patience: break
    saved=torch.load(ckpt,map_location=device,weights_only=True)
    model.load_state_dict(saved["state_dict"])
    # Test set is used only after checkpoint selection.
    with open(args.data, "rb") as source:
        dataset_hash = hashlib.file_digest(source, "sha256").hexdigest()
    report={"config":vars(args),"dataset_sha256":dataset_hash,"trained_stages":trained_stages,
            "parameters":sum(p.numel() for p in model.parameters()),"best_epoch":saved["epoch"],
            "splits":{name:{"rows":len(r),"seeds":sorted({int(x["seed"]) for x in r})}
                      for name,r in zip(("train","validation","test"),(train,val,test))},
            "history":history,"test":evaluate(model,loaders[2],device,mean,std),
            "peak_cuda_allocated_bytes":torch.cuda.max_memory_allocated() if device.type=="cuda" else None,
            "torch_version":torch.__version__}
    if pair_loaders is not None:
        report["test"].update(rank_metrics(model, pair_loaders[2], device))
    (out/"report.json").write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding="utf-8")
    print(json.dumps(report["test"],indent=2),flush=True)

if __name__=="__main__":
    main()

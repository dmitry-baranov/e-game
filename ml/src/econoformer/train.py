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
    loss = reg + risk
    if pred.shape[1] == 13:
        loss = loss + pinball(pred[:, 4:].reshape(-1, 3, 3), (y[:, :3] - mean) / std)
    return loss

def pinball(pred, target):
    tau = pred.new_tensor([.1, .5, .9])
    error = target.unsqueeze(-1) - pred
    return torch.maximum(tau * error, (tau - 1) * error).mean()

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
    true,preds,quantiles=[],[],[]
    total=0.
    with torch.inference_mode():
        for b,y in loader:
            y=y.to(device)
            p=model(move(b,device))
            total+=float(loss_fn(p,y,mean,std))*len(y)
            out=torch.cat([(p[:,:3]*std+mean),p[:,3:4].sigmoid()],dim=1)
            out[:,0].clamp_(min=0)
            out[:,2].clamp_(min=0)
            if p.shape[1] == 13:
                q = p[:, 4:].reshape(-1, 3, 3) * std[None, :, None] + mean[None, :, None]
                q[:, (0, 2), :] = q[:, (0, 2), :].clamp(min=0)
                quantiles.append(q.cpu().numpy())
            true.append(y.cpu().numpy())
            preds.append(out.cpu().numpy())
    y,p=np.concatenate(true),np.concatenate(preds)
    err=p-y
    metrics = {"loss":total/len(y),"n":len(y),
            "mae":dict(zip(TARGETS[:3],np.abs(err[:,:3]).mean(0).tolist())),
            "rmse":dict(zip(TARGETS[:3],np.sqrt((err[:,:3]**2).mean(0)).tolist())),
            "risk_brier":float((err[:,3]**2).mean()),"risk_prevalence":float(y[:,3].mean()),
            "risk_mean_prediction":float(p[:,3].mean())}
    ss_res = (err[:,:3]**2).sum(0)
    ss_tot = ((y[:,:3] - y[:,:3].mean(0))**2).sum(0)
    metrics["r2"] = {name: float(1 - res / tot) if tot > 0 else None
                     for name, res, tot in zip(TARGETS[:3], ss_res, ss_tot)}
    if quantiles:
        q = np.concatenate(quantiles)
        errors = y[:, :3, None] - q
        tau = np.array([.1, .5, .9])
        metrics["quantiles"] = {name: {
            "pinball": np.maximum(tau * errors[:, i], (tau-1)*errors[:, i]).mean(0).tolist(),
            "coverage_p10_p90": float(((y[:, i]>=q[:, i, 0]) & (y[:, i]<=q[:, i, 2])).mean()),
            "interval_width": float((q[:, i, 2]-q[:, i, 0]).mean())
        } for i, name in enumerate(TARGETS[:3])}
    return metrics

def naive_metrics(train_targets, rows):
    """Constant train means and risk prevalence: a simple reference, not a policy."""
    y = np.asarray([r["target"] for r in rows], dtype=np.float64)
    err = train_targets.mean(axis=0) - y
    return {"n": len(y),
            "mae": dict(zip(TARGETS[:3], np.abs(err[:,:3]).mean(0).tolist())),
            "rmse": dict(zip(TARGETS[:3], np.sqrt((err[:,:3]**2).mean(0)).tolist())),
            "risk_brier": float((err[:,3]**2).mean())}


def iql_epoch(agent, loader, device, optimizer=None):
    agent.train(optimizer is not None)
    totals = np.zeros(3)
    with torch.set_grad_enabled(optimizer is not None):
        for b, nxt, reward, elapsed, terminal in loader:
            losses = agent.losses(move(b, device), move(nxt, device), reward.to(device),
                                  elapsed.to(device), terminal.to(device))
            loss = sum(losses)
            if not torch.isfinite(loss):
                raise RuntimeError("Non-finite IQL loss")
            if optimizer is not None:
                optimizer.zero_grad(set_to_none=True)
                loss.backward()
                nn.utils.clip_grad_norm_(agent.parameters(), 1.)
                optimizer.step()
                agent.update_target()
            totals += np.array([float(x.detach()) for x in losses]) * len(reward)
    return dict(zip(("q_loss", "value_loss", "policy_loss"), (totals / len(loader.dataset)).tolist()))


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--data",default="data/bots.jsonl")
    ap.add_argument("--out",default="artifacts/v1")
    ap.add_argument("--variant",choices=["basic","full","pooled","no_history","no_competitors","action_attention"],default="basic")
    ap.add_argument("--objective", choices=["policy", "forecast", "rank"], default="policy",
                    help="policy is direct recommendation; forecast/rank are legacy research baselines")
    ap.add_argument("--version", choices=["v1","v2","v3","v4"], help="direct policy version")
    ap.add_argument("--weight-decay",type=float,default=.01, help="AdamW regularization for direct policies")
    ap.add_argument("--uniform-weights",action="store_true",help="ordinary BC baseline (V1–V3)")
    ap.add_argument("--risk-penalty", type=float, default=2.0)
    ap.add_argument("--policy-temperature", type=float, default=1.0)
    ap.add_argument("--iql", action="store_true", help="train an independent offline IQL policy alongside forecast")
    ap.add_argument("--gamma", type=float, default=.99, help="discount per game day")
    ap.add_argument("--expectile", type=float, default=.7)
    ap.add_argument("--beta", type=float, default=3.)
    ap.add_argument("--quantiles", action="store_true", help="add ordered P10/P50/P90 heads")
    ap.add_argument("--width",type=int,default=64)
    ap.add_argument("--batch-size",type=int,default=64)
    ap.add_argument("--epochs",type=int,default=30)
    ap.add_argument("--patience",type=int,default=6)
    ap.add_argument("--lr",type=float,default=3e-4)
    ap.add_argument("--seed",type=int,default=42,help="model initialization and batch shuffle seed")
    ap.add_argument("--split-seed",type=int,default=42,help="fixed game-group split seed (independent of model seed)")
    ap.add_argument("--validation-only",action="store_true",help="skip test metrics during hyperparameter search")
    ap.add_argument("--device",choices=["auto","cpu","cuda"],default="auto")
    ap.add_argument("--amp",action="store_true",help="BF16 autocast on supported CUDA devices")
    args=ap.parse_args()
    if min(args.batch_size,args.epochs,args.patience,args.width)<=0:
        ap.error("positive sizes required")
    if not 0 < args.gamma <= 1 or not 0 < args.expectile < 1 or args.beta <= 0:
        ap.error("invalid IQL hyperparameters")
    if not np.isfinite(args.risk_penalty) or args.risk_penalty < 0 or not np.isfinite(args.policy_temperature) or args.policy_temperature <= 0:
        ap.error("invalid policy risk penalty or temperature")
    if not np.isfinite(args.weight_decay) or args.weight_decay < 0:
        ap.error("weight decay must be finite and nonnegative")
    if args.uniform_weights and (args.objective != "policy" or args.iql or args.version == "v4"):
        ap.error("uniform weights are for supervised direct policies V1–V3")
    if args.objective != "policy" and args.version is not None:
        ap.error("--version is for direct policy training")
    if args.objective == "policy" and args.iql and args.version not in (None, "v4"):
        ap.error("IQL is V4 only")
    if args.iql and args.objective == "rank":
        ap.error("IQL requires factual trajectory data, not alternative ranking data")
    random.seed(args.seed); np.random.seed(args.seed); torch.manual_seed(args.seed)
    if torch.cuda.is_available(): torch.cuda.manual_seed_all(args.seed)
    device=torch.device(("cuda" if torch.cuda.is_available() else "cpu") if args.device=="auto" else args.device)
    if device.type=="cuda" and not torch.cuda.is_available():
        raise RuntimeError("CUDA unavailable: install compatible PyTorch and driver")
    amp=args.amp and device.type=="cuda" and torch.cuda.is_bf16_supported()
    if args.amp and not amp: print("BF16 unavailable, using FP32")
    if device.type=="cuda": torch.cuda.reset_peak_memory_stats()
    rows=read_rows(args.data)
    train,val,test=split_rows(rows,args.split_seed)
    if args.objective == "policy":
        if args.amp: print("Direct policy training uses FP32; --amp applies only to legacy forecasts")
        from .policy_train import fit
        fit(args, train, val, test, device)
        return
    train_targets = np.asarray([r["target"] for r in train], dtype=np.float64)
    y=torch.tensor(train_targets[:,:3],dtype=torch.float32)
    mean=y.mean(0).to(device)
    std=y.std(0,unbiased=False).clamp(min=1.).to(device)
    loaders=[DataLoader(BotDataset(r),batch_size=args.batch_size,shuffle=i==0,
                        pin_memory=device.type=="cuda") for i,r in enumerate((train,val,test))]
    pair_loaders = None
    if args.objective == "rank":
        pair_loaders = [DataLoader(RankPairs(rows), batch_size=args.batch_size, shuffle=i == 0)
                        for i, rows in enumerate((train, val, test))]
    trained_stages = sorted({r["snapshot"]["opened"] for r in train})
    model=EconoFormer(args.width,args.variant,quantiles=args.quantiles,
                       version="v4" if args.iql else None).to(device)
    opt=torch.optim.AdamW(model.parameters(),lr=args.lr)
    agent = agent_opt = transition_loaders = iql_config = None
    if args.iql:
        from econoformer_v4.iql import IQL, Transitions

        transition_loaders = [DataLoader(Transitions(r), batch_size=args.batch_size, shuffle=i==0)
                              for i, r in enumerate((train, val, test))]
        reward_scale = max(1., float(np.mean([abs(r["reward"]) for r in transition_loaders[0].dataset.rows])))
        iql_config = dict(width=args.width, variant=args.variant, reward_scale=reward_scale,
                          gamma=args.gamma, expectile=args.expectile, beta=args.beta)
        agent = IQL(**iql_config).to(device)
        agent_opt = torch.optim.AdamW((p for p in agent.parameters() if p.requires_grad), lr=args.lr)
        iql_stages = sorted({r["snapshot"]["opened"] for r in transition_loaders[0].dataset.rows})
    out=Path(args.out); out.mkdir(parents=True,exist_ok=True)
    ckpt=out/"model.pt"
    best=float("inf"); stale=0; history=[]; best_iql=float("inf"); iql_state=None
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
        if agent is not None:
            metrics["iql_train"] = iql_epoch(agent, transition_loaders[0], device, agent_opt)
            metrics["iql_validation"] = iql_epoch(agent, transition_loaders[1], device)
            # Diagnostic selection proxy only; policy quality requires held-out gameplay.
            proxy = metrics["iql_validation"]["q_loss"] + metrics["iql_validation"]["value_loss"]
            if proxy < best_iql:
                best_iql = proxy
                iql_state = {k: v.detach().cpu().clone() for k, v in agent.state_dict().items()}
                iql_best_epoch = epoch
        selection_loss = metrics["loss"]
        if pair_loaders is not None:
            metrics.update(rank_metrics(model, pair_loaders[1], device))
            selection_loss += metrics["pair_loss"]
        record={"epoch":epoch,"train_loss":total/len(train),"validation":metrics}
        history.append(record); print(json.dumps(record),flush=True)
        if selection_loss < best:
            best=selection_loss; stale=0
            torch.save({"schema_version":SCHEMA_VERSION,"engine_version":ENGINE_VERSION,
                        "trained_stages":trained_stages,"objective":args.objective,"config":{"width":args.width,"variant":args.variant,"quantiles":args.quantiles,"version":model.version},
                        "state_dict":model.state_dict(),"mean":mean.cpu(),"std":std.cpu(),"epoch":epoch},ckpt)
        else:
            stale+=1
            if stale>=args.patience and agent is None: break
    saved=torch.load(ckpt,map_location=device,weights_only=True)
    model.load_state_dict(saved["state_dict"])
    if agent is not None:
        agent.load_state_dict(iql_state)
        saved.update(iql_config=iql_config, iql_state_dict=iql_state,
                     iql_best_epoch=iql_best_epoch, iql_trained_stages=iql_stages)
        torch.save(saved, ckpt)
    # Test metrics remain hidden during tuning; final runs use a fixed configuration.
    with open(args.data, "rb") as source:
        dataset_hash = hashlib.file_digest(source, "sha256").hexdigest()
    report={"config":vars(args),"dataset_sha256":dataset_hash,"trained_stages":trained_stages,
            "model_version":model.version,"parameters":sum(p.numel() for p in model.parameters()),"best_epoch":saved["epoch"],
            "splits":{name:{"rows":len(r),"seeds":sorted({int(x["seed"]) for x in r})}
                      for name,r in zip(("train","validation","test"),(train,val,test))},
            "history":history,"validation":evaluate(model,loaders[1],device,mean,std),
            "naive_validation":naive_metrics(train_targets, val),
            "peak_cuda_allocated_bytes":torch.cuda.max_memory_allocated() if device.type=="cuda" else None,
            "torch_version":torch.__version__}
    if agent is not None:
        report["iql"] = {"config": iql_config, "best_epoch": iql_best_epoch,
                         "transition_counts": [len(x.dataset) for x in transition_loaders],
                         "transition_excluded": [len(r)-len(loader.dataset) for r, loader in
                                                 zip((train, val, test), transition_loaders)],
                         "trainable_parameters": sum(p.numel() for p in agent.parameters() if p.requires_grad),
                         "selection": "validation Q+V loss; not policy performance"}
    if pair_loaders is not None:
        report["validation"].update(rank_metrics(model, pair_loaders[1], device))
    if not args.validation_only:
        report["test"] = evaluate(model,loaders[2],device,mean,std)
        report["naive_test"] = naive_metrics(train_targets, test)
        if agent is not None:
            report["iql"]["test_diagnostics"] = iql_epoch(agent, transition_loaders[2], device)
        if pair_loaders is not None:
            report["test"].update(rank_metrics(model, pair_loaders[2], device))
    (out/"report.json").write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding="utf-8")
    print(json.dumps(report["validation" if args.validation_only else "test"],indent=2),flush=True)

if __name__=="__main__":
    main()


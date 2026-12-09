"""Reproducible V1 research: audit, compare, tune, final evaluation and dashboards."""
import argparse
import hashlib
import json
import math
import os
import subprocess
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np
from econoformer.data import OWN, MARKET, ACTION, TARGETS, read_rows, split_rows, encode
from econoformer.policy import FIELDS, INDICES, fit_action_stats, decode_plan
from econoformer.score import Recommender


def write_json(path, obj):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_suffix(path.suffix + ".tmp")
    temp.write_text(json.dumps(obj, ensure_ascii=False, indent=2, allow_nan=False), encoding="utf-8")
    temp.replace(path)


def read_json(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def digest(path):
    with open(path, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def finite(value):
    try:
        x = float(value)
        return x if math.isfinite(x) else None
    except (ValueError, TypeError, OverflowError):
        return None


def stats(values):
    data = [x for v in values if (x := finite(v)) is not None]
    if not data:
        return {"n": 0, "missing": len(values), "outliers_iqr": 0}
    a = np.asarray(data, dtype=float)
    p = np.percentile(a, [0, 1, 25, 50, 75, 99, 100])
    iqr = p[4] - p[2]
    counts, edges = np.histogram(a, bins=30)
    return dict(n=len(a), missing=len(values)-len(a), mean=float(a.mean()), std=float(a.std()),
                **dict(zip(("min","p01","p25","median","p75","p99","max"), p.tolist())),
                outliers_iqr=int(((a < p[2]-1.5*iqr) | (a > p[4]+1.5*iqr)).sum()),
                histogram=[{"lo":float(lo),"hi":float(hi),"count":int(n)}
                           for lo,hi,n in zip(edges,edges[1:],counts)])


def audit(data, out, split_seed=42):
    rows = read_rows(data)
    train, val, test = split_rows(rows, split_seed)
    # Never inspect held-out feature/target distributions during model selection.
    report = {"dataset_sha256":digest(data), "split_seed":split_seed,
              "splits":{k:{"rows":len(v),"seeds":sorted({int(r["seed"]) for r in v})}
                        for k,v in zip(("train","validation","test"),(train,val,test))},
              "groups":{}}
    for name, subset in (("train",train),("validation",val)):
        for stage in (False,True):
            group = [r for r in subset if r["snapshot"]["opened"] is stage]
            if not group:
                continue
            # Use the real encoder to reject malformed actions/snapshots before training.
            for row in group:
                encode(row["snapshot"],row["action"])
            fields = {f"state.{k}":[r["snapshot"].get(k) for r in group] for k in OWN+MARKET}
            fields.update({f"action.{k}":[r["action"].get(k) for r in group] for k in ACTION})
            fields.update({f"target.{k}":[r["target"][i] for r in group] for i,k in enumerate(TARGETS)})
            fields["target.capital_per_day"] = [r["target"][1]/r["action"]["horizonDays"] for r in group]
            correlations = {}
            for key, values in fields.items():
                pairs = [(x,y) for a,b in zip(values,fields["target.capital_per_day"])
                         if (x:=finite(a)) is not None and (y:=finite(b)) is not None]
                if len(pairs)>2:
                    a,b=np.asarray(pairs).T
                    if a.std()>0 and b.std()>0:
                        correlations[key]=float(np.corrcoef(a,b)[0,1])
            report["groups"][f"{name}/{'operating' if stage else 'opening'}"] = dict(
                rows=len(group), games=len({r.get("game_id",r["seed"]) for r in group}),
                policies=dict(Counter(str(r.get("policy","unknown")) for r in group)),
                markets=dict(Counter(str(r.get("market","unknown")) for r in group)),
                fields={k:stats(v) for k,v in fields.items()}, correlation_with_capital_per_day=correlations)
    write_json(out, report)
    return report


def load_run(data, run, split):
    run = Path(run)
    report = read_json(run/"report.json")
    if report["model_version"] != "v1" or report["dataset_sha256"] != digest(data):
        raise ValueError("Checkpoint report is not V1 or dataset hash changed")
    rows = read_rows(data)
    train,val,test = split_rows(rows,report["config"]["split_seed"])
    for name, part in zip(("train","validation","test"),(train,val,test)):
        if sorted({int(r["seed"]) for r in part}) != report["splits"][name]["seeds"]:
            raise ValueError("Split differs from original run")
    return train, val if split=="validation" else test, report


def error_metrics(actual, predicted):
    if not actual:
        return {"n":0,"mae":None,"mse":None,"rmse":None,"r2":None}
    a,p = np.asarray(actual,dtype=float),np.asarray(predicted,dtype=float)
    e=p-a
    ss=float(((a-a.mean())**2).sum())
    return {"n":len(a),"mae":float(abs(e).mean()),"mse":float((e**2).mean()),
            "rmse":float(np.sqrt((e**2).mean())),"r2":float(1-(e**2).sum()/ss) if ss>0 else None}


def evaluate(data, run, out, split="validation", device="cpu"):
    import torch
    train, rows, report = load_run(data,run,split)
    model = Recommender(Path(run)/"model.pt",device)
    if model.version!="v1": raise ValueError("Only V1 checkpoints are supported")
    # Constant per-stage median baseline fitted exclusively on train.
    train_stats = fit_action_stats(train)
    medians = {}
    for stage in model.stages:
        group=[r for r in train if r["snapshot"]["opened"] is stage]
        medians[stage]=np.median([[math.log1p(float(r["action"][k])) for k in FIELDS] for r in group],axis=0)
    values=defaultdict(lambda: defaultdict(lambda: defaultdict(lambda: [[],[]])))
    attempts=accepted=0
    rejected=Counter()
    # Fixed weighting across all trials; unweighted normalized MAE is comparable even if training objective changes.
    normalized=defaultdict(list)
    mean=train_stats["mean"].cpu().numpy()
    std=train_stats["std"].cpu().numpy()
    start=time.monotonic()
    for r in rows:
        attempts+=1
        s=r["snapshot"]
        stage=s["opened"]
        label="operating" if stage else "opening"
        try:
            result=model.recommend(s)
            p=result["action"]
            if p is None:
                rejected["no_action"]+=1
                continue
        except (ValueError,KeyError,TypeError,OverflowError):
            rejected["unsupported_or_invalid"]+=1
            continue
        accepted+=1
        baseline=decode_plan(medians[stage],s,train_stats["bounds"])
        for method,plan in (("model",p),("median",baseline)):
            errors=[]
            for i,k in enumerate(FIELDS):
                if (stage and k=="capacity") or (not stage and k=="businessCreditAmount"):
                    continue
                actual=float(r["action"][k]); pred=float(plan[k])
                for g in ("all",label):
                    values[g][method][k][0].append(actual)
                    values[g][method][k][1].append(pred)
                errors.append(abs(math.log1p(pred)-math.log1p(actual))/float(std[i]))
            normalized[method].append(float(np.mean(errors)))
    metrics={g:{m:{k:error_metrics(*v) for k,v in fs.items()} for m,fs in ms.items()} for g,ms in values.items()}
    result=dict(split=split,dataset_sha256=report["dataset_sha256"],checkpoint_sha256=digest(Path(run)/"model.pt"),
                attempts=attempts,decoded_plans=accepted,decode_coverage=accepted/max(1,attempts),
                decode_rejections=dict(rejected),native_metrics=metrics,
                mean_normalized_log_mae={k:float(np.mean(v)) for k,v in normalized.items()},
                elapsed_seconds=time.monotonic()-start,
                note="Agreement with historical actions, NOT counterfactual profit or Java feasibility.")
    write_json(out,result)
    return result


def train_trial(data, out, config, device, split_seed, seed, epochs, patience):
    out=Path(out)
    out.mkdir(parents=True,exist_ok=False)
    cmd=[sys.executable,"-m","econoformer.train","--version","v1","--data",str(data),
         "--out",str(out),"--device",device,"--split-seed",str(split_seed),
         "--seed",str(seed),"--epochs",str(epochs),"--patience",str(patience),"--validation-only"]
    for k,v in config.items():
        if isinstance(v,bool):
            if v: cmd.append("--"+k.replace("_","-"))
        else: cmd.extend(["--"+k.replace("_","-"),str(v)])
    t=time.monotonic()
    with (out/"training.log").open("w",encoding="utf-8") as log:
        subprocess.run(cmd,stdout=log,stderr=subprocess.STDOUT,check=True)
    report=read_json(out/"report.json")
    ev=evaluate(data,out,out/"evaluation.validation.json",device=device if device!="auto" else "cpu")
    return dict(run=out.name,config=config,seed=seed,best_epoch=report["best_epoch"],
                validation_loss=report["validation"]["loss"],normalized_mae=ev["mean_normalized_log_mae"].get("model"),
                coverage=ev["decode_coverage"],parameters=report["parameters"],seconds=time.monotonic()-t)


def tune(data, out, device="auto", split_seed=42, epochs=30, patience=6, seeds=(42,43,44)):
    out=Path(out)
    if not seeds or len(set(seeds))!=len(seeds): raise ValueError("Use distinct initialization seeds")
    out.mkdir(parents=True,exist_ok=False)
    base=dict(width=64,lr=.0003,batch_size=64,risk_penalty=2.,policy_temperature=1.,weight_decay=.01)
    trials=[]
    def run(name,cfg,seed):
        row=train_trial(data,out/name,cfg,device,split_seed,seed,epochs,patience)
        trials.append(row)
        row["group"]=name.split("__")[0]
        write_json(out/"trials.json",trials)
        return row
    def score(r):
        # Coverage first, then same fixed-objective action error, not training loss across objectives.
        return (-r["coverage"],r["normalized_mae"] if r["normalized_mae"] is not None else float("inf"))
    current=base.copy()
    run(f"baseline__{seeds[0]}",current,seeds[0])
    # Coordinate search: one variable at a time, choose best observed validation result.
    for key,options in (("lr",[.0001,.001]),("width",[32,128]),("batch_size",[32,128]),("weight_decay",[0.,.0001])):
        candidates=[r for r in trials if r["config"]==current]
        for value in options:
            cfg=current|{key:value}
            candidates.append(run(f"{key}-{value}__{seeds[0]}",cfg,seeds[0]))
        current=min(candidates,key=score)["config"].copy()
    # Risk/temperature are economic objectives, not picked by imitation error.
    configs={"tuned":current,"bc":current|{"uniform_weights":True}}
    for risk in (0.,1.,4.):
        configs[f"risk-{risk}"]=current|{"risk_penalty":risk}
    for temp in (.5,2.):
        configs[f"temp-{temp}"]=current|{"policy_temperature":temp}
    for name,cfg in configs.items():
        for seed in seeds:
            run(f"{name}__{seed}",cfg,seed)
    write_json(out/"shortlist.json",{"dataset_sha256":digest(data),"split_seed":split_seed,"configs":configs,
               "selection":"Architecture diagnostics only; select risk and final config using independent validation games."})
    return trials


def finalize(data, run, out, selection=None):
    # The user's explicit selection is recorded before test is evaluated; never retrain.
    out=Path(out)
    if out.exists():
        raise FileExistsError("Final test report already exists; do not repeatedly select on test")
    if selection is not None:
        chosen=read_json(selection)
        if chosen["dataset_sha256"]!=digest(data) or chosen["selected"]["checkpoint_sha256"]!=digest(Path(run)/"model.pt"):
            raise ValueError("Final test requires the frozen checkpoint and dataset")
    return evaluate(data,run,out,split="test")


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    sub=ap.add_subparsers(dest="command",required=True)
    p=sub.add_parser("audit");p.add_argument("--data",required=True);p.add_argument("--out",required=True);p.add_argument("--split-seed",type=int,default=42)
    p=sub.add_parser("evaluate");p.add_argument("--data",required=True);p.add_argument("--run",required=True);p.add_argument("--out",required=True);p.add_argument("--device",default="cpu")
    p=sub.add_parser("tune");p.add_argument("--data",required=True);p.add_argument("--out",required=True);p.add_argument("--device",default="auto");p.add_argument("--split-seed",type=int,default=42);p.add_argument("--epochs",type=int,default=30);p.add_argument("--patience",type=int,default=6);p.add_argument("--seeds",nargs="+",type=int,default=[42,43,44])
    p=sub.add_parser("final");p.add_argument("--data",required=True);p.add_argument("--run",required=True);p.add_argument("--out",required=True);p.add_argument("--selection",required=True)
    args=vars(ap.parse_args());cmd=args.pop("command")
    result={"audit":audit,"evaluate":evaluate,"tune":tune,"final":finalize}[cmd](**args)
    print("Research output saved")

if __name__=="__main__":
    main()

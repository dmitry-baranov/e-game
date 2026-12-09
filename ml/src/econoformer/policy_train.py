"""Train direct policies V1–V4 from factual game decisions."""
import hashlib
import json
import time
from pathlib import Path

import numpy as np
import torch
from torch import nn
from torch.utils.data import DataLoader

from . import SCHEMA_VERSION, ENGINE_VERSION
from .data import ACTION, BotDataset
from .model import EconoFormer
from .policy import FIELDS, INDICES, action_mask, fit_action_stats, make_policy, weights


def policy_epoch(model, loader, device, stats, scale, args, optimizer=None):
    from .train import move
    model.train(optimizer is not None)
    mean, std = stats["mean"].to(device), stats["std"].to(device)
    loss_sum = weight_sum = 0.
    abs_sum = np.zeros(len(FIELDS))
    counts = np.zeros(len(FIELDS))
    with torch.set_grad_enabled(optimizer is not None):
        for b, y in loader:
            b, y = move(b, device), y.to(device)
            raw = b["action"][:, list(INDICES)]
            mask = action_mask(b["opened"])
            pred = model(b)
            error = nn.functional.smooth_l1_loss(pred, (raw - mean) / std, reduction="none")
            per_row = (error * mask).sum(-1) / mask.sum(-1)
            w = weights(y, b["action"][:, ACTION.index("horizonDays")], scale,
                        args.risk_penalty, args.policy_temperature)
            if args.uniform_weights: w = torch.ones_like(w)
            loss = (w * per_row).sum() / w.sum()
            if not torch.isfinite(loss):
                raise RuntimeError("Non-finite policy loss")
            if optimizer is not None:
                optimizer.zero_grad(set_to_none=True)
                loss.backward()
                nn.utils.clip_grad_norm_(model.parameters(), 1.)
                optimizer.step()
            loss_sum += float((w * per_row).sum().detach())
            weight_sum += float(w.sum())
            abs_sum += (((pred.detach() * std + mean - raw).abs()) * mask).sum(0).cpu().numpy()
            counts += mask.sum(0).cpu().numpy()
    return {"loss": loss_sum / weight_sum,
            "log_action_mae": {key: float(a / n) if n else None
                               for key, a, n in zip(FIELDS, abs_sum, counts)}}


def fit(args, train, val, test, device):
    from .train import move, loss_fn, evaluate, iql_epoch
    version = args.version or ("v4" if args.iql else "v3" if args.quantiles else
                              "v1" if args.variant == "basic" else
                              "v2" if args.variant == "no_history" else "v3")
    started = time.monotonic()
    stats = fit_action_stats(train)
    scale = max(1., float(np.mean([abs(r["target"][1]) / r["action"]["horizonDays"] for r in train])))
    parts = (train, val) if args.validation_only else (train, val, test)
    loaders = [DataLoader(BotDataset(rows), batch_size=args.batch_size, shuffle=i == 0)
               for i, rows in enumerate(parts)]
    stages = sorted({r["snapshot"]["opened"] for r in train})
    policy = agent = auxiliary = None
    if version == "v4":
        from econoformer_v4.iql import IQL, Transitions
        actual = Transitions(train)
        reward_scale = max(1., float(np.mean([abs(r["reward"]) for r in actual.rows])))
        risk_cost = args.risk_penalty * reward_scale
        transitions = [DataLoader(Transitions(rows, risk_cost), batch_size=args.batch_size, shuffle=i == 0)
                       for i, rows in enumerate(parts)]
        # Actor support is based on actual transitions used in its training.
        stats = fit_action_stats(actual.rows)
        stages = sorted({r["snapshot"]["opened"] for r in actual.rows})
        iql_config = dict(width=args.width, variant="action_attention", reward_scale=reward_scale,
                          gamma=args.gamma, expectile=args.expectile, beta=args.beta)
        agent = IQL(**iql_config).to(device)
        opt = torch.optim.AdamW((p for p in agent.parameters() if p.requires_grad), lr=args.lr, weight_decay=args.weight_decay)
    else:
        policy = make_policy(version, args.width).to(device)
        opt = torch.optim.AdamW(policy.parameters(), lr=args.lr, weight_decay=args.weight_decay)
    if version in ("v3", "v4"):
        auxiliary = EconoFormer(args.width, "action_attention", quantiles=True, version=version).to(device)
        aux_opt = torch.optim.AdamW(auxiliary.parameters(), lr=args.lr)
        y = torch.tensor([r["target"][:3] for r in train], dtype=torch.float32)
        mean, std = y.mean(0).to(device), y.std(0, unbiased=False).clamp(min=1.).to(device)

    def cpu_state(model):
        return {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}

    best, best_aux = float("inf"), float("inf")
    history = []
    stale = 0
    for epoch in range(1, args.epochs + 1):
        if policy is not None:
            tr = policy_epoch(policy, loaders[0], device, stats, scale, args, opt)
            va = policy_epoch(policy, loaders[1], device, stats, scale, args)
            proxy = va["loss"]
        else:
            tr = iql_epoch(agent, transitions[0], device, opt)
            va = iql_epoch(agent, transitions[1], device)
            proxy = va["q_loss"] + va["value_loss"]
        record = {"epoch": epoch, "train": tr, "validation": va}
        if proxy < best:
            best, best_epoch, best_policy = proxy, epoch, cpu_state(policy if policy is not None else agent)
            stale = 0
        else:
            stale += 1
        if auxiliary is not None:
            auxiliary.train()
            for b, y in loaders[0]:
                aux_opt.zero_grad(set_to_none=True)
                p = auxiliary(move(b, device))
                loss = loss_fn(p, y.to(device), mean, std)
                if not torch.isfinite(loss): raise RuntimeError("Non-finite auxiliary loss")
                loss.backward()
                nn.utils.clip_grad_norm_(auxiliary.parameters(), 1.)
                aux_opt.step()
            aux_val = evaluate(auxiliary, loaders[1], device, mean, std)
            record["auxiliary_validation"] = aux_val
            if aux_val["loss"] < best_aux:
                best_aux, aux_epoch, aux_state = aux_val["loss"], epoch, cpu_state(auxiliary)
        history.append(record)
        print(json.dumps(record), flush=True)
        if stale >= args.patience and policy is not None:
            break

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    saved = dict(schema_version=SCHEMA_VERSION, engine_version=ENGINE_VERSION, policy_format=1,
                 model_version=version, width=args.width, trained_stages=stages,
                 action_stats=stats, risk_penalty=args.risk_penalty, best_epoch=best_epoch)
    model = policy if policy is not None else agent
    model.load_state_dict(best_policy)
    if policy is not None:
        saved["policy_state_dict"] = best_policy
    else:
        saved.update(iql_config=iql_config, iql_state_dict=best_policy, iql_trained_stages=stages,
                     iql_reward_risk_cost=risk_cost)
    if auxiliary is not None:
        saved.update(config=dict(width=args.width, variant="action_attention", quantiles=True, version=version),
                     state_dict=aux_state, mean=mean.cpu(), std=std.cpu(), auxiliary_epoch=aux_epoch)
        auxiliary.load_state_dict(aux_state)
    torch.save(saved, out / "model.pt")
    with open(args.data, "rb") as source:
        dataset_hash = hashlib.file_digest(source, "sha256").hexdigest()
    report = dict(environment={"torch":str(torch.__version__),"numpy":np.__version__,"device":str(device)},
                  elapsed_seconds=time.monotonic()-started,config=vars(args), model_version=version, best_epoch=best_epoch, trained_stages=stages,
                  dataset_sha256=dataset_hash, history=history,
                  parameters=sum(p.numel() for p in model.parameters() if p.requires_grad),
                  splits={name: {"rows":len(rows), "seeds":sorted({int(r["seed"]) for r in rows})}
                          for name, rows in zip(("train","validation","test"), (train,val,test))},
                  selection="weighted imitation loss" if policy is not None else "Q+V loss diagnostic only",
                  risk_penalty=args.risk_penalty, validation=history[best_epoch-1]["validation"],
                  primary_evaluation="held-out gameplay required; offline losses are not profitability")
    if auxiliary is not None:
        report["auxiliary_validation"] = evaluate(auxiliary, loaders[1], device, mean, std)
    if not args.validation_only:
        report["test"] = (policy_epoch(policy, loaders[2], device, stats, scale, args) if policy is not None
                          else iql_epoch(agent, transitions[2], device))
        if auxiliary is not None:
            report["auxiliary_test"] = evaluate(auxiliary, loaders[2], device, mean, std)
    (out / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps(report["validation" if args.validation_only else "test"], indent=2), flush=True)


"""Freeze model selection using matched validation games; report final test games."""
import argparse
from pathlib import Path
from .research import read_json, write_json


def select(paths, output, max_risk):
    reports=[read_json(p) for p in paths]
    if not reports or not 0<=max_risk<=1:
        raise ValueError("Provide completed validation reports and a risk cap in [0,1]")
    first=reports[0]
    def protocol(r):
        cfg={k:v for k,v in r["config"].items() if k!="modelSha256"}
        return (r["dataset_sha256"],r["seeds"],cfg,r["generator_version"],r["policy_version"],r["source_commit"],r["paired_reference"])
    if any(r["split"]!="validation" or not r["eligible_for_comparison"] or protocol(r)!=protocol(first) for r in reports):
        raise ValueError("Compare complete validation games with identical seeds, rules, roster and horizon")
    if len({r["checkpoint_sha256"] for r in reports})!=len(reports):
        raise ValueError("Duplicate checkpoint")
    ranking=sorted([dict(run=r["run"],checkpoint_sha256=r["checkpoint_sha256"],series_id=r["series_id"],
                         capital=r["policies"]["ML_V1"]["mean_capital"],
                         risk=r["policies"]["ML_V1"]["cash_risk_day_rate"],
                         refusals=r["policies"]["ML_V1"]["refusal_rate"]) for r in reports],
                   key=lambda r:(-r["capital"],r["risk"],r["refusals"]))
    eligible=[r for r in ranking if r["risk"]<=max_risk]
    if not eligible:
        raise ValueError("None satisfies the predeclared risk cap")
    if Path(output).exists(): raise FileExistsError("Selection already frozen")
    result=dict(dataset_sha256=first["dataset_sha256"],validation_seeds=first["seeds"],validation_protocol=first["config"],
                generator_version=first["generator_version"],policy_version=first["policy_version"],source_commit=first["source_commit"],paired_reference=first["paired_reference"],
                max_risk=max_risk,ranking=ranking,selected=eligible[0])
    write_json(output,result)
    return result


def final_gameplay(selection, report, output):
    s=read_json(selection);r=read_json(report)
    if r["split"]!="test" or not r["eligible_for_comparison"] or r["dataset_sha256"]!=s["dataset_sha256"]:
        raise ValueError("Need completed independent test series")
    if r["checkpoint_sha256"]!=s["selected"]["checkpoint_sha256"] or set(r["seeds"]).intersection(s["validation_seeds"]):
        raise ValueError("Wrong checkpoint or validation/test seed leakage")
    # Test uses new seed but same predefined environment and opponent protocol.
    def protocol(cfg): return {k:v for k,v in cfg.items() if k not in ("seed","modelSha256")}
    if protocol(r["config"])!=protocol(s["validation_protocol"]) or any(r[k]!=s[k] for k in ("generator_version","policy_version","source_commit","paired_reference")):
        raise ValueError("Test protocol differs from validation")
    if Path(output).exists(): raise FileExistsError("Final results already recorded")
    result=dict(selection=s,gameplay_test=r,passes_predeclared_risk_cap=r["policies"]["ML_V1"]["cash_risk_day_rate"]<=s["max_risk"])
    write_json(output,result)
    lines=["# EconoFormer V1 — final test","",
           f"Checkpoint: `{r['checkpoint_sha256']}`",f"Independent seeds: {len(r['seeds'])}",
           f"Risk cap (cash-risk day rate): {s['max_risk']:.2%}",
           f"Passes risk cap: {result['passes_predeclared_risk_cap']}","",
           "| Policy | Mean capital | Median | P10 | Risk days | Refusals |",
           "|---|---:|---:|---:|---:|---:|"]
    for name,m in r["policies"].items():
        lines.append(f"| {name} | {m['mean_capital']:.2f} | {m['median_capital']:.2f} | {m['p10_capital']:.2f} | {m['cash_risk_day_rate']:.2%} | {m['refusal_rate']:.2%} |")
    lines += ["",f"Paired capital difference vs {r['paired_reference']}: {r['mean_paired_capital_difference']}",
              f"95% seed bootstrap CI: {r['ci95_paired_difference']}",
              "", "Within-game comparison, not a counterfactual replay. Risk is balance <= 0, not bankruptcy."]
    Path(output).with_suffix(".md").write_text("\n".join(lines)+"\n",encoding="utf-8")
    return result


def main():
    p=argparse.ArgumentParser(description=__doc__);sub=p.add_subparsers(dest="cmd",required=True)
    a=sub.add_parser("select");a.add_argument("--paths",nargs="+",required=True);a.add_argument("--output",required=True);a.add_argument("--max-risk",type=float,required=True)
    a=sub.add_parser("final");a.add_argument("--selection",required=True);a.add_argument("--report",required=True);a.add_argument("--output",required=True)
    args=vars(p.parse_args());cmd=args.pop("cmd")
    {"select":select,"final":final_gameplay}[cmd](**args)

if __name__=="__main__":
    main()

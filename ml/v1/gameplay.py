"""Read actual experimental results from PostgreSQL; independent gameplay evaluation."""
import argparse
import os
from collections import defaultdict
from pathlib import Path

import numpy as np
from econoformer.data import read_rows
from .research import write_json, digest

SQL = """
SELECT r.id AS run_id,r.number,r.seed,r.market,r.horizon,r.completed_days,r.status,r.bots,r.attempts AS technical_retries,
       s.id AS series_id,s.status AS series_status,s.target,s.config_json::jsonb AS config,
       s.source_commit,s.engine_version,s.generator_version,s.policy_version,
       m.id AS participant,m.selected_strategy AS policy,
       (final.balance-coalesce(final.current_investment_credit_debt_amount,0)
                     -coalesce(final.current_business_credit_debt_amount,0))::float8 AS capital_end,
       coalesce((first.snapshot_json::jsonb->>'balance')::numeric,0)::float8 AS capital_start,
       final.balance::float8 AS balance_end,
       (coalesce(final.current_investment_credit_debt_amount,0)+
        coalesce(final.current_business_credit_debt_amount,0))::float8 AS debt_end,
       m.current_product_count AS stock_end,
       daily.risk_days,daily.observed_days,daily.sales,dec.attempts,dec.accepted,dec.refusals
FROM experiment_run r JOIN experiment_series s ON s.id=r.series_id
LEFT JOIN manufacturer m ON m.game_id=r.game_id
LEFT JOIN LATERAL (
    SELECT d.* FROM statistics_info d WHERE d.manufacturer_id=m.id AND d.trade_date=r.completed_days LIMIT 1
) final ON true
LEFT JOIN LATERAL (
    SELECT l.snapshot_json FROM bot_decision_log l
    WHERE l.run_id=r.id AND l.manufacturer_id=m.id ORDER BY l.decision_day,l.id LIMIT 1
) first ON true
LEFT JOIN LATERAL (
    SELECT count(*) FILTER (WHERE balance<=0) AS risk_days,count(balance) AS observed_days,coalesce(sum(products_sold),0) AS sales
    FROM statistics_info d WHERE d.manufacturer_id=m.id AND d.trade_date>0 AND d.trade_date<=r.completed_days
) daily ON true
LEFT JOIN LATERAL (
    SELECT count(*) AS attempts,count(*) FILTER (WHERE outcome='ACCEPTED') AS accepted,
           count(*) FILTER (WHERE outcome<>'ACCEPTED') AS refusals
    FROM bot_decision_log l WHERE l.run_id=r.id AND l.manufacturer_id=m.id
) dec ON true
WHERE s.id = ANY(%s::bigint[]) ORDER BY s.id,r.number,m.id
"""


def aggregate(rows, reference="CAUTIOUS"):
    """Each independent seed contributes once, regardless of the number of participants."""
    run_status={r["run_id"]:r["status"] for r in rows}
    completed=[r for r in rows if r["status"]=="COMPLETED" and r["participant"] is not None]
    valid=[r for r in completed if r["capital_end"] is not None and r["observed_days"]==r["horizon"]
           and r["completed_days"]==r["horizon"] and r["debt_end"] is not None and r["stock_end"] is not None]
    groups=defaultdict(list)
    for r in valid:
        groups[r["policy"]].append(r)
    result={}
    for policy, members in groups.items():
        by_seed=defaultdict(list)
        for r in members:
            by_seed[r["seed"]].append(r["capital_end"]-r["capital_start"])
        cap=np.array([np.mean(v) for v in by_seed.values()])
        # Bootstrap independent seeds rather than player rows; reproducible interval.
        ci=None
        if len(cap)>=2:
            rng=np.random.default_rng(42)
            boot=[float(rng.choice(cap,size=len(cap),replace=True).mean()) for _ in range(1000)]
            ci=np.percentile(boot,[2.5,97.5]).tolist()
        result[policy]=dict(seeds=len(cap),participants=len(members),mean_capital=float(cap.mean()),
                            median_capital=float(np.median(cap)),p10_capital=float(np.percentile(cap,10)),
                            ci95_mean=ci,positive_share=float(np.mean([r["capital_end"]>r["capital_start"] for r in members])),
                            cash_risk_day_rate=sum(r["risk_days"] for r in members)/sum(r["observed_days"] for r in members),
                            any_cash_risk_share=float(np.mean([r["risk_days"]>0 for r in members])),
                            refusal_rate=sum(r["refusals"] for r in members)/max(1,sum(r["attempts"] for r in members)),
                            mean_debt=float(np.mean([r["debt_end"] for r in members])),
                            mean_sales=float(np.mean([r.get("sales",0) for r in members])),
                            mean_stock=float(np.mean([r["stock_end"] for r in members])))
    # Within-game comparison: same market, horizon, and opponent mix; not a counterfactual replay.
    by_run=defaultdict(lambda:defaultdict(list))
    for r in valid:
        by_run[(r["run_id"],r["seed"])][r["policy"]].append(r["capital_end"]-r["capital_start"])
    paired=defaultdict(list)
    for (_,seed), policies in by_run.items():
        if "ML_V1" in policies and reference in policies:
            paired[seed].append(float(np.mean(policies["ML_V1"])-np.mean(policies[reference])))
    differences=np.array([np.mean(x) for x in paired.values()])
    interval=None
    if len(differences)>=2:
        rng=np.random.default_rng(42)
        interval=np.percentile([rng.choice(differences,len(differences),replace=True).mean() for _ in range(1000)],[2.5,97.5]).tolist()
    return dict(run_status={s:list(run_status.values()).count(s) for s in sorted(set(run_status.values()))},
                incomplete_participant_rows=len(completed)-len(valid),policies=result,
                paired_reference=reference,paired_seed_count=len(differences),
                mean_paired_capital_difference=float(differences.mean()) if len(differences) else None,
                ci95_paired_difference=interval)


def export_gameplay(data, series, output, split, reference, run):
    import psycopg
    from psycopg.rows import dict_row
    from .research import read_json
    dsn=os.environ["EGAME_DSN"]
    original={int(r["seed"]) for r in read_rows(data)}
    with psycopg.connect(dsn,row_factory=dict_row) as conn:
        conn.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY")
        rows=conn.execute(SQL,([series],)).fetchall()
    if not rows:
        raise ValueError("No experimental runs for series")
    if original.intersection(int(r["seed"]) for r in rows):
        raise ValueError("Gameplay seed overlaps training/validation/test dataset")
    cfg=rows[0]["config"]
    if "ML_V1" not in [p.strip() for p in cfg["policyMix"].split(",")]:
        raise ValueError("Series does not contain ML_V1")
    if cfg["minDays"]!=cfg["maxDays"] or cfg["minBots"]!=cfg["maxBots"]:
        raise ValueError("Evaluation must use a fixed horizon and bot count")
    if cfg["minBots"] < len(cfg["policyMix"].split(",")):
        raise ValueError("All policies must fit in each evaluation game")
    if any(r["engine_version"]!="economy-v2" for r in rows):
        raise ValueError("Wrong economy version")
    run=Path(run)
    training=read_json(run/"report.json")
    if training["dataset_sha256"]!=digest(data) or training["model_version"]!="v1":
        raise ValueError("Run/dataset mismatch")
    if digest(run/"model.pt")!=cfg.get("modelSha256"):
        raise ValueError("Evaluation series checkpoint does not match model.pt")
    result=aggregate(rows,reference)
    result["technical_retries"]=sum({r["run_id"]:r["technical_retries"] or 0 for r in rows}.values())
    result.update(series_id=series,split=split,run=run.name,dataset_sha256=digest(data),checkpoint_sha256=cfg["modelSha256"],
                  config=cfg,seeds=sorted({int(r["seed"]) for r in rows}),series_status=rows[0]["series_status"],
                  source_commit=rows[0]["source_commit"],generator_version=rows[0]["generator_version"],policy_version=rows[0]["policy_version"])
    from collections import Counter
    participant_counts=Counter(r["run_id"] for r in rows if r["participant"] is not None)
    result["eligible_for_comparison"]=(result["series_status"]=="DONE" and result["run_status"].get("COMPLETED",0)==rows[0]["target"]
        and not any(n for k,n in result["run_status"].items() if k!="COMPLETED")
        and result["incomplete_participant_rows"]==0 and result["paired_seed_count"]>=2
        and all(participant_counts[r["run_id"]]==r["bots"] for r in rows))
    write_json(output,result)
    print(f"Gameplay report: {output}; comparison eligible: {result['eligible_for_comparison']}")
    return result


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--data",required=True);p.add_argument("--series",type=int,required=True)
    p.add_argument("--run",required=True);p.add_argument("--output",required=True)
    p.add_argument("--split",choices=["validation","test"],required=True);p.add_argument("--reference",default="CAUTIOUS")
    export_gameplay(**vars(p.parse_args()))

if __name__=="__main__":
    main()

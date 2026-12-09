"""Render research plots and publish the same actual measurements to Grafana."""
import argparse
import os
from pathlib import Path
from .research import read_json


def points(audit_path, runs, gameplay_paths):
    rows=[]
    def add(kind,run,metric,series,x,value):
        if value is not None:
            rows.append((kind,str(run),metric,str(series),float(x),float(value)))
    if audit_path:
        a=read_json(audit_path)
        for group, g in a["groups"].items():
            for field, stats in g["fields"].items():
                add("missing","dataset",field,group,0,stats["missing"]/g["rows"])
                add("outliers","dataset",field,group,0,stats["outliers_iqr"]/g["rows"])
                for bin in stats.get("histogram",[]):
                    add("histogram","dataset",field,group,(bin["lo"]+bin["hi"])/2,bin["count"])
            for field,v in g["correlation_with_capital_per_day"].items():
                add("correlation","dataset",field,group,0,v)
            for p,n in g["policies"].items():
                add("coverage","dataset","policy_count",group+"/"+p,0,n)
    for path in runs:
        p=Path(path)
        r=read_json(p/"report.json")
        for entry in r["history"]:
            for part in ("train","validation"):
                add("training",p.name,"loss",part,entry["epoch"],entry[part]["loss"])
        for file in sorted(p.glob("evaluation.*.json")):
            ev=read_json(file)
            split=ev["split"]
            add("evaluation",p.name,"decode_coverage",split,0,ev["decode_coverage"])
            for method,v in ev["mean_normalized_log_mae"].items():
                add("evaluation",p.name,"normalized_log_mae",split+"/"+method,0,v)
            for group,methods in ev["native_metrics"].items():
                for method,fields in methods.items():
                    for name,values in fields.items():
                        for metric in ("mae","rmse","r2"):
                            add("native_error",p.name,name+"/"+metric,split+"/"+group+"/"+method,0,values[metric])
        add("training_summary",p.name,"best_epoch","validation",0,r["best_epoch"])
        add("training_summary",p.name,"parameters","model",0,r["parameters"])
        for key in ("width","lr","batch_size","weight_decay","risk_penalty","policy_temperature","seed","uniform_weights"):
            if key in r["config"]: add("config",p.name,key,"model",0,r["config"][key])
    for path in gameplay_paths:
        g=read_json(path)
        name=g["run"]+"/"+g["split"]+"/"+str(g["series_id"])
        for policy,ms in g["policies"].items():
            for metric in ("mean_capital","median_capital","p10_capital","cash_risk_day_rate","refusal_rate","any_cash_risk_share","positive_share","mean_debt","mean_sales","mean_stock"):
                add("gameplay",name,metric,policy,0,ms[metric])
        for status,n in g["run_status"].items():
            add("game_status",name,"count",status,0,n)
        add("gameplay_summary",name,"eligible","series",0,int(g["eligible_for_comparison"]))
        add("gameplay_summary",name,"paired_delta","series",0,g["mean_paired_capital_difference"])
    if len(set(r[:5] for r in rows))!=len(rows):
        raise ValueError("Duplicate series/run names; use distinct research run folders")
    return rows


def publish(study, rows):
    import psycopg
    with psycopg.connect(os.environ["EGAME_RESEARCH_DSN"]) as conn:
        conn.execute("""CREATE TABLE IF NOT EXISTS research_points(
          study text NOT NULL,kind text NOT NULL,run text NOT NULL,metric text NOT NULL,
          series text NOT NULL,x double precision NOT NULL,value double precision NOT NULL,
          PRIMARY KEY(study,kind,run,metric,series,x))""")
        conn.execute("SELECT pg_advisory_xact_lock(hashtext(%s))",(study,))
        conn.execute("DELETE FROM research_points WHERE study=%s",(study,))
        with conn.cursor() as cur:
            cur.executemany("INSERT INTO research_points VALUES (%s,%s,%s,%s,%s,%s,%s)",
                            [(study,*r) for r in rows])


def plots(rows,out):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from collections import defaultdict
    out=Path(out);out.mkdir(parents=True,exist_ok=True)
    grouped=defaultdict(list)
    for kind,run,metric,series,x,value in rows:
        grouped[kind,run,metric].append((series,x,value))
    for (kind,run,metric),vals in grouped.items():
        if kind not in ("histogram","training","gameplay","evaluation","missing","outliers","native_error","correlation"):
            continue
        fig,ax=plt.subplots(figsize=(9,4.5))
        series_names=sorted({v[0] for v in vals})
        if kind in ("training","histogram"):
            for series in series_names:
                xy=sorted((x,v) for s,x,v in vals if s==series)
                ax.plot([x for x,v in xy],[v for x,v in xy],label=series,marker="." if kind=="training" else None)
            ax.legend()
            ax.set_xlabel("Epoch" if kind=="training" else "Bin center")
            ax.set_ylabel("Loss" if kind=="training" else "Count")
        else:
            ax.barh([s for s,x,v in vals],[v for s,x,v in vals])
        ax.set_title(f"{run}: {metric}")
        fig.tight_layout()
        safe=lambda x: "".join(c if c.isalnum() or c in "._-" else "_" for c in x)
        fig.savefig(out/f"{safe(kind)}__{safe(run)}__{safe(metric)}.png",dpi=120)
        plt.close(fig)


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--study",required=True);ap.add_argument("--audit")
    ap.add_argument("--runs",nargs="*",default=[]);ap.add_argument("--gameplay",nargs="*",default=[])
    ap.add_argument("--plots");ap.add_argument("--publish",action="store_true")
    args=ap.parse_args()
    rows=points(args.audit,args.runs,args.gameplay)
    if not rows: ap.error("No measurements to visualize")
    if args.plots: plots(rows,args.plots)
    if args.publish: publish(args.study,rows)
    print(f"{len(rows)} measured points")

if __name__=="__main__":
    main()

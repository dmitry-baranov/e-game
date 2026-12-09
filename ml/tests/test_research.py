import json
from pathlib import Path
import sys

import pytest

from econoformer import ENGINE_VERSION, SCHEMA_VERSION
from econoformer_v1.research import audit, evaluate, error_metrics, finalize, train_trial
from econoformer_v1.gameplay import aggregate
from econoformer_v1.results import select, final_gameplay
from econoformer_v1.visualize import points


def data_file(path):
    rows=[]
    for seed in range(12):
        for opened in (False,True):
            s=dict(day=10,opened=opened,balance=1000,stock=2,baseCost=7,capacity=10 if opened else None)
            a=dict(productCount=20,price=10+seed*.1,quality=.6,assortment=2,advertisingIntensity=0,
                   advertisingDays=0,businessCreditAmount=0,horizonDays=2,capacity=10)
            rows.append(dict(schema_version=SCHEMA_VERSION,engine_version=ENGINE_VERSION,seed=seed,
                             decision_id=seed*2+opened,decision_day=10,snapshot=s,action=a,
                             target=[10,seed*10.,2,seed%2],policy="CAUTIOUS",market="BUDGET"))
    path.write_text("\n".join(json.dumps(r) for r in rows))
    return path


def test_research_end_to_end(tmp_path):
    data=data_file(tmp_path/"bots.jsonl")
    a=audit(data,tmp_path/"audit.json")
    assert set(a["groups"])=={"train/opening","train/operating","validation/opening","validation/operating"}
    assert sum(x["rows"] for x in a["splits"].values())==24
    run=tmp_path/"baseline"
    r=train_trial(data,run,dict(width=16,lr=.001,batch_size=4,uniform_weights=True),"cpu",42,42,1,2)
    assert r["coverage"]==1.
    assert "test" not in json.loads((run/"report.json").read_text())
    ev=json.loads((run/"evaluation.validation.json").read_text())
    assert ev["native_metrics"]["opening"]["model"]["capacity"]["n"]>0
    assert "capacity" not in ev["native_metrics"]["operating"]["model"]
    assert "businessCreditAmount" not in ev["native_metrics"]["opening"]["model"]
    assert "median" in ev["mean_normalized_log_mae"]
    report=finalize(data,run,run/"evaluation.test.json")
    assert report["split"]=="test"
    with pytest.raises(FileExistsError): finalize(data,run,run/"evaluation.test.json")
    rows=points(tmp_path/"audit.json",[run],[])
    assert any(r[0]=="histogram" for r in rows) and any(r[0]=="training" for r in rows)
    data.write_text(data.read_text()+"\n")
    with pytest.raises(ValueError): evaluate(data,run,tmp_path/"wrong.json")


def test_gameplay_and_selection(tmp_path):
    rows=[]
    for seed in (10,11):
        for policy,cap in (("ML_V1",100),("CAUTIOUS",40)):
            rows.append(dict(run_id=seed,seed=seed,status="COMPLETED",participant=policy,
                 policy=policy,capital_end=cap,capital_start=0,observed_days=100,completed_days=100,
                 horizon=100,risk_days=2,attempts=20,refusals=1,debt_end=0,stock_end=1))
    metrics=aggregate(rows)
    assert metrics["mean_paired_capital_difference"]==60
    assert metrics["policies"]["ML_V1"]["cash_risk_day_rate"]==.02
    base=dict(metrics,eligible_for_comparison=True,split="validation",dataset_sha256="abc",
         checkpoint_sha256="a",series_id=1,run="a",seeds=[10,11],
         config={"seed":42,"modelSha256":"a","minDays":100},generator_version="market-v6",
         policy_version="bots-v9",source_commit="x")
    v=tmp_path/"validation.json";v.write_text(json.dumps(base))
    selection=tmp_path/"selection.json"
    assert select([v],selection,.1)["selected"]["run"]=="a"
    test=tmp_path/"test.json";test.write_text(json.dumps(base|{"split":"test","seeds":[10,12]}))
    with pytest.raises(ValueError): final_gameplay(selection,test,tmp_path/"results.json")
    test.write_text(json.dumps(base|{"split":"test","seeds":[12,13],"config":{"seed":43,"modelSha256":"a","minDays":100}}))
    assert final_gameplay(selection,test,tmp_path/"results.json")["passes_predeclared_risk_cap"]


def test_constant_target_r2_undefined():
    assert error_metrics([1,1],[1,2])["r2"] is None

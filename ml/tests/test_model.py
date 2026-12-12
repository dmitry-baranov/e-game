import sys
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import torch
from econoformer.data import ACTION, RankPairs, encode, split_rows
from econoformer.score import Forecaster
from econoformer.model import EconoFormer
from econoformer.train import loss_fn

def sample():
    s={"day":10,"opened":True,"balance":10000,"stock":10,"baseCost":70,
       "competitors":[{"price":100,"quality":.5},{"price":200,"quality":.9}],
       "sales":[{"day":9,"sold":3,"produced":5,"stock":8}],"payments":[]}
    a=dict(productCount=100,price=130,quality=.7,assortment=2,
           advertisingIntensity=0,advertisingDays=0,businessCreditAmount=0,horizonDays=5,capacity=20)
    return s,a

def batch(s,a):
    return {k:v.unsqueeze(0) for k,v in encode(s,a).items()}

def test_permutation_and_empty():
    for variant in ("full", "action_attention"):
        s, a = sample()
        m = EconoFormer(variant=variant).eval()
        with torch.no_grad():
            x = m(batch(s, a))
            s["competitors"].reverse()
            assert torch.allclose(x, m(batch(s, a)), atol=1e-5)
            s["competitors"] = []
            s["sales"] = []
            assert torch.isfinite(m(batch(s, a))).all()


def test_training_all_variants():
    s,a=sample()
    for variant in ("basic","full","pooled","no_history","no_competitors","action_attention"):
        m=EconoFormer(32,variant)
        p=m(batch(s,a))
        assert p.shape==(1,4)
        loss=loss_fn(p,torch.tensor([[4.,100.,3.,0.]]),torch.zeros(3),torch.ones(3))
        loss.backward()
        assert torch.isfinite(loss)

def test_seed_split():
    rows=[{"seed":i,"game_id":i*2+j} for i in range(20) for j in range(2)]
    groups=[{r["seed"] for r in x} for x in split_rows(rows)]
    assert all(groups[i].isdisjoint(groups[j]) for i,j in ((0,1),(0,2),(1,2)))
    assert len(set.union(*groups))==20

def test_fifty_participant_game():
    s,a=sample()
    s["competitors"]=[{"price":100+i,"quality":.5} for i in range(49)]
    b=batch(s,a)
    assert b["comp"].shape==(1,49,8)
    assert b["cmask"].sum().item()==49
    with torch.no_grad():
        assert torch.isfinite(EconoFormer(32).eval()(b)).all()


def test_forecaster_loads_weights_and_scores_the_opening(tmp_path):
    model = EconoFormer(width=32)
    with torch.no_grad():
        for index, head in enumerate(model.heads):
            head.weight.zero_()
            head.bias.fill_(index + 1)
    checkpoint = tmp_path / "model.pt"
    torch.save({"schema_version": 3, "engine_version": "economy-v2",
                "trained_stages": [False], "config": {"width": 32},
                "state_dict": model.state_dict(), "mean": torch.zeros(3),
                "std": torch.ones(3)}, checkpoint)
    snapshot, action = sample()
    snapshot["opened"] = False
    predictions = Forecaster(checkpoint).forecasts(snapshot, [action, action | {"price": 140}])
    assert len(predictions) == 2
    assert predictions[0]["sales"] == 1.0
    assert predictions[0]["net_capital_change"] == 2.0
    assert predictions[0]["ending_stock"] == 3.0


def test_legacy_weights_remain_usable_after_opening(tmp_path):
    model = EconoFormer(width=32, action_features=len(ACTION) - 1)
    checkpoint = tmp_path / "legacy.pt"
    torch.save({"schema_version": 2, "engine_version": "economy-v2",
                "config": {"width": 32}, "state_dict": model.state_dict(),
                "mean": torch.zeros(3), "std": torch.ones(3)}, checkpoint)
    snapshot, action = sample()
    assert len(Forecaster(checkpoint).forecasts(snapshot, [action])) == 1


def test_rank_pairs_compare_plans_within_one_state():
    snapshot, action = sample()
    row = {"seed": 1, "state_id": "game:day", "snapshot": snapshot, "action": action,
           "target": [10, 5, 0, 0]}
    worse = row | {"action": action | {"price": 110}, "target": [9, 3, 1, 0]}
    pairs = RankPairs([worse, row])
    assert len(pairs) == 1
    winner, _ = pairs[0]
    assert torch.equal(winner["action"], encode(snapshot, action)["action"])


def test_quantiles_are_ordered_and_trainable():
    s, a = sample()
    m = EconoFormer(32, "action_attention", quantiles=True)
    p = m(batch(s, a))
    assert p.shape == (1, 13)
    q = p[:, 4:].reshape(-1, 3, 3)
    assert (q[:, :, 1:] >= q[:, :, :-1]).all()
    loss_fn(p, torch.tensor([[4., 100., 3., 0.]]), torch.zeros(3), torch.ones(3)).backward()
    assert m.quantile_head.weight.grad is not None


def test_iql_transition_and_training():
    from econoformer.iql import IQL, Transitions
    from torch.utils.data import DataLoader
    s, a = sample()
    row = dict(snapshot=s, action=a, transition_version=1, decision_day=10,
               next_day=17, next_snapshot=s | {"day": 17}, terminal=False, reward=250.)
    terminal = row | {"next_day": 25, "next_snapshot": None, "terminal": True}
    ds = Transitions([row, terminal, row | {"reward": None}, row | {"next_day": 11}])
    assert len(ds) == 2
    b, nxt, reward, elapsed, done = next(iter(DataLoader(ds, batch_size=2)))
    assert elapsed.tolist() == [7., 15.]
    agent = IQL(32, reward_scale=100)
    opt = torch.optim.AdamW([p for p in agent.parameters() if p.requires_grad], lr=.001)
    old = next(agent.target_q.parameters()).detach().clone()
    losses = agent.losses(b, nxt, reward, elapsed, done)
    assert all(torch.isfinite(x) for x in losses)
    sum(losses).backward()
    opt.step()
    agent.update_target()
    assert not torch.equal(old, next(agent.target_q.parameters()))
    assert all(p.grad is None for p in agent.target_q.parameters())


def test_hybrid_checkpoint_and_http(tmp_path):
    from econoformer.iql import IQL
    from econoformer.serve import handler_for
    from http.server import HTTPServer
    from threading import Thread
    from urllib.request import Request, urlopen
    import json
    s, a = sample()
    config = dict(width=32, variant="action_attention", quantiles=True)
    iql_config = dict(width=32, variant="action_attention", reward_scale=100.)
    ckpt = tmp_path / "hybrid.pt"
    torch.save(dict(schema_version=3, engine_version="economy-v2", trained_stages=[True],
                    config=config, state_dict=EconoFormer(**config).state_dict(),
                    mean=torch.zeros(3), std=torch.ones(3), iql_config=iql_config,
                    iql_state_dict=IQL(**iql_config).state_dict(), iql_trained_stages=[True]), ckpt)
    f = Forecaster(ckpt)
    with HTTPServer(("127.0.0.1", 0), handler_for(f)) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            req = Request(f"http://127.0.0.1:{server.server_port}/forecast",
                          data=json.dumps({"snapshot": s, "actions": [a, a | {"price": 140}]}).encode(),
                          headers={"Content-Type": "application/json"})
            with urlopen(req) as response:
                rows = json.load(response)
            assert len(rows) == 2
            for row in rows:
                q = row["capitalQuantiles"]
                assert q["p10"] <= q["p50"] <= q["p90"]
                assert "strategicValue" in row and row["policyScore"] <= 0
        finally:
            server.shutdown()
            worker.join()

def test_stage1_training_and_holdout(tmp_path, monkeypatch):
    import json
    from econoformer import ENGINE_VERSION, SCHEMA_VERSION
    from econoformer.train import main

    snapshot, action = sample()
    data = tmp_path / "bots.jsonl"
    rows = []
    for seed in range(12):
        rows.append(dict(schema_version=SCHEMA_VERSION, engine_version=ENGINE_VERSION,
                         seed=seed, decision_id=seed, decision_day=snapshot["day"],
                         snapshot=snapshot, action=action,
                         target=[10. + seed, 20. * seed, 2., float(seed % 2)]))
    data.write_text("\n".join(json.dumps(row) for row in rows), encoding="utf-8")
    reports = []
    for seed, validation_only in ((1, True), (2, False)):
        out = tmp_path / f"stage1-{seed}"
        argv = ["econo-train", "--data", str(data), "--out", str(out), "--variant", "basic", "--objective", "forecast",
                "--device", "cpu", "--width", "16", "--batch-size", "4", "--epochs", "1",
                "--seed", str(seed), "--split-seed", "42"]
        if validation_only:
            argv.append("--validation-only")
        monkeypatch.setattr(sys, "argv", argv)
        main()
        report = json.loads((out / "report.json").read_text())
        assert ("test" in report) == (not validation_only)
        assert ("naive_test" in report) == (not validation_only)
        assert "r2" in report["validation"]
        assert "naive_validation" in report
        assert Forecaster(out / "model.pt").forecasts(snapshot, [action])
        reports.append(report)
    assert reports[0]["splits"] == reports[1]["splits"]

def test_basic_ignores_competitors_and_history():
    snapshot, action = sample()
    model = EconoFormer(32, "basic").eval()
    changed = snapshot | {"competitors": [{"price": 999.}] * 12,
                          "sales": [{"day": 8, "sold": 150, "produced": 300, "stock": 900}]}
    assert model.competitors is None and model.history is None and model.action_attention is None
    with torch.no_grad():
        assert torch.equal(model(batch(snapshot, action)), model(batch(changed, action)))
        assert model(batch(snapshot, action)).shape == (1, 4)


def test_version_models_are_independent_and_legacy_weights_load():
    from econoformer_v1.model import EconoFormer as V1
    from econoformer_v2.model import EconoFormer as V2
    from econoformer_v3.model import EconoFormer as V3
    from econoformer_v4.model import EconoFormer as V4

    snapshot, action = sample()
    b = batch(snapshot, action)
    for version, variant, quantiles, model_class in (
        ("v1", "basic", False, V1),
        ("v2", "no_history", False, V2),
        ("v3", "action_attention", True, V3),
        ("v4", "action_attention", True, V4),
    ):
        legacy = V3(32, variant, quantiles=quantiles).eval()
        model = EconoFormer(32, variant, quantiles=quantiles, version=version).eval()
        assert type(model) is model_class
        model.load_state_dict(legacy.state_dict())
        with torch.no_grad():
            assert torch.equal(model(b), legacy(b))
        if version == "v2":
            assert model.history is None
            changed = snapshot | {"sales": [{"day": 9, "sold": 900, "produced": 1000, "stock": 100}]}
            with torch.no_grad():
                assert torch.equal(model(b), model(batch(changed, action)))
    assert type(EconoFormer(32, "basic")) is V1
    assert type(EconoFormer(32, "no_history")) is V2
    assert type(EconoFormer(32, "action_attention")) is V3
    from econoformer_v4.iql import IQL
    agent = IQL(32)
    assert isinstance(agent.q, V4)
    assert isinstance(agent.v, V4)
    assert isinstance(agent.actor, V4)


def test_direct_policies_train_and_recommend(tmp_path, monkeypatch):
    import json
    from econoformer import ENGINE_VERSION, SCHEMA_VERSION
    from econoformer.train import main
    from econoformer.score import Recommender
    from econoformer.data import encode_state

    snapshot, action = sample()
    snapshot["capacity"] = 20
    data = tmp_path / "games.jsonl"
    rows = []
    for seed in range(12):
        for opened in (False, True):
            state = snapshot | {"opened": opened}
            rows.append(dict(schema_version=SCHEMA_VERSION, engine_version=ENGINE_VERSION,
                             seed=seed, decision_id=seed*2+opened, decision_day=10,
                             snapshot=state, action=action | {"price": 120+seed},
                             target=[10.+seed, 20.*seed, 2., float(seed%2)],
                             transition_version=1, next_day=17, next_snapshot=None,
                             terminal=True, reward=20.*seed))
    data.write_text("\n".join(json.dumps(row) for row in rows))
    assert "action" not in encode_state(snapshot)
    for version in ("v1", "v2", "v3", "v4"):
        out = tmp_path / version
        monkeypatch.setattr(sys, "argv", ["econo-train", "--data", str(data), "--out", str(out),
            "--version", version, "--device", "cpu", "--width", "16", "--batch-size", "4",
            "--epochs", "1", "--validation-only"])
        main()
        model = Recommender(out / "model.pt")
        for opened in (False, True):
            result = model.recommend(snapshot | {"opened": opened}, 1.)
            plan = result["action"]
            assert set(plan) == set(ACTION)
            assert plan["horizonDays"] == (plan["productCount"]+plan["capacity"]-1)//plan["capacity"]
            assert plan["capacity"] == 20
            assert (result["forecast"] is None) == (version in ("v1", "v2"))
        if version in ("v3", "v4"):
            assert model.recommend(snapshot, 0.)["action"] is None
        assert "test" not in json.loads((out / "report.json").read_text())


def test_direct_http_contract_and_v1_ignores_competitors(tmp_path):
    import json
    from econoformer.policy import fit_action_stats, make_policy
    from econoformer.score import Recommender
    from econoformer.serve import handler_for
    from http.server import HTTPServer
    from threading import Thread
    from urllib.request import Request, urlopen
    from urllib.error import HTTPError
    s, a = sample()
    s["capacity"] = 20
    policy = make_policy("v1", 16)
    path = tmp_path / "v1.pt"
    torch.save(dict(schema_version=3, engine_version="economy-v2", policy_format=1,
                    model_version="v1", width=16, trained_stages=[True],
                    action_stats=fit_action_stats([{"snapshot": s, "action": a}]),
                    policy_state_dict=policy.state_dict()), path)
    model = Recommender(path)
    left = model.recommend(s)
    assert left == model.recommend(s | {"competitors": [{"price": 999}], "sales": []})
    with HTTPServer(("127.0.0.1", 0), handler_for(model)) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            url = f"http://127.0.0.1:{server.server_port}/recommend"
            def request(payload):
                return urlopen(Request(url, data=json.dumps(payload).encode(),
                                       headers={"Content-Type": "application/json"}))
            with request({"snapshot": s}) as response:
                assert json.load(response) == left
            try:
                request({"snapshot": s, "actions": [a]})
            except HTTPError as ex:
                assert ex.code == 422
            else:
                raise AssertionError("Candidates must not be accepted")
        finally:
            server.shutdown()
            worker.join()

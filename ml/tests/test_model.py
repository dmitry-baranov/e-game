import sys
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import torch
from econoformer.data import encode, split_rows
from econoformer.model import EconoFormer
from econoformer.train import loss_fn

def sample():
    s={"day":10,"opened":True,"balance":10000,"stock":10,"baseCost":70,
       "competitors":[{"price":100,"quality":.5},{"price":200,"quality":.9}],
       "sales":[{"day":9,"sold":3,"produced":5,"stock":8}],"payments":[]}
    a=dict(productCount=100,price=130,quality=.7,assortment=2,
           advertisingIntensity=0,advertisingDays=0,businessCreditAmount=0,horizonDays=5)
    return s,a

def batch(s,a):
    return {k:v.unsqueeze(0) for k,v in encode(s,a).items()}

def test_permutation_and_empty():
    s,a=sample()
    m=EconoFormer().eval()
    with torch.no_grad():
        x=m(batch(s,a))
        s["competitors"].reverse()
        assert torch.allclose(x,m(batch(s,a)),atol=1e-5)
        s["competitors"]=[];s["sales"]=[]
        assert torch.isfinite(m(batch(s,a))).all()

def test_training_all_variants():
    s,a=sample()
    for variant in ("full","pooled","no_history","no_competitors"):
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

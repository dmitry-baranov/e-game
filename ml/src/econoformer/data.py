"""Tensor schema. Only pre-decision observations are features."""
import json
import math
from pathlib import Path
import numpy as np
import torch
from torch.utils.data import Dataset
from . import ENGINE_VERSION, SCHEMA_VERSION

OWN = ("day", "balance", "stock", "capacity", "productCount", "assortment",
       "quality", "price", "advertisingIntensity", "cycleDays", "investmentDebt", "businessDebt", "remainingInvestmentMonths")
MARKET = ("baseCost", "baseAdvertising", "powerCost", "taxRate", "investmentRate",
          "businessRate", "investmentTerm")
COMP = ("price", "quality", "assortment", "advertisingIntensity")
ACTION = ("productCount", "price", "quality", "assortment", "advertisingIntensity",
          "advertisingDays", "businessCreditAmount", "horizonDays", "capacity")
TARGETS = ("sales", "net_capital_change", "ending_stock", "cash_zero_risk")
HISTORY = 7  # existing StrategySnapshot contains only seven observed trading days
MAX_COMP = 49
# Missing values have their own mask; no future data or IDs used as features.
def vector(values):
    numbers, missing = [], []
    for value in values:
        try:
            x = float(value)
            if not math.isfinite(x):
                raise ValueError("nonfinite")
            numbers.append(math.copysign(math.log1p(abs(x)), x))
            missing.append(0.0)
        except (TypeError, ValueError, OverflowError):
            numbers.append(0.0)
            missing.append(1.0)
    return np.asarray(numbers + missing, dtype=np.float32)

def encode_action(action, schema_version=SCHEMA_VERSION):
    fields = ACTION if schema_version == SCHEMA_VERSION else ACTION[:-1]
    if any(action.get(k) is None for k in fields):
        raise ValueError("missing action field")
    encoded = vector(action[k] for k in fields)
    if encoded[len(fields):].any():
        raise ValueError("non-numeric action")
    if float(action["horizonDays"]) <= 0 or (
        schema_version == SCHEMA_VERSION and float(action["capacity"]) <= 0
    ):
        raise ValueError("invalid horizon or capacity")
    return torch.from_numpy(encoded)


def encode_state(snapshot, schema_version=SCHEMA_VERSION):
    if not isinstance(snapshot.get("opened"), bool):
        raise ValueError("missing production stage")
    if schema_version == 2 and not snapshot["opened"]:
        raise ValueError("schema 2 only supports already opened enterprises")
    day = int(snapshot["day"])
    payments = snapshot.get("payments") or []
    due = [float(p["amount"]) for p in payments
           if day < int(p["day"]) <= day + 30 and p.get("amount") is not None]
    own = vector([snapshot.get(k) for k in OWN] + [sum(due), len(due)])
    competitors = snapshot.get("competitors") or []
    if len(competitors) > MAX_COMP:
        raise ValueError("competitor count exceeds v1 limit")
    market = vector([snapshot.get(k) for k in MARKET] + [len(competitors)])
    comp = np.zeros((MAX_COMP, 2 * len(COMP)), np.float32)
    cmask = np.zeros(MAX_COMP, bool)
    for i, c in enumerate(competitors):
        comp[i] = vector([c.get(k) for k in COMP])
        cmask[i] = True
    sales = sorted((r for r in (snapshot.get("sales") or []) if int(r["day"]) <= day),
                   key=lambda r: int(r["day"]))[-HISTORY:]
    hist = np.zeros((HISTORY, 8), np.float32)
    hmask = np.zeros(HISTORY, bool)
    for i, r in enumerate(sales, HISTORY - len(sales)):
        hist[i] = vector([day-int(r["day"]), r.get("sold"), r.get("produced"), r.get("stock")])
        hmask[i] = True
    state = {k: torch.from_numpy(v) for k, v in
             dict(own=own, market=market, comp=comp, cmask=cmask, hist=hist, hmask=hmask).items()}
    state["opened"] = torch.tensor(snapshot["opened"], dtype=torch.bool)
    return state


def encode(snapshot, action, schema_version=SCHEMA_VERSION):
    state = encode_state(snapshot, schema_version)
    state["action"] = encode_action(action, schema_version)
    return state

def read_rows(path):
    rows = []
    seen = set()
    with Path(path).open(encoding="utf-8") as src:
        for line in src:
            if not line.strip():
                continue
            row = json.loads(line)
            if row.get("schema_version") != SCHEMA_VERSION or row.get("engine_version") != ENGINE_VERSION:
                raise ValueError("Unsupported dataset or economic engine version; export fresh schema 3 data")
            if row["decision_id"] in seen:
                raise ValueError("Duplicate decision ID")
            seen.add(row["decision_id"])
            if int(row["snapshot"]["day"]) != int(row["decision_day"]):
                raise ValueError("Snapshot date mismatch")
            y = np.asarray(row["target"], dtype=np.float64)
            if y.shape != (4,) or not np.isfinite(y).all() or y[0] < 0 or y[2] < 0 or y[3] not in (0,1):
                raise ValueError("Invalid target")
            rows.append(row)
    return rows

def split_rows(rows, seed=42):
    # A seed can repeat across series: keep all games with that seed together.
    groups = sorted({int(r["seed"]) for r in rows})
    if len(groups) < 3:
        raise ValueError("Need >=3 distinct game seeds; preferably dozens per split.")
    rng = np.random.default_rng(seed)
    rng.shuffle(groups)
    ntest = max(1, round(len(groups)*.15))
    nval = max(1, round(len(groups)*.15))
    test, val = set(groups[:ntest]), set(groups[ntest:ntest+nval])
    train = set(groups[ntest+nval:])
    return tuple([r for r in rows if int(r["seed"]) in g] for g in (train,val,test))

class BotDataset(Dataset):
    def __init__(self, rows):
        self.rows = rows
    def __len__(self):
        return len(self.rows)
    def __getitem__(self, i):
        r = self.rows[i]
        return encode(r["snapshot"], r["action"]), torch.tensor(r["target"], dtype=torch.float32)

class RankPairs(Dataset):
    """Compare the best observed alternative with the others from the same rollout context."""

    def __init__(self, rows):
        groups = {}
        for row in rows:
            state_id = row.get("state_id")
            if not isinstance(state_id, str) or not state_id:
                raise ValueError("Ranking requires alternative rollouts with a shared state_id")
            groups.setdefault((row["seed"], state_id), []).append(row)

        self.pairs = []
        for group in groups.values():
            first = group[0]
            if any(row["snapshot"] != first["snapshot"] or
                   row["action"]["horizonDays"] != first["action"]["horizonDays"] for row in group):
                raise ValueError("Alternatives must have identical snapshots and horizons within a state_id")
            actions = {tuple(row["action"][field] for field in ACTION) for row in group}
            if len(actions) != len(group):
                raise ValueError("A state_id must contain distinct actions for one paired rollout")
            best = max(group, key=lambda row: row["target"][1])
            self.pairs.extend((best, row) for row in group if row["target"][1] < best["target"][1])
        if not self.pairs:
            raise ValueError("No comparable alternatives with different net capital")

    def __len__(self):
        return len(self.pairs)

    def __getitem__(self, index):
        winner, loser = self.pairs[index]
        return encode(winner["snapshot"], winner["action"]), encode_action(loser["action"])

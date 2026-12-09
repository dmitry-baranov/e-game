"""Shared training-data and action codec; no network layers."""
import math
from decimal import Decimal, ROUND_HALF_UP

import numpy as np
import torch

from .data import ACTION, encode_action

FIELDS = tuple(name for name in ACTION if name != "horizonDays")
INDICES = tuple(ACTION.index(name) for name in FIELDS)


def make_policy(version, width):
    if version == "v1":
        from econoformer_v1.model import PolicyNetwork
    elif version == "v2":
        from econoformer_v2.model import PolicyNetwork
    elif version == "v3":
        from econoformer_v3.model import PolicyNetwork
    else:
        raise ValueError("V4 uses the IQL actor")
    return PolicyNetwork(width)


def fit_action_stats(rows):
    logs = torch.stack([encode_action(r["action"])[list(INDICES)] for r in rows])
    stats = {"mean": logs.mean(0), "std": logs.std(0, unbiased=False).clamp(min=.1)}
    stats["bounds"] = {}
    for opened in (False, True):
        ids = [i for i, r in enumerate(rows) if r["snapshot"]["opened"] == opened]
        if ids:
            group = logs[ids]
            stats["bounds"][str(opened)] = [group.amin(0).tolist(), group.amax(0).tolist()]
    return stats


def weights(y, horizon_log, scale, risk_penalty, temperature):
    """Bounded reward-weighted BC, using factual cycle capital per day."""
    daily = y[:, 1] / torch.expm1(horizon_log).clamp(min=1)
    utility = daily / scale - risk_penalty * y[:, 3]
    return torch.exp((utility / temperature).clamp(-4, 4))


def action_mask(opened):
    mask = torch.ones((len(opened), len(FIELDS)), device=opened.device)
    mask[:, FIELDS.index("capacity")] = (~opened).float()
    mask[:, FIELDS.index("businessCreditAmount")] = opened.float()
    return mask


def decode_plan(logs, snapshot, bounds):
    """One actor output -> one bounded legal-shape plan, without search or forecasts."""
    if not isinstance(snapshot.get("opened"), bool):
        raise ValueError("Missing production stage")
    stage = str(snapshot["opened"])
    if stage not in bounds:
        raise ValueError("Unsupported production stage")
    arr = np.asarray(logs, dtype=np.float64)
    if arr.shape != (len(FIELDS),) or not np.isfinite(arr).all():
        raise ValueError("Non-finite policy output")
    low, high = np.asarray(bounds[stage], dtype=np.float64)
    if not np.isfinite(low).all() or not np.isfinite(high).all() or (low > high).any():
        raise ValueError("Invalid action bounds")
    values = dict(zip(FIELDS, np.expm1(np.clip(np.clip(arr, low, high), 0, math.log1p(1e15)))))

    def integer(key, lo, hi):
        return min(hi, max(lo, int(math.floor(values[key] + .5))))

    def money(key, lo, hi):
        value = min(hi, max(lo, values[key]))
        return float(Decimal(str(value)).quantize(Decimal(".01"), rounding=ROUND_HALF_UP))

    count = integer("productCount", 1, 1_000_000)
    if snapshot["opened"]:
        capacity = int(snapshot["capacity"])
        if not 1 <= capacity <= 1_000_000:
            raise ValueError("Invalid fixed capacity")
    else:
        capacity = integer("capacity", 1, 1_000_000)
    horizon = (count + capacity - 1) // capacity
    ads = integer("advertisingIntensity", 0, 7)
    return {
        "productCount": count, "price": money("price", .01, 1e9),
        "quality": money("quality", 0, 1),
        "assortment": integer("assortment", 1, count),
        "advertisingIntensity": ads,
        "advertisingDays": integer("advertisingDays", 1, horizon) if ads else 0,
        "businessCreditAmount": money("businessCreditAmount", 0, 1e15) if snapshot["opened"] else 0.,
        "horizonDays": horizon, "capacity": capacity,
    }

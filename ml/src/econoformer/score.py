"""Score alternative production actions at a common horizon."""
import argparse
import json
from pathlib import Path

import torch

from .data import ACTION, ENGINE_VERSION, SCHEMA_VERSION, TARGETS, encode, encode_action
from .model import EconoFormer


class Forecaster:
    def __init__(self, checkpoint, device="cpu", include_agent=True):
        self.device = device
        saved = torch.load(checkpoint, map_location=device, weights_only=True)
        self.schema_version = saved["schema_version"]
        if self.schema_version not in (2, SCHEMA_VERSION) or saved.get("engine_version") != ENGINE_VERSION:
            raise ValueError("Unsupported checkpoint schema")
        self.stages = saved["trained_stages"] if self.schema_version == SCHEMA_VERSION else [True]
        n_features = len(ACTION) if self.schema_version == SCHEMA_VERSION else len(ACTION) - 1
        config = dict(saved["config"])
        if "iql_config" in saved:
            config.setdefault("version", "v4")
        self.model = EconoFormer(**config, action_features=n_features).to(device)
        self.model.load_state_dict(saved["state_dict"])
        self.model.eval()
        self.mean = saved["mean"]
        self.std = saved["std"]
        self.agent = None
        self.iql_stages = saved.get("iql_trained_stages", [])
        if include_agent and "iql_config" in saved:
            from econoformer_v4.iql import IQL

            self.agent = IQL(**saved["iql_config"]).to(device)
            self.agent.load_state_dict(saved["iql_state_dict"])
            self.agent.eval()

    @torch.inference_mode()
    def forecasts(self, snapshot, actions):
        if not actions:
            return []
        if snapshot.get("opened") not in self.stages:
            raise ValueError("Checkpoint was not trained for this production stage")
        if len({a["horizonDays"] for a in actions}) != 1:
            raise ValueError("Compare only equal-horizon plans until fixed-horizon outcomes are available")

        first = encode(snapshot, actions[0], self.schema_version)
        batched = {k: v.unsqueeze(0).to(self.device) for k, v in first.items()}
        state = self.model.encode_state(batched)
        competitors = self.model.competitor_tokens(batched)
        if competitors is not None:
            tokens, mask = competitors
            competitors = tokens.expand(len(actions), -1, -1), mask.expand(len(actions), -1)
        encoded = torch.stack([first["action"]] + [
            encode_action(action, self.schema_version) for action in actions[1:]
        ]).to(self.device)
        prediction = self.model.score(state.expand(len(actions), -1), encoded, competitors)
        results = torch.cat([
            prediction[:, :3] * self.std + self.mean,
            prediction[:, 3:4].sigmoid(),
        ], dim=1)
        results[:, 0].clamp_(min=0)
        results[:, 2].clamp_(min=0)
        if not results.isfinite().all():
            raise ValueError("Non-finite forecast")
        response = [dict(zip(TARGETS, values)) for values in results.cpu().tolist()]
        if self.model.quantiles:
            q = prediction[:, 4:].reshape(-1, 3, 3) * self.std[None, :, None] + self.mean[None, :, None]
            q[:, (0, 2), :] = q[:, (0, 2), :].clamp(min=0)
            if not q.isfinite().all():
                raise ValueError("Non-finite quantiles")
            for row, qs in zip(response, q.cpu().tolist()):
                row["quantiles"] = {name: dict(zip(("p10", "p50", "p90"), values))
                                    for name, values in zip(TARGETS[:3], qs)}
        if self.agent is not None and snapshot["opened"] in self.iql_stages:
            values, policy = self.agent.candidate_scores(batched, encoded)
            if not (values.isfinite().all() and policy.isfinite().all()):
                raise ValueError("Non-finite IQL score")
            for row, q, logp in zip(response, values.cpu().tolist(), policy.cpu().tolist()):
                row.update(strategic_value=q, policy_score=logp)
        return response


class Recommender:
    """Direct state-to-action inference; optional forecast explains only that action."""
    def __init__(self, checkpoint, device="cpu"):
        from .policy import make_policy
        self.device = device
        saved = torch.load(checkpoint, map_location=device, weights_only=True)
        if (saved.get("policy_format") != 1 or saved["schema_version"] != SCHEMA_VERSION
                or saved["engine_version"] != ENGINE_VERSION):
            raise ValueError("Train a direct policy checkpoint first")
        self.stages = saved["trained_stages"]
        self.stats = saved["action_stats"]
        self.version = saved["model_version"]
        if self.version == "v4":
            from econoformer_v4.iql import IQL
            self.policy = IQL(**saved["iql_config"]).to(device)
            self.policy.load_state_dict(saved["iql_state_dict"])
        else:
            self.policy = make_policy(self.version, saved["width"]).to(device)
            self.policy.load_state_dict(saved["policy_state_dict"])
        self.policy.eval()
        self.auxiliary = Forecaster(checkpoint, device, include_agent=False) if "state_dict" in saved else None

    @torch.inference_mode()
    def recommend(self, snapshot, max_cash_risk=.2):
        from .data import encode_state
        from .policy import INDICES, decode_plan
        if not 0 <= max_cash_risk <= 1:
            raise ValueError("Invalid risk limit")
        if snapshot.get("opened") not in self.stages:
            raise ValueError("Unsupported production stage")
        b = {k: v.unsqueeze(0).to(self.device) for k,v in encode_state(snapshot).items()}
        if self.version == "v4":
            logs = self.policy.recommend(b)[0, list(INDICES)]
        else:
            logs = self.policy(b)[0] * self.stats["std"] + self.stats["mean"]
        plan = decode_plan(logs.cpu().numpy(), snapshot, self.stats["bounds"])
        forecast = self.auxiliary.forecasts(snapshot, [plan])[0] if self.auxiliary else None
        if forecast is not None and forecast["cash_zero_risk"] > max_cash_risk:
            return {"action": None, "forecast": forecast, "reason": "risk_limit_exceeded"}
        return {"action": plan, "forecast": forecast, "reason": None}


def score_candidates(checkpoint, snapshot, actions, device="cpu"):
    if not actions:
        return []
    forecasts = Forecaster(checkpoint, device).forecasts(snapshot, actions)
    return [{"action": action, "forecast": forecast} for action, forecast in zip(actions, forecasts)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkpoint", required=True)
    parser.add_argument("--input", required=True, help="JSON with snapshot; actions only for explicit diagnostic mode")
    parser.add_argument("--device", default="cpu")
    parser.add_argument("--forecast", action="store_true", help="Legacy forecast diagnostic")
    args = parser.parse_args()
    request = json.loads(Path(args.input).read_text(encoding="utf-8"))
    results = (score_candidates(args.checkpoint, request["snapshot"], request["actions"], args.device)
               if args.forecast else Recommender(args.checkpoint, args.device).recommend(
                   request["snapshot"], request.get("maxCashRisk", .2)))
    print(json.dumps(results, indent=2, ensure_ascii=False, allow_nan=False))


if __name__ == "__main__":
    main()

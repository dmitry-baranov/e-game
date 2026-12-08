"""Score alternative production actions at a common horizon."""
import argparse
import json
from pathlib import Path

import torch

from .data import ACTION, ENGINE_VERSION, SCHEMA_VERSION, TARGETS, encode, encode_action
from .model import EconoFormer


class Forecaster:
    def __init__(self, checkpoint, device="cpu"):
        self.device = device
        saved = torch.load(checkpoint, map_location=device, weights_only=True)
        self.schema_version = saved["schema_version"]
        if self.schema_version not in (2, SCHEMA_VERSION) or saved.get("engine_version") != ENGINE_VERSION:
            raise ValueError("Unsupported checkpoint schema")
        self.stages = saved["trained_stages"] if self.schema_version == SCHEMA_VERSION else [True]
        n_features = len(ACTION) if self.schema_version == SCHEMA_VERSION else len(ACTION) - 1
        self.model = EconoFormer(**saved["config"], action_features=n_features).to(device)
        self.model.load_state_dict(saved["state_dict"])
        self.model.eval()
        self.mean = saved["mean"]
        self.std = saved["std"]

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
            prediction[:, 3:].sigmoid(),
        ], dim=1)
        results[:, 0].clamp_(min=0)
        results[:, 2].clamp_(min=0)
        if not results.isfinite().all():
            raise ValueError("Non-finite forecast")
        return [dict(zip(TARGETS, values)) for values in results.cpu().tolist()]


def score_candidates(checkpoint, snapshot, actions, device="cpu"):
    if not actions:
        return []
    forecasts = Forecaster(checkpoint, device).forecasts(snapshot, actions)
    return [{"action": action, "forecast": forecast} for action, forecast in zip(actions, forecasts)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkpoint", required=True)
    parser.add_argument("--input", required=True, help="JSON with snapshot and actions")
    parser.add_argument("--device", default="cpu")
    args = parser.parse_args()
    request = json.loads(Path(args.input).read_text(encoding="utf-8"))
    results = score_candidates(args.checkpoint, request["snapshot"], request["actions"], args.device)
    print(json.dumps(results, indent=2, ensure_ascii=False, allow_nan=False))


if __name__ == "__main__":
    main()

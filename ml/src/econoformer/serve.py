"""Serve a trained EconoFormer checkpoint on the internal game network."""
import argparse
import hashlib
import json
from http.server import BaseHTTPRequestHandler, HTTPServer

import torch

from .score import Forecaster, Recommender


def forecast_payload(p):
    if p is None:
        return None
    return {
        "sales": p["sales"], "capitalChange": p["net_capital_change"],
        "stock": p["ending_stock"], "cashRisk": p["cash_zero_risk"],
        **({"capitalQuantiles": p["quantiles"]["net_capital_change"],
            "salesQuantiles": p["quantiles"]["sales"],
            "stockQuantiles": p["quantiles"]["ending_stock"]} if "quantiles" in p else {}),
        **({"strategicValue": p["strategic_value"], "policyScore": p["policy_score"]} if "policy_score" in p else {}),
    }


def handler_for(forecaster, checkpoint_sha256=None):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(5)
            super().setup()

        def do_POST(self):
            if self.path not in ("/forecast", "/recommend"):
                self.send_error(404)
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= 131072:
                    self.send_error(413)
                    return
                request = json.loads(self.rfile.read(size))
                snapshot = request["snapshot"]
                if not isinstance(snapshot, dict):
                    raise ValueError("Invalid snapshot")
                if self.path == "/recommend":
                    if not isinstance(forecaster, Recommender) or "actions" in request:
                        raise ValueError("A direct policy and state-only request are required")
                    result = forecaster.recommend(snapshot, request.get("maxCashRisk", .2))
                    result["forecast"] = forecast_payload(result["forecast"])
                else:
                    diagnostic = forecaster.auxiliary if isinstance(forecaster, Recommender) else forecaster
                    actions = request["actions"]
                    if diagnostic is None or not isinstance(actions, list) or not 1 <= len(actions) <= 32:
                        raise ValueError("Forecast diagnostic unavailable")
                    result = [forecast_payload(p) for p in diagnostic.forecasts(snapshot, actions)]
                payload = json.dumps(result, allow_nan=False).encode()
            except (KeyError, ValueError, TypeError, AttributeError, OverflowError):
                self.send_error(422, "Invalid request or unsupported production stage")
                return
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            if checkpoint_sha256:
                self.send_header("X-EconoFormer-Checkpoint-SHA256", checkpoint_sha256)
                self.send_header("X-EconoFormer-Version", getattr(forecaster, "version", "forecast"))
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkpoint", required=True)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8090)
    parser.add_argument("--device", default="cpu")
    args = parser.parse_args()
    torch.set_num_threads(1)
    saved = torch.load(args.checkpoint, map_location="cpu", weights_only=True)
    forecaster = (Recommender if saved.get("policy_format") == 1 else Forecaster)(args.checkpoint, args.device)
    with open(args.checkpoint, "rb") as f:
        checkpoint_sha256 = hashlib.file_digest(f, "sha256").hexdigest()
    with HTTPServer((args.host, args.port), handler_for(forecaster, checkpoint_sha256)) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()


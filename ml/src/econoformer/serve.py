"""Serve a trained EconoFormer checkpoint on the internal game network."""
import argparse
import json
from http.server import BaseHTTPRequestHandler, HTTPServer

import torch

from .score import Forecaster


def handler_for(forecaster):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(5)
            super().setup()

        def do_POST(self):
            if self.path != "/forecast":
                self.send_error(404)
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= 131072:
                    self.send_error(413)
                    return
                request = json.loads(self.rfile.read(size))
                snapshot, actions = request["snapshot"], request["actions"]
                if not isinstance(snapshot, dict) or not isinstance(actions, list) or not 1 <= len(actions) <= 32:
                    raise ValueError("Invalid request")
                predictions = forecaster.forecasts(snapshot, actions)
                payload = json.dumps([{
                    "sales": p["sales"],
                    "capitalChange": p["net_capital_change"],
                    "stock": p["ending_stock"],
                    "cashRisk": p["cash_zero_risk"],
                    **({"capitalQuantiles": p["quantiles"]["net_capital_change"],
                        "salesQuantiles": p["quantiles"]["sales"],
                        "stockQuantiles": p["quantiles"]["ending_stock"]} if "quantiles" in p else {}),
                    **({"strategicValue": p["strategic_value"], "policyScore": p["policy_score"]}
                       if "policy_score" in p else {}),
                } for p in predictions], allow_nan=False).encode()
            except (KeyError, ValueError, TypeError, AttributeError, OverflowError):
                self.send_error(422, "Invalid request or unsupported production stage")
                return
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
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
    forecaster = Forecaster(args.checkpoint, args.device)
    with HTTPServer((args.host, args.port), handler_for(forecaster)) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()

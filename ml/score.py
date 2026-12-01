"""Offline inference prototype: score externally validated candidate actions."""
import argparse
import json
from pathlib import Path
import torch
from econoformer.data import encode, TARGETS
from econoformer.model import EconoFormer

@torch.inference_mode()
def score_candidates(checkpoint, snapshot, actions, device="cpu"):
    if not actions:
        return []
    if len({a["horizonDays"] for a in actions}) != 1:
        raise ValueError("Compare only equal-horizon plans until fixed-horizon model is implemented")
    saved=torch.load(checkpoint,map_location=device,weights_only=True)
    if saved["schema_version"]!=2 or saved.get("engine_version")!="economy-v2":
        raise ValueError("Unsupported schema")
    model=EconoFormer(**saved["config"]).to(device).eval()
    # All candidate actions share the same state representation.
    first=encode(snapshot,actions[0])
    state=model.encode_state({k:v.unsqueeze(0).to(device) for k,v in first.items()})
    a=torch.stack([encode(snapshot,x)["action"] for x in actions]).to(device)
    p=model.score(state.expand(len(actions),-1),a)
    p=torch.cat([p[:,:3]*saved["std"]+saved["mean"],p[:,3:].sigmoid()],1)
    p[:,0].clamp_(min=0); p[:,2].clamp_(min=0)
    return [{"action":a,"forecast":dict(zip(TARGETS,v))}
            for a,v in zip(actions,p.cpu().tolist())]

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--checkpoint",required=True)
    ap.add_argument("--input",required=True,help="JSON with snapshot and actions")
    ap.add_argument("--device",default="cpu")
    args=ap.parse_args()
    req=json.loads(Path(args.input).read_text())
    results=score_candidates(args.checkpoint,req["snapshot"],req["actions"],args.device)
    print(json.dumps(results,indent=2,ensure_ascii=False,allow_nan=False))

if __name__=="__main__":
    main()

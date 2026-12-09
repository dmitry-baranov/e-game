"""V1: independent point-forecast MLP, without competitors or history."""
import torch
from torch import nn
from econoformer.data import OWN, MARKET, ACTION


def mlp(a, b, c):
    return nn.Sequential(nn.Linear(a, b), nn.GELU(), nn.Linear(b, c), nn.LayerNorm(c))


class EconoFormer(nn.Module):
    def __init__(self, width=64, variant="basic", action_features=len(ACTION), quantiles=False):
        super().__init__()
        if width <= 0 or width % 4 or variant != "basic" or quantiles:
            raise ValueError("V1 supports basic point forecasts only")
        self.variant = variant
        self.quantiles = False
        self.own = mlp(2 * (len(OWN) + 2), width, width)
        self.market = mlp(2 * len(MARKET), width, width)
        self.competitors = self.history = self.action_attention = None
        self.fusion = mlp(width * 2, width * 2, width)
        self.action = mlp(2 * action_features, width, width)
        self.decoder = mlp(width * 2, width * 2, width)
        self.heads = nn.ModuleList([nn.Linear(width, 1) for _ in range(4)])

    def encode_state(self, b):
        n = len(MARKET)
        market = b["market"]
        # Drop competitor count and its missing-value indicator.
        market = torch.cat((market[..., :n], market[..., n+1:2*n+1]), dim=-1)
        return self.fusion(torch.cat((self.own(b["own"]), self.market(market)), dim=-1))

    def competitor_tokens(self, batch):
        return None

    def score(self, state, action, competitors=None):
        z = self.decoder(torch.cat((state, self.action(action)), dim=-1))
        return torch.cat([head(z) for head in self.heads], dim=-1)

    def forward(self, batch):
        return self.score(self.encode_state(batch), batch["action"])


class PolicyNetwork(EconoFormer):
    """Direct state-to-plan policy, no action input."""
    def __init__(self, width=64):
        super().__init__(width, "basic")
        del self.action, self.decoder, self.heads, self.action_attention
        self.policy_head = nn.Linear(width, len(ACTION) - 1)  # horizon derives from count/capacity

    def forward(self, batch):
        return self.policy_head(self.encode_state(batch))

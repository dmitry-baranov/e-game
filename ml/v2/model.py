"""V2: independent point-forecast model with Set Attention, no sales history."""
import torch
from torch import nn
from econoformer.data import OWN, MARKET, COMP, ACTION


def mlp(a, b, c):
    return nn.Sequential(nn.Linear(a, b), nn.GELU(), nn.Linear(b, c), nn.LayerNorm(c))


class SetEncoder(nn.Module):
    def __init__(self, dim_in, width):
        super().__init__()
        self.project = nn.Linear(dim_in, width)
        self.cls = nn.Parameter(torch.zeros(1, 1, width))
        self.blocks = nn.TransformerEncoder(
            nn.TransformerEncoderLayer(width, 4, width * 2, dropout=.1,
                                       activation="gelu", batch_first=True, norm_first=True),
            1, enable_nested_tensor=False)
        self.norm = nn.LayerNorm(width)

    def forward(self, x, mask):
        z = self.project(x)
        z = torch.cat((self.cls.expand(x.shape[0], -1, -1), z), dim=1)
        valid = torch.cat((torch.ones_like(mask[:, :1]), mask), dim=1)
        return self.norm(self.blocks(z, src_key_padding_mask=~valid)[:, 0])


class EconoFormer(nn.Module):
    def __init__(self, width=64, variant="no_history", action_features=len(ACTION), quantiles=False):
        super().__init__()
        if width <= 0 or width % 4 or variant != "no_history" or quantiles:
            raise ValueError("V2 supports no_history point forecasts only")
        self.variant = variant
        self.quantiles = False
        self.own = mlp(2 * (len(OWN) + 2), width, width)
        self.market = mlp(2 * (len(MARKET) + 1), width, width)
        self.competitors = SetEncoder(2 * len(COMP), width)
        self.history = self.action_attention = None
        # Keep the legacy fusion shape: the fourth input is a zero vector.
        self.fusion = mlp(width * 4, width * 2, width)
        self.action = mlp(2 * action_features, width, width)
        self.decoder = mlp(width * 2, width * 2, width)
        self.heads = nn.ModuleList([nn.Linear(width, 1) for _ in range(4)])

    def load_state_dict(self, state_dict, strict=True, assign=False):
        # Old no_history checkpoints contain unused temporal parameters.
        state_dict = {key: value for key, value in state_dict.items()
                      if not key.startswith("history.")}
        return super().load_state_dict(state_dict, strict=strict, assign=assign)

    def encode_state(self, b):
        own = self.own(b["own"])
        market = self.market(b["market"])
        comp = self.competitors(b["comp"], b["cmask"])
        return self.fusion(torch.cat((own, market, comp, torch.zeros_like(own)), dim=-1))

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
        super().__init__(width, "no_history")
        del self.action, self.decoder, self.heads, self.action_attention
        self.policy_head = nn.Linear(width, len(ACTION) - 1)  # horizon derives from count/capacity

    def forward(self, batch):
        return self.policy_head(self.encode_state(batch))

"""V3: independent temporal, competitive and quantile forecast architecture."""
import torch
from torch import nn
from econoformer.data import OWN, MARKET, COMP, ACTION, HISTORY

def mlp(a,b,c):
    return nn.Sequential(nn.Linear(a,b), nn.GELU(), nn.Linear(b,c), nn.LayerNorm(c))

class SequenceEncoder(nn.Module):
    def __init__(self, dim_in, width, layers, positional, attention=True):
        super().__init__()
        self.project = nn.Linear(dim_in,width)
        self.cls = nn.Parameter(torch.zeros(1,1,width))
        self.pos = nn.Parameter(torch.zeros(1,HISTORY+1,width)) if positional else None
        self.attention = attention
        if attention:
            self.blocks = nn.TransformerEncoder(
                nn.TransformerEncoderLayer(width,4,width*2,dropout=.1,
                                           activation="gelu",batch_first=True,norm_first=True),
                layers, enable_nested_tensor=False)
        self.norm = nn.LayerNorm(width)
    def forward(self, x, mask):
        z = self.project(x)
        if not self.attention:
            return self.norm((z*mask.unsqueeze(-1)).sum(1)/mask.sum(1,keepdim=True).clamp(min=1))
        z = torch.cat([self.cls.expand(x.shape[0],-1,-1),z],dim=1)
        if self.pos is not None:
            z = z + self.pos[:, :z.shape[1]]
        # CLS is always present, even for an empty history / set.
        valid = torch.cat([torch.ones_like(mask[:, :1]),mask],dim=1)
        return self.norm(self.blocks(z,src_key_padding_mask=~valid)[:,0])

class EconoFormer(nn.Module):
    def __init__(self, width=64, variant="full", action_features=len(ACTION), quantiles=False):
        super().__init__()
        if width % 4 or variant not in ("basic","full","pooled","no_history","no_competitors","action_attention"):
            raise ValueError("Invalid model configuration")
        self.variant = variant
        self.quantiles = quantiles
        self.own = mlp(2*(len(OWN)+2),width,width)
        basic = variant == "basic"
        self.market = mlp(2*(len(MARKET) + (not basic)),width,width)
        self.competitors = None if basic else SequenceEncoder(2*len(COMP),width,1,False,variant!="pooled")
        self.history = None if basic else SequenceEncoder(8,width,2,True,variant!="pooled")
        self.fusion = mlp(width*(2 if basic else 4),width*2,width)
        self.action = mlp(2*action_features,width,width)
        self.action_attention = nn.MultiheadAttention(width, 4, batch_first=True) if variant == "action_attention" else None
        self.decoder = mlp(width * (3 if self.action_attention is not None else 2), width*2, width)
        self.heads = nn.ModuleList([nn.Linear(width,1) for _ in range(4)])
        if quantiles:
            self.quantile_head = nn.Linear(width, 9)
    def encode_state(self, b):
        own = self.own(b["own"])
        market_features = b["market"]
        if self.variant == "basic":
            # Exclude both the competitor count and its missing-value indicator.
            n = len(MARKET)
            market_features = torch.cat((market_features[..., :n],
                                         market_features[..., n+1:2*n+1]), dim=-1)
            return self.fusion(torch.cat((own, self.market(market_features)), dim=-1))
        market = self.market(market_features)
        comp = self.competitors(b["comp"],b["cmask"]) if self.variant!="no_competitors" else torch.zeros_like(own)
        hist = self.history(b["hist"],b["hmask"]) if self.variant!="no_history" else torch.zeros_like(own)
        return self.fusion(torch.cat([own,market,comp,hist],dim=-1))
    def competitor_tokens(self, batch):
        if self.action_attention is None:
            return None
        competitors = self.competitors.project(batch["comp"])
        mask = batch["cmask"]
        # The stable CLS token keeps an empty opening market valid.
        tokens = torch.cat([self.competitors.cls.expand(len(competitors), -1, -1), competitors], dim=1)
        valid = torch.cat([torch.ones_like(mask[:, :1]), mask], dim=1)
        return tokens, ~valid

    def score(self, state, action, competitors=None):
        plan = self.action(action)
        features = [state, plan]
        if competitors is not None:
            tokens, mask = competitors
            context, _ = self.action_attention(plan.unsqueeze(1), tokens, tokens,
                                               key_padding_mask=mask, need_weights=False)
            features.append(context[:, 0])
        z = self.decoder(torch.cat(features, dim=-1))
        point = torch.cat([head(z) for head in self.heads], dim=-1)
        if not self.quantiles:
            return point
        raw = self.quantile_head(z).reshape(-1, 3, 3)
        median = raw[..., 1]
        ordered = torch.stack((median - nn.functional.softplus(raw[..., 0]),
                               median, median + nn.functional.softplus(raw[..., 2])), dim=-1)
        return torch.cat((point, ordered.flatten(1)), dim=-1)

    def forward(self, batch):
        return self.score(self.encode_state(batch), batch["action"], self.competitor_tokens(batch))


class PolicyNetwork(EconoFormer):
    """Direct state-to-plan policy, no action input."""
    def __init__(self, width=64):
        super().__init__(width, "action_attention")
        del self.action, self.decoder, self.heads, self.action_attention
        self.policy_head = nn.Linear(width, len(ACTION) - 1)  # horizon derives from count/capacity

    def forward(self, batch):
        return self.policy_head(self.encode_state(batch))

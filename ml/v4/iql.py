"""Offline IQL for accepted production decisions (semi-Markov transitions)."""
import copy
import math
import torch
from torch import nn
from torch.nn import functional as F
from torch.utils.data import Dataset
from econoformer.data import ACTION, encode
from .model import EconoFormer


class Transitions(Dataset):
    """Only actual transitions; never invent a terminal for missing data."""
    def __init__(self, rows, risk_cost=0.0):
        self.rows = []
        self.risk_cost = risk_cost
        for r in rows:
            if r.get("transition_version") != 1:
                raise ValueError("Re-export games with transition metadata for IQL")
            nxt, terminal, reward = r.get("next_snapshot"), r.get("terminal"), r.get("reward")
            elapsed = int(r["next_day"]) - int(r["decision_day"])
            if reward is None or not math.isfinite(reward) or elapsed < r["action"]["horizonDays"]:
                continue
            if not isinstance(terminal, bool) or (terminal and nxt is not None):
                raise ValueError("Invalid terminal")
            if not terminal and (not isinstance(nxt, dict) or nxt.get("day") != r["next_day"]
                                 or nxt.get("gameId") != r["snapshot"].get("gameId")):
                continue
            self.rows.append(r)
        if not self.rows:
            raise ValueError("No complete offline transitions")

    def __len__(self):
        return len(self.rows)

    def __getitem__(self, index):
        r = self.rows[index]
        current = encode(r["snapshot"], r["action"])
        # V ignores action; terminal placeholder is never bootstrapped.
        nxt = encode(r["next_snapshot"] or r["snapshot"], r["action"])
        return current, nxt, torch.tensor(r["reward"] - (self.risk_cost * r["target"][3] if self.risk_cost else 0.), dtype=torch.float32), torch.tensor(
            r["next_day"] - r["decision_day"], dtype=torch.float32), torch.tensor(r["terminal"])


class QNetwork(EconoFormer):
    def __init__(self, width, variant):
        super().__init__(width, variant)
        self.heads = nn.ModuleList([nn.Linear(width, 1) for _ in range(2)])


class StateNetwork(EconoFormer):
    def __init__(self, width, variant, output):
        super().__init__(width, variant)
        del self.heads, self.action, self.decoder, self.action_attention
        self.output = nn.Linear(width, output)

    def forward(self, batch):
        return self.output(self.encode_state(batch))


class IQL(nn.Module):
    """Twin Q, EMA target Q, expectile V and advantage-weighted Gaussian actor."""
    def __init__(self, width=64, variant="action_attention", reward_scale=1.0,
                 gamma=.99, expectile=.7, beta=3., tau=.005, actor_std=.5):
        super().__init__()
        self.q = QNetwork(width, variant)
        self.target_q = copy.deepcopy(self.q).requires_grad_(False).eval()
        self.v = StateNetwork(width, variant, 1)
        self.actor = StateNetwork(width, variant, len(ACTION))
        self.reward_scale = reward_scale
        self.gamma, self.expectile, self.beta, self.tau, self.actor_std = gamma, expectile, beta, tau, actor_std

    def train(self, mode=True):
        super().train(mode)
        self.target_q.eval()
        return self

    def losses(self, b, nxt, reward, elapsed, terminal):
        with torch.no_grad():
            q = self.target_q(b).min(dim=-1).values
        v = self.v(b).squeeze(-1)
        advantage = q - v
        v_loss = (torch.where(advantage > 0, self.expectile, 1-self.expectile) * advantage.square()).mean()
        with torch.no_grad():
            target = reward / self.reward_scale + self.gamma ** elapsed * (~terminal).float() * self.v(nxt).squeeze(-1)
            weight = torch.exp((self.beta * advantage.detach()).clamp(max=math.log(100.)))
        q_loss = F.mse_loss(self.q(b), target.unsqueeze(-1).expand(-1, 2))
        # Fixed-variance Gaussian in signed-log action space; constant terms omitted.
        error = ((self.actor(b) - b["action"][:, :len(ACTION)]) / self.actor_std).square()
        # Horizon is derived; capacity is fixed after opening, business credit absent before opening.
        if "opened" in b:
            mask = torch.ones_like(error)
            mask[:, ACTION.index("horizonDays")] = 0
            mask[:, ACTION.index("capacity")] = (~b["opened"]).float()
            mask[:, ACTION.index("businessCreditAmount")] = b["opened"].float()
            error = error * mask
        log_score = -error.sum(-1) / 2
        policy_loss = -(weight * log_score).mean()
        return q_loss, v_loss, policy_loss

    @torch.no_grad()
    def update_target(self):
        for target, online in zip(self.target_q.parameters(), self.q.parameters()):
            target.lerp_(online, self.tau)

    @torch.no_grad()
    def recommend(self, batch):
        """Actor mean in signed-log action coordinates; no candidate search."""
        return self.actor(batch)

    @torch.no_grad()
    def candidate_scores(self, batch, actions):
        state = self.q.encode_state(batch)
        comp = self.q.competitor_tokens(batch)
        if comp is not None:
            comp = tuple(t.expand(len(actions), *t.shape[1:]) for t in comp)
        value = self.q.score(state.expand(len(actions), -1), actions, comp).min(dim=-1).values
        actor = self.actor(batch)
        policy_score = -((actor - actions[:, :len(ACTION)]) / self.actor_std).square().sum(-1) / 2
        return value * self.reward_scale, policy_score

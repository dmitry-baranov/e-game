# V3 — Temporal + Set Transformer

Вход: V2 + история.

История 7 дней; encoder рынка, компании, конкурентов и истории → policy head. Reward-weighted BC плюс независимый прогноз с action cross-attention, quantiles и cash risk.

Выход: цена, партия, качество, ассортимент, интенсивность и дни рекламы, кредит, мощность; horizonDays выводится из партии и мощности. Java проверяет, игрок подтверждает. Не передавать список кандидатов.

```bash
# Из ml
econo-train --version v3 --data data/bots.jsonl --out artifacts/v3 --validation-only
```

[Общая архитектура](../ARCHITECTURE.md) · [Обучение](../TRAINING.md)

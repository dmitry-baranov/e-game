# V2 — Set Transformer

Вход: V1 + конкуренты.

Отдельная версия слоёв: MLP и Set Transformer предложения конкурентов, затем fusion и policy head. Reward-weighted BC; без истории и численного прогноза.

Выход: цена, партия, качество, ассортимент, интенсивность и дни рекламы, кредит, мощность; horizonDays выводится из партии и мощности. Java проверяет, игрок подтверждает. Не передавать список кандидатов.

```bash
# Из ml
econo-train --version v2 --data data/bots.jsonl --out artifacts/v2 --validation-only
```

[Общая архитектура](../ARCHITECTURE.md) · [Обучение](../TRAINING.md)

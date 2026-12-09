# Четыре независимые версии EconoFormer

| Версия | Вход | Архитектура | Метод обучения | Дополнительный выход |
|---|---|---|---|---|
| [V1](v1/README.md) | Предприятие, рынок | MLP | Reward-weighted Behavior Cloning | Нет |
| [V2](v2/README.md) | V1 + конкуренты | MLP + Set Transformer | Reward-weighted BC | Нет |
| [V3](v3/README.md) | V2 + история | MLP + Set + Temporal Transformer | Reward-weighted BC, отдельный supervised forecast | Quantile Regression и риск |
| [V4](v4/README.md) | V3 | IQL: Actor, twin Q, V + отдельный forecast | Offline IQL + Quantile Regression | Квантили и риск |

Все версии возвращают один производственный план. Общими остаются только данные, тренировочный цикл и API, а не нейросетевые слои. Активный этап V1: обучить, настроить, проверить на новых играх, сравнить с ботами, показать научному руководителю. Следующий этап только после сравнения V1.

Из ml после установки пакета:
```bash
econo-train --data data/bots.jsonl --out artifacts/v1 --version v1 --device cpu --width 16 --epochs 2 --validation-only
# Аналогично --version v2/v3/v4, отдельная папка artifacts для каждой версии.
```

V4 требует полных offline transitions. V3/V4 прогнозируют один предложенный план: forecast не выбирает действие. Нельзя использовать ошибку регрессии как доказательство прибыльности. Сравнение — см. [TRAINING.md](TRAINING.md).

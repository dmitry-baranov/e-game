# V4 — Hybrid (конечная архитектура)

```mermaid
flowchart TD
    S[Снимок и допустимые планы] --> F[V3 Forecast + Quantile]
    S --> I[IQL: Q, V, Actor]
    F --> O[Фильтр риска и выбор плана]
    I --> O
    O --> P[Рекомендация игроку]
```

Добавляем IQL на реальных исторических переходах между решениями. Forecast и IQL обучаются независимо. После фильтра риска Java ранжирует кандидаты по policyScore. Изучаем долгосрочный экономический результат. Полные схемы и формализация — [ARCHITECTURE.md](../ARCHITECTURE.md), [ECONOFORMER.md](../docs/ECONOFORMER.md). Opponent Modeling не добавляем.


Статус: будущий этап, код существует. До V4 сначала проверить V1–V3. Команда: `python train.py --variant action_attention --quantiles --iql --data data/bots.jsonl --out artifacts/v4 --split-seed 42 --validation-only`. Подбор IQL и игровая оценка — [TRAINING.md](../TRAINING.md).

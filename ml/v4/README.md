# V4 — Hybrid (конечная архитектура)

```mermaid
flowchart TD
    S[Снимок и допустимые планы] --> F[V3 Forecast + Quantile]
    S --> I[IQL: Q, V, Actor]
    F --> O[Фильтр риска и выбор плана]
    I --> O
    O --> P[Рекомендация игроку]
```

Добавляем IQL на реальных исторических переходах между решениями. Forecast и IQL обучаются независимо. После фильтра риска Java ранжирует кандидаты по policyScore. Изучаем долгосрочный экономический результат. Полные схемы и формализация — [ARCHITECTURE.md](../ARCHITECTURE.md), [ECONOFORMER.md](ECONOFORMER.md). Opponent Modeling не добавляем.


Статус: гибридная архитектура уже реализована в коде; обучение на реальных данных отложено до завершения V1–V3. До V4 сначала проверить V1–V3. Команда: `python train.py --variant action_attention --quantiles --iql --data data/bots.jsonl --out artifacts/v4 --split-seed 42 --validation-only`. Подбор IQL и игровая оценка — [TRAINING.md](../TRAINING.md).

## Реализация V4

- [ECONOFORMER.md](ECONOFORMER.md) — подробная архитектура, входы/выходы, обучение и API.
- [iql.py](iql.py) — реализация IQL, Q/V/actor и offline-переходов. Устанавливается как пакет `econoformer_v4` вместе с общим `econoformer` через `pip install -e .` из ml.
- [diagrams/](diagrams/) — исходники Graphviz и готовые SVG полной архитектуры, обучения и IQL.

- [model.py](model.py) — собственная реализация MLP, Set/Temporal Attention, Action Cross-Attention и квантильных голов. IQL использует только энкодеры V4, без импортов V1–V3.

Общие инфраструктурные компоненты остаются в [src/econoformer](../src/econoformer): data.py, train.py, score.py, serve.py и выбор версии. Слои модели не разделяются между версиями. IQL подключается только при выборе гибридного режима обучения или загрузке соответствующего checkpoint. Старый импорт `econoformer.iql` сохранён для совместимости.

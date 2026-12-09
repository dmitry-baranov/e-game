# V3 — Temporal & Quantile

**Код:** [model.py](model.py) — самостоятельная реализация со своими слоями; не импортирует другие версии. Общий формат данных, CLI и API находятся в [src/econoformer](../src/econoformer).

```mermaid
flowchart TD
    A[Предприятие и рынок] --> S[State Encoder]
    B[Конкуренты] --> T[Set Attention]
    H[История 7 дней] --> U[Temporal Transformer]
    T --> S
    U --> S
    S --> D[Action-conditioned Decoder]
    B --> X[Action Cross-Attention]
    C[План] --> X
    C --> D
    X --> D
    D --> O[Точечные прогнозы]
    D --> Q[P10 / P50 / P90]
```

Добавляем историю, зависимость внимания к конкурентам от оцениваемого действия и прогнозные интервалы. Предсказываем P10/P50/P90 продаж, капитала и остатков с Pinball Loss. Квантили пока информируют игрока, а не ранжируют планы. Проверяем качество истории, attention и калибровку интервалов. Чтобы изолировать эффект каждого блока, сравниваем варианты `full` / `action_attention` без и с флагом `--quantiles` на неизменных данных.


Статус: будущий этап, код есть, обучение и калибровка не проверены на реальных играх. После V2: `python train.py --variant action_attention --quantiles --data data/bots.jsonl --out artifacts/v3 --split-seed 42 --validation-only`.

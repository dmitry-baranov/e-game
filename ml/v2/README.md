# V2 — Market Attention

```mermaid
flowchart TD
    A[Предприятие и рынок] --> S[State Encoder]
    B[Конкуренты] --> T[Set Attention]
    T --> S
    S --> D[Decoder MLP]
    C[План] --> D
    D --> O[Четыре точечных прогноза]
```

Добавляем открытые признаки конкурентов: цена, качество, ассортимент, реклама, число участников. Переменное множество до 49 конкурентов, padding mask, self-attention без позиционных embeddings. История продаж ещё не используется. Обучение, цели и Java API как в V1. Конфигурация `no_history` уже существует. Сравнить V1 vs V2 на одном split; увеличение точности и качества рекомендаций — проверяемая гипотеза.


Статус: следующий этап; код варианта существует, реальные эксперименты не запускались. После завершения V1 обучить из ml: `python train.py --variant no_history --data data/bots.jsonl --out artifacts/v2 --split-seed 42 --validation-only`.

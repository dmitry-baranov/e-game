# EconoFormer V4 — прямой IQL actor + Quantile Regression

![Архитектура](diagrams/architecture.svg)

Вход — состояние предприятия, рынок, множество видимых конкурентов (Set Transformer), история продаж 7 дней (Temporal Transformer). Actor выдаёт параметры производства без действий на входе. Cross-attention действия и конкурентов применяется в Q и отдельном forecast, не в actor. Все слои V4 находятся в V4.

![Обучение](diagrams/training.svg)

На исторических переходах (s,a,r,s',elapsed,terminal) reward — фактическое изменение чистого капитала за переход минус штраф за событие cash_zero_risk. Q и V учитывают долгосрочные последствия; actor обучается имитировать более выгодные действия. Горизонт не является независимым действием.

![IQL](diagrams/iql.svg)

- Q target: r / reward_scale + gamma^elapsed * (1-terminal) * V(s').
- V: expectile regression на min(Q_target(s,a)), expectile 0.7.
- Actor: weighted Gaussian negative log-likelihood исторических действий, weight = exp(beta*(min Q_target - V)), ограничен сверху 100.
- Q_target: EMA online Q. При inference используется только среднее actor; Q/V не ранжируют кандидатные планы.
- Forecast: независимая supervised сеть, обучается на факт. Точечные продажи, изменение капитала и склад, cashRisk, P10/P50/P90 через pinball loss. При превышении допустимого риска отклоняет единственный предложенный план; не ищет альтернативу.

API POST /recommend и схема полей — [ARCHITECTURE.md](../ARCHITECTURE.md). Протокол обучения и метрики — [TRAINING.md](../TRAINING.md).

```bash
econo-train --version v4 --data data/bots.jsonl --out artifacts/v4 --device auto --validation-only
econo-serve --checkpoint artifacts/v4/model.pt
```

Требуются полные переходы из актуального экспорта; реальные результаты и преимущество перед V1 ещё не установлены.

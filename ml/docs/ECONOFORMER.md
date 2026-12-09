# EconoFormer — архитектура, обучение и API

Версия: гибридный эксперимент IQL + Quantile Regression. Это исследовательская архитектура, не утверждение превосходства над baseline. Opponent Modeling не реализуется; конкуренты используются только как наблюдаемые входные признаки.

## 1. Назначение и границы

EconoFormer — советник человека. Для каждого допустимого производственного плана оценивает ближайший цикл, его неопределённость и долгосрочную ценность. Java сохраняет игровые правила, кредитные/производственные ограничения и выбор из кандидатов; Python не изменяет состояние игры. Игрок подтверждает действие.

![Архитектура](diagrams/architecture.svg)

Части **не** обучаются одной общей функцией потерь: forecasting и IQL используют одинаковую схему признаков и независимые веса, чтобы RL не разрушал прогнозную модель и можно было сравнивать варианты. У IQL V и actor кодируют только состояние; Q дополнительно получает действие. При `action_attention` запрос — embedding действия, ключи/значения — проекции открытых предложений конкурентов с CLS и padding mask. Это не прогноз их будущих действий.

## 2. Входные данные

DTO: [StrategySnapshot.java](../../backend/src/main/java/ru/itis/diploma/game/dto/StrategySnapshot.java), кодирование: [data.py](../src/econoformer/data.py).

| Блок | Исходные поля | Tensor на один объект |
|---|---|---|
| Предприятие | day, balance, stock, capacity, productCount, assortment, quality, price, advertisingIntensity, cycleDays, investmentDebt, businessDebt, remainingInvestmentMonths; сумма и количество платежей на следующие 30 дней | own [30] |
| Рынок | baseCost, baseAdvertising, powerCost, taxRate, investmentRate, businessRate, investmentTerm, число конкурентов | market [16] |
| Конкуренты | price, quality, assortment, advertisingIntensity каждого | comp [49,8], cmask [49] |
| История | лаг дня, sold, produced, stock | hist [7,8], hmask [7] |
| План | productCount, price, quality, assortment, advertisingIntensity, advertisingDays, businessCreditAmount, horizonDays, capacity | action [18] |

Числа преобразуются signed log1p; отдельно добавлена маска пропусков. ID, seed, политика бота и скрытые параметры спроса не являются признаками. opened служит проверкой стадии и определяется доступными параметрами прошлого производства. Максимум 49 конкурентов (50 участников вместе с игроком), история 7 дней. Состояние частично наблюдаемое, длительность оставшейся игры явно не закодирована: это ограничение долгосрочной оценки.

## 3. Сеть предсказания

[model.py](../src/econoformer/model.py): ширина по умолчанию 64, 4 attention heads, MLP для предприятия/рынка/действия, один self-attention слой для конкурентов без позиционных embeddings, два слоя истории с позиционными embeddings. Fusion MLP объединяет четыре вектора. Decoder соединяет состояние, действие и (в варианте action_attention) контекст конкурентов.

| Выход | Что означает |
|---|---|
| sales | Точечный прогноз фактических продаж за цикл, не латентного спроса |
| capitalChange | Изменение чистого капитала: баланс минус инвестиционный и оборотный долг |
| stock | Остаток на конец цикла |
| cashRisk | Сигмоидная вероятность хотя бы одного дневного баланса ≤0 за цикл, не вероятность банкротства |
| salesQuantiles, capitalQuantiles, stockQuantiles | P10, P50, P90 каждой непрерывной цели |

Первые три головы обучаются Smooth L1 на нормализованных целях, риск — BCE. При `--quantiles` добавляются 9 выходов и Pinball loss:
`max(tau*(y-q), (tau-1)*(y-q))`, tau ∈ {0.1,0.5,0.9}. Медиана и два положительных softplus-смещения гарантируют P10 ≤ P50 ≤ P90. Для продаж и запасов нижняя граница — 0. P50 — медиана, не среднее. Интервал P10–P90 номинально покрывает 80% исходов при хорошей калибровке; фактическое покрытие нужно измерить. Он не является доверительным интервалом параметра модели. Точечная регрессия сохранена для совместимости и сравнения.

## 4. IQL — обучение долгосрочной стратегии

![Обучение](diagrams/training.svg)

Экспорт [export.py](../src/econoformer/export.py) читает только завершённые COLLECT-игры с economy-v2; прежние метки цикла сохранены. Для IQL добавлены:
- transition_version=1;
- next_snapshot — снимок перед следующим **принятым** решением того же производителя в том же run, либо null при отсутствии последующего принятого решения;
- next_day — день следующего принятого решения или фактический последний день завершённой игры;
- terminal — true только в последнем переходе до конца игры;
- reward — изменение чистого капитала от текущего до next_day по дневной статистике (включая ожидание), не просто target[1].

Длительность перехода Δt = next_day − decision_day. Reward рассматривается как агрегированное вознаграждение макродействия; дисконт применяется к продолжению траектории (не к каждому дневному изменению капитала внутри макродействия). Это SMDP-приближение: ожидание между принятыми планами входит в макродействие, самостоятельное действие WAIT пока отсутствует. Неполные циклы не экспортируются; отсутствующий reward или несовместимый следующий снимок исключаются из IQL, не превращаются в ложные terminal. Следующий снимок используется только для V, поэтому не требуется, чтобы следующий цикл прошёл фильтр supervised-экспорта. Требуется повторный экспорт старых игр; БД и её миграции не меняются.

![IQL](diagrams/iql.svg)

[iql.py](../src/econoformer/iql.py) реализует IQL с двумя Q-головами общего action-conditioned encoder, их EMA target network, отдельными V и Gaussian actor (фиксированная дисперсия, signed-log координаты действий). Параметры по умолчанию:
- gamma=0.99 на игровой день, expectile=0.7, beta=3, EMA tau=0.005, actor_std=0.5.
- масштаб reward — средний абсолютный reward train, минимум 1; долгосрочный прогноз возвращается в игровых денежных единицах.
- V-loss: expectile от min(target Q1,Q2)−V(s).
- Q-loss: MSE к r/scale + gamma^Δt × (1−done) × V(s').
- Actor-loss: NLL фактически принятого действия, взвешенная exp(beta × advantage), вес ограничен 100.

Actor не генерирует произвольный производственный план. Java поставляет допустимые кандидаты; actor сравнивает их по log-score (отрицательное квадратичное расстояние в преобразованном пространстве до μ(s)). Q возвращает strategicValue — оценку дисконтированного накопленного изменения капитала. Максимизация Q по произвольным действиям могла бы привести к ошибкам вне распределения обучения; поэтому основной ранг — policyScore. Это приближение стандартной IQL-политики ограниченным набором кандидатов, а не гарантия поддержки всех кандидатов. При очень плохом покрытии данных нужны новые разнообразные игры и проверка политики. Подробнее: [IQL, ICLR 2022](https://arxiv.org/abs/2110.06169).

## 5. API (HTTP/JSON)

Сервис: [serve.py](../src/econoformer/serve.py); Java клиент: [EconoFormerClient](../../backend/src/main/java/ru/itis/diploma/game/service/EconoFormerClient.java). Внутренний HTTP, POST /forecast на порту 8090, Content-Type application/json. До 32 кандидатов, максимум 131072 байта; планы одного horizonDays. Поля снимка соответствуют Java DTO; необязательные наблюдения могут быть null. На вход нельзя передавать реальные будущие значения.

Пример запроса:

```json
{
  "snapshot": {
    "gameId": 42, "day": 20, "opened": true,
    "balance": 10000, "stock": 150, "capacity": 100,
    "productCount": 500, "assortment": 3, "quality": 0.7,
    "price": 12, "advertisingIntensity": 1, "cycleDays": 5,
    "investmentDebt": 2500, "businessDebt": 0, "remainingInvestmentMonths": 6,
    "baseCost": 8, "baseAdvertising": 20, "powerCost": 100,
    "taxRate": 10, "investmentRate": 12, "businessRate": 15, "investmentTerm": 12,
    "sales": [{"day": 19, "sold": 80, "produced": 100, "stock": 150}],
    "competitors": [{"price": 11, "quality": 0.6, "assortment": 2, "advertisingIntensity": 1}],
    "payments": [{"day": 30, "amount": 500, "label": "Кредит"}]
  },
  "actions": [
    {"productCount": 500, "price": 12, "quality": 0.7, "assortment": 3,
     "advertisingIntensity": 1, "advertisingDays": 3, "businessCreditAmount": 0,
     "horizonDays": 5, "capacity": 100},
    {"productCount": 500, "price": 13, "quality": 0.7, "assortment": 3,
     "advertisingIntensity": 1, "advertisingDays": 3, "businessCreditAmount": 0,
     "horizonDays": 5, "capacity": 100}
  ]
}
```

Пример ответа (иллюстрация формата, не результат обучения):

```json
[
  {"sales": 450, "capitalChange": 1200, "stock": 200, "cashRisk": 0.08,
   "salesQuantiles": {"p10": 300, "p50": 450, "p90": 550},
   "capitalQuantiles": {"p10": -200, "p50": 1200, "p90": 2200},
   "stockQuantiles": {"p10": 100, "p50": 200, "p90": 350},
   "strategicValue": 9000, "policyScore": -0.9},
  {"sales": 400, "capitalChange": 1400, "stock": 250, "cashRisk": 0.12,
   "salesQuantiles": {"p10": 250, "p50": 400, "p90": 500},
   "capitalQuantiles": {"p10": -400, "p50": 1400, "p90": 2600},
   "stockQuantiles": {"p10": 150, "p50": 250, "p90": 400},
   "strategicValue": 7000, "policyScore": -2.1}
]
```

Ответ сохраняет порядок actions. policyScore — относительный log-score, не вероятность и не деньги. strategicValue — денежная оценка будущего с дисконтом. Старый checkpoint отдаёт только первые четыре поля; при обучении только квантилей нет IQL полей. IQL выводится только для стадии, представленной в его train split. HTTP 422 — некорректный запрос или неподдерживаемая стадия, 413 — размер, 404 — путь. Вызов из CLI: `python score.py --checkpoint artifacts/hybrid/model.pt --input request.json` (CLI возвращает snake_case forecast и вложенный quantiles).

## 6. Использование в Java

```mermaid
sequenceDiagram
    participant P as Игрок
    participant J as Java
    participant M as Python
    P->>J: Получить рекомендацию
    J->>J: Снимок + допустимые планы
    J->>M: POST /forecast
    M-->>J: Точечные прогнозы, квантили, IQL
    J->>J: Фильтр cashRisk и ранжирование
    J-->>P: План и объясняющие прогнозы
    P->>J: Редактирование и подтверждение
```

[StrategyCoordinator.choose](../../backend/src/main/java/ru/itis/diploma/game/service/StrategyCoordinator.java): допустимые планы одной длительности, cashRisk ≤ EGAME_MAX_CASH_RISK (0.2 по умолчанию), затем максимальный policyScore (при равенстве strategicValue и capitalChange). Без IQL — прежний выбор по capitalChange. Если все планы выше порога, минимальный риск с пояснением. При сбое сервиса — совет по правилам. Квантили используются для информирования игрока (интервал капитала в интерфейсе; все три цели в API); отдельный критерий P10/CVaR в оптимизатор не добавлен, чтобы не менять целевую функцию эксперимента без проверки калибровки.

## 7. Как обучать и сравнивать

```bash
cd ml
# Новая выгрузка из экспериментальной БД (EGAME_DSN задан)
python export.py --output data/bots.jsonl
# A: прежний EconoFormer
python train.py --data data/bots.jsonl --out artifacts/base --variant action_attention
# B: вероятностный прогноз без RL
python train.py --data data/bots.jsonl --out artifacts/quantiles --variant action_attention --quantiles
# C: IQL + обычный прогноз
python train.py --data data/bots.jsonl --out artifacts/iql --variant action_attention --iql
# D: гибрид
python train.py --data data/bots.jsonl --out artifacts/hybrid --variant action_attention --quantiles --iql --device cuda
```

Для CPU smoke: `--device cpu --width 16 --batch-size 4 --epochs 2`. Для IQL используется FP32; AMP опционален только для forecasting. Все варианты используют одинаковый split по seed. best forecast checkpoint выбирается по validation forecast loss; IQL checkpoint отдельно по validation Q+V loss, только диагностический proxy. Test losses не подтверждают улучшение экономической стратегии. Сравнивать политику на независимых играх с одинаковыми сценариями и реальной Java экономикой; primary metric — итоговый чистый капитал, дополнительно дефицит денег, regret (если доступны альтернативные симуляции), доля побед; для прогнозов MAE/RMSE, Brier, Pinball и эмпирическое покрытие интервала.

Запуск из корня:
```bash
EGAME_MODEL_CHECKPOINT=./ml/artifacts/hybrid/model.pt docker compose -f compose.yml -f compose.ml.yml up -d --build
```

Перед использованием на реальных игроках: проверить выгрузку на реальной БД, размеры и покрытие переходов (отдельно opening/operating), соответствие reward данным статистики и качеству стратегий ботов, затем провести независимые игровые прогоны. Не смешивать economy-v1 и economy-v2. Старая модель и старый forecast JSONL работают без флага --iql.

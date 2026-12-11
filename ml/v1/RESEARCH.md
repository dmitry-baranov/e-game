# EconoFormer V1 — воспроизводимый ML-эксперимент

Цель: сравнить **прямую политику** V1 с обычными ботами и обычным Behavior Cloning.
Архитектура MLP не меняется; V2–V4 не нужны для этого этапа.

## 0. Подготовка

Из корня репозитория. Работайте только с экспериментальной БД, не удаляйте volumes.
Существующий обученный checkpoint можно использовать: нужны `model.pt`, `report.json` и тот же исходный JSONL.
Если test уже использовали при подборе, зарезервируйте новый независимый test; старый результат нельзя считать слепым.

```bash
cd ml
python -m pip install -e '.[dev]'
python -m pytest -q
mkdir -p artifacts/v1-research
```

Для краткого знакомства — [Quickstart](notebooks/00_Quickstart.ipynb). Четыре исследовательских ноутбука: [EDA](notebooks/01_EDA.ipynb), [Baseline](notebooks/02_Training.ipynb),
[Tuning](notebooks/03_Hyperparameter_Tuning.ipynb), [Evaluation](notebooks/04_Evaluation.ipynb).
Команды ниже эквивалентны ноутбукам и доступны без Jupyter.

## 1. Сбор данных

В экспериментальном приложении `/admin/bot-experiments` создайте отдельную серию обычных ботов
(COLLECT, без ML_V1). Для smoke test: 8 игр, 4–6 ботов, 30–40 дней.
Для исследования: 100–200 дней, несколько рынков, разные политики и десятки независимых seed в каждом split.
Перед большими сериями оцените покрытие и ресурсы.

```bash
# EGAME_DSN — read-only DSN экспериментальной PostgreSQL; передайте в окружении.
econo-export --series 1 2 --output data/bots.jsonl
```

Подставить реальные ID. Не перезаписывать JSONL ранее обученной модели.
Серии с ML_V1 целиком исключаются из обучающего экспорта.

## 2. EDA

```bash
econo-research audit --data data/bots.jsonl --out artifacts/v1-research/audit.json
python -m econoformer_v1.visualize --study v1 --audit artifacts/v1-research/audit.json --plots artifacts/v1-research/eda-plots
```

Отчёт: SHA-256, размер split по seed, рынки, политики, opening/operating, пропуски,
квантили, IQR-выбросы, гистограммы и Pearson correlation с чистым капиталом за день.
Test скрыт на этапе подбора, не меняйте split seed после просмотра результатов.
Учитывайте структурные пропуски при открытии (баланс/мощность/старые параметры).
Выбросы не удаляются автоматически: они могут описывать реальные кризисы.

## 3–4. Baseline и Model Evaluation

```bash
# Если модель уже обучена, пропустить первую команду; заменить путь на свой.
econo-train --version v1 --data data/bots.jsonl --out artifacts/v1 --validation-only
econo-research evaluate --data data/bots.jsonl --run artifacts/v1 --out artifacts/v1/evaluation.validation.json
```

Диагностика: train/validation weighted SmoothL1 по эпохам, best epoch, MAE/MSE/RMSE/R²
после декодирования в исходных единицах, отдельно opening и operating.
Мощность не оценивается у действующего предприятия, оборотный кредит — при открытии.
R² неопределён для константных целей. Сравниваем с медианным планом train по стадии;
метрика normalized log MAE использует одни и те же train-статистики для всех конфигураций.
Decode coverage — доля состояний, где получен декодированный план; это НЕ проверка достаточности бюджета Java.

## 5. Hyperparameter Tuning

```bash
# Быстрый технический прогон (отдельная папка, одна эпоха/seed).
econo-research tune --data data/bots.jsonl --out artifacts/v1-research/smoke-tuning --epochs 1 --seeds 42 --device cpu

# Основное исследование: 9 последовательных диагностических проб + 7 конфигураций x 3 seed.
econo-research tune --data data/bots.jsonl --out artifacts/v1-research/tuning --epochs 30 --seeds 42 43 44
```

По очереди: LR 1e-4/3e-4/1e-3; width 32/64/128; batch 32/64/128; weight decay 0/.0001/.01.
Выбор по coverage и общей normalized log MAE на validation. Затем сравниваются
tuned, обычный BC (`--uniform-weights`), risk penalty 0/1/4 (базовый 2),
temperature .5/2 (базовая 1). Инициализации 42/43/44, неизменный split seed 42.
Каждый trial сохраняет checkpoint, report, evaluation.validation.json и training.log.
Свойства в `trials.json`, shortlist в `shortlist.json`.
Тюнинг не открывает test; не сравниваем разные weighted loss как одинаковую метрику.

## 6–7. Validation и Gameplay Evaluation

ML_V1 — опциональная политика в существующем экспериментальном движке, по умолчанию не включена.
Она отправляет снимок состояния в /recommend, использует **точно** предложенный план
(включая начальную мощность и оборотный кредит) без генерации кандидатов / автоподбора кредита.
Штатные проверки эксперимента и кредитный лимит остаются: если кредит не покрывает расходы
или превышает предел, ход отклоняется, журналируется CREDIT_SKIP; при невалидном ответе
или недоступности сервиса игра завершается технической ошибкой после штатных retries.
Без подмены Java-ботом. Отказ старта не скрывается: такая серия не пригодна для сравнения.
ML_V1 использует обычную экономику, не новый симулятор.

Запуск сервиса для экспериментального приложения (из корня, имя compose-проекта сохранить):

```bash
export EGAME_MODEL_CHECKPOINT="$PWD/ml/artifacts/v1/model.pt" # выбранный trial, не менять файл
shasum -a 256 "$EGAME_MODEL_CHECKPOINT" # Linux: sha256sum
docker compose -p e-game-lab -f compose.experiment.yml -f compose.experiment.ml.yml up -d --build
```

Администратор: на `/admin/bot-experiments` введите политики
`ML_V1,CAUTIOUS,PRICE,STOCK,QUALITY,ADVERTISING,ASSORTMENT,MARGIN,EXPLORER`,
SHA-256 модели, фиксированные 9 ботов и 150 дней, одинаковые рынки/seed
и число игр для каждого checkpoint. Для smoke test: 2 игры, 30 дней, parallel=1.
При исследовании — десятки и больше независимых игр. Не используйте обучающие seed.
Для каждого checkpoint отдельная серия; завершите её до переключения контейнера.
Проверяются заголовки сервиса X-EconoFormer-Checkpoint-SHA256 и X-EconoFormer-Version=v1.
Серия хранит ожидаемый hash, при смене весов не продолжайте старый эксперимент.
Сохраняйте ID, source commit, версии генератора и политик, параметры серии.
Ротация политик между играми уменьшает влияние порядка участников.
Режим БД COLLECT сохранён ради совместимости; наличие ML_V1 отмечает оценочную серию.

```bash
cd ml
# Вставить реальные ID и соответствующие run folder; EGAME_DSN read-only.
python -m econoformer_v1.gameplay --data data/bots.jsonl --run artifacts/v1 --series 101 --split validation --output artifacts/v1-research/validation-101.json
```

Экспортирует фактические результаты из PostgreSQL, а не предсказания. Отчёт: статусы всех игр,
технические retries, отсутствие статистики, изменение чистого капитала (баланс минус долги),
медиана, P10, 95%-й bootstrap CI по seed, положительные исходы, доля дней с балансом <=0,
доля участников, столкнувшихся с этим, отказы, остаток, долги.
Финансовый риск здесь наблюдаемое событие, не вероятность банкротства.
Встроенное сравнение ML_V1 vs CAUTIOUS внутри одной игры — сравнение соперников, **не контрфактический replay**.
Сравнения разных checkpoint используют одинаковые seed/горизонт/состав рынков/ботов.
Неполные и ошибочные серии не участвуют в выборе, но остаются видимыми; если модель регулярно
невалидна, это исследовательский результат, а не повод скрыть неудачи.
Для оценки чувствительности также сравните с обычным BC, взяв его checkpoint из tuning.

## 8. Research Results и финальный test

До просмотра validation игр зафиксируйте критерий и предельную долю cash-risk дней (пример 0.20).
После сравнения всех кандидатов — выбрать максимальный средний капитал среди прошедших порог.

```bash
python -m econoformer_v1.results select --paths artifacts/v1-research/validation-*.json --max-risk 0.20 --output artifacts/v1-research/selection.json
```

Выбор заморожен в selection.json, включая SHA-256, validation seeds и игровой протокол.
На выбранной модели провести **новую** test серию с другими seed и теми же остальными настройками.
Не переобучать и не менять гиперпараметры после выбора.

```bash
# Пример: заменить путь и ID на выбранный checkpoint и реальный test.
python -m econoformer_v1.gameplay --data data/bots.jsonl --run artifacts/v1 --series 201 --split test --output artifacts/v1-research/gameplay-test.json
python -m econoformer_v1.results final --selection artifacts/v1-research/selection.json --report artifacts/v1-research/gameplay-test.json --output artifacts/v1-research/final-results.json
econo-research final --data data/bots.jsonl --run artifacts/v1 --out artifacts/v1/evaluation.test.json --selection artifacts/v1-research/selection.json
```

Final gameplay проверяет совпадение checkpoint и протокола, пересечение seed и пригодность test.
Offline test оценивает тот же checkpoint, без повторного обучения. Открывается однократно
после фиксации модели; existing output не перезаписывается. Итоговые JSON и Markdown пригодны
для отчёта. Доверительные интервалы отражают неопределённость по сценариям, не по строкам журнала.

## Grafana и графики

Отдельный compose-проект, отдельная PostgreSQL исследовательских метрик,
Grafana читает только таблицу research_points через read-only роль. Не подключать Grafana к production.
Задайте три отдельных пароля в окружении или локальном .env (не коммитить):

```bash
# Из корня. EGAME_RESEARCH_PASSWORD, EGAME_GRAFANA_DB_PASSWORD, EGAME_GRAFANA_ADMIN_PASSWORD
docker compose -p e-game-research -f compose.research.yml up -d
```

Grafana: http://127.0.0.1:3000, логин admin, пароль из EGAME_GRAFANA_ADMIN_PASSWORD.
Dashboard **Research / EconoFormer V1 — Research** автоматически provisioned.
Порт БД research: 127.0.0.1:5438. Для новых volumes Postgres 19; имя проекта не менять.
При повторном запуске использовать исходные пароли, не удалять volumes.

```bash
cd ml
# EGAME_RESEARCH_DSN=postgresql://research:<password>@127.0.0.1:5438/research
python -m econoformer_v1.visualize --study v1 \
  --audit artifacts/v1-research/audit.json \
  --runs artifacts/v1 artifacts/v1-research/tuning/*__*/ \
  --gameplay artifacts/v1-research/validation-*.json artifacts/v1-research/gameplay-test.json \
  --plots artifacts/v1-research/plots --publish
```

Указывайте только реально существующие файлы/каталоги (сначала можно только --audit и --runs).
Без --publish строятся PNG, без --plots можно только публиковать метрики.
Повторная публикация атомарно заменяет только указанный study. Передаётся полный набор
его отчётов; для независимого исследования используйте другое study.
Dashboard содержит 13 панелей: выбор study/run/feature/group, train/validation loss, распределение,
пропуски, выбросы, корреляция, покрытие политик, гиперпараметры и сравнение trial, ошибки параметров, капитал,
финансовый риск и отказы, статусы игр и сравнение checkpoint.
Единицы риска — доли (Grafana отображает проценты). Эпохи — категории, не календарное время.
PNG и notebooks для диплома, Grafana для обзора экспериментов; это не потоковая телеметрия,
данные обновляются командой публикации.

## Локальные проверки

1. `cd ml && python -m pytest -q` (включая тесты research).
2. `cd backend && ./mvnw -Dtest=MlEvaluationPolicyTest,StrategyCoordinatorTest test` (JDK 25).
3. `docker compose -f compose.research.yml config --quiet` с заданными паролями.
4. Запустить smoke-series с ML_V1, проверить принятые планы, SHA, SQL-экспорт, защиту от попадания в обучающий JSONL.
5. Проверить, что Grafana datasource работает, панели читают реальные данные; если ML-сервис недоступен, не должно быть fallback.
6. После smoke-test — основной эксперимент, анализ и научные выводы.

Границы: Java/SQL/Compose интеграция подлежит локальному прогону с настоящей БД;
не считать синтетические проверки полученным научным результатом.

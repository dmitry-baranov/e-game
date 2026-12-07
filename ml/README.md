# EconoFormer v1 — обучение на играх ботов

Исследовательский прототип для e-game. Собственные веса PyTorch с нуля, без готовых foundation-моделей. Цель — оценивать последствия конкретного допустимого производственного плана, затем ранжировать планы. Это не RL и пока не foundation model.

## Что реализовано

- export.py: read-only экспорт из экспериментальной PostgreSQL в JSONL.
- econoformer/data.py: признаки, маски, датасет и разбиение по seed.
- econoformer/model.py: MLP финансов и рынка, set self-attention конкурентов, temporal Transformer истории, action-conditioned decoder, 4 головы.
- train.py: AdamW, Huber + BCE, train-only нормализация целей, early stopping по validation, test-отчёт, сохранение весов.
- score.py: офлайн-оценка переданных кандидатов; не генерирует и не валидирует план.
- notebooks/EconoFormer.ipynb: пояснения, EDA, демонстрация forward/backward, запуск обучения и анализ отчёта.
- ARCHITECTURE.md: альтернативы, источники, гипотезы и план сравнения.
- tests/: проверки масок, перестановок конкурентов, backward и split.

ML-модуль не требует миграции БД. В этой ветке отдельно обновлены политики и генератор рынков, см. документацию ботов. Пока это автономный исследовательский контур: нет HTTP API, автоматического применения ходов, ветвления симулятора или встроенного советника. Main не затронут.

## 1. Установка на сервере RTX 5060 8 GB

Из корня репозитория:

```bash
git fetch origin
git switch develop
cd ml
python3.15 -m venv .venv
source .venv/bin/activate
python -m pip install --upgrade pip
nvidia-smi
```

Целевое окружение на 2026-12-07: CPython 3.15.2 (обычная GIL-сборка), PyTorch 2.15.0, CUDA 13.2. PyTorch 2.15 поддерживает Python 3.11–3.15, но NumPy 2.5.5 требует Python >=3.12. При проблемах с зависимостями Python 3.15 использовать Python 3.14.10. Для RTX 5060 нужен sm_120 и совместимый драйвер NVIDIA (CUDA 13 требует ветку 580 или новее; предпочтительно актуальный драйвер с поддержкой CUDA 13.2). Проверить https://pytorch.org/blog/pytorch-2-15-release-blog/ и https://pytorch.org/get-started/locally/ . На Linux x86_64 PyPI wheel 2.15.0 использует CUDA 13.2 по умолчанию:

```bash
python -m pip install torch==2.15.0
python -m pip install -r requirements.txt
python -m pip check
python -c "import torch; print(torch.__version__, torch.version.cuda, torch.cuda.is_available()); assert torch.cuda.is_available(); print(torch.cuda.get_device_name(0),torch.cuda.get_arch_list()); assert 'sm_120' in torch.cuda.get_arch_list() or 'compute_120' in torch.cuda.get_arch_list(); print(torch.ones(4,device='cuda')+1)"
python -m pytest -q
pip freeze > artifacts-environment.txt
```

Не устанавливать произвольный системный CUDA toolkit до проверки совместимости. Если torch CUDA недоступен, сначала устранить проблему драйвера/колеса. Для CPU smoke test на Linux без драйвера создать отдельный venv, установить `python -m pip install torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu`, затем `python -m pip install -r requirements.txt`. Все прямые зависимости зафиксированы в pyproject.toml; pip freeze фиксирует транзитивные версии конкретного прогона. Новые версии ещё не проверены запуском на сервере. Не публиковать окружение с секретами.

## 2. Сбор игр

Запустить экспериментальный контур из корня репозитория, используя существующее имя compose-проекта (иначе будет новый volume):

```bash
docker compose -p e-game-lab -f compose.experiment.yml up -d --build
```

В /admin/bot-experiments (порт 8081) запустить COLLECT, варьировать рынки, число ботов, seed и политики. Начать с десятков завершённых игр для диагностики, затем сотни/тысячи при достаточном покрытии. Не удалять volume. Новые серии: 4–50 ботов, 100–200 дней, восемь политик CAUTIOUS/PRICE/STOCK/QUALITY/ADVERTISING/ASSORTMENT/MARGIN/EXPLORER. EXPLORER варьирует действия, но это не контрфактические эксперименты. Доля каждой политики и покрытие пространства действий всё равно требуют проверки. Начать с 1–2 параллельных игр. Для устойчивого сравнения желательно несколько десятков независимых seed в каждом split. Нужны новые независимые сценарии, а не многократные копии одной игры.

Из ml, на хосте сервера (порт БД по compose 127.0.0.1:5437):

```bash
# Для локальной стандартной конфигурации. В реальной среде использовать отдельную read-only роль.
export EGAME_DSN='postgresql://postgres:<URL-encoded-password>@127.0.0.1:5437/experiments'
python export.py --output data/bots.jsonl
# Необязательно: --series 10 11
```

DSN не записывать в notebook, git или отчёты. Экспорт не изменяет базу; транзакция repeatable read/read only. Если сервер удалён — выполнять экспорт на самом сервере или использовать SSH tunnel, не открывать PostgreSQL наружу.

### Контракт данных

Источник: bot_decision_log.snapshot_json, accepted_cycle_id → production_parameters → cycle_observation, experiment_run, experiment_series, statistics_info. SQL использует миграции V1–V5 текущей ветки (старый strategy_training_episode удалён).

Фильтры: COLLECT, COMPLETED, ACCEPTED, полный цикл, все дневные балансы, корректные даты и значения. В v1 намеренно исключено открытие предприятия (нет надёжного исходного дневного финансового среза и отличается пространство действий). Незавершённые циклы и отклонённые планы не становятся отрицательными примерами.

Одна строка — один принятый цикл. Вход snapshot до решения, action — фактически применённые параметры плана (не прогнозируемый результат). horizonDays — длительность цикла, вычисляемая игровыми правилами до запуска. Credit/реклама должны быть заранее вычислены Java при inference. Идентификаторы, seed, тип рынка, политика и версии генератора остаются metadata, не признаки. Скрытые параметры покупателя и будущие действия конкурентов не передаются модели.

Цели:
1. sales: products_sold за дни (start, end].
2. net_capital_change: (баланс - инвестиционный долг - оборотный долг) на end минус аналогичный показатель до решения; NULL долг предполагается равным нулю (проверить на сервере).
3. ending_stock: остаток на конец цикла.
4. cash_zero_risk: хотя бы один дневной баланс <=0 в цикле; прокси финансового риска, НЕ вероятность банкротства/отказа по кредиту.

Наблюдаемые продажи могут ограничиваться запасами и не равны латентному спросу. Цели относятся к циклам разной длины, поэтому сравнение прироста капитала без учёта horizonDays может предпочитать длинные планы. Для рабочего советника ввести фиксированный горизонт либо сравнивать планы одинаковой длительности; позднее оценивать итоговый капитал на общем горизонте. Уточнить смысл NULL долгов и совпадение статистики дня решения со snapshot.balance при проверке данных.

## 3. Обучение

```bash
# Быстрый прогон (CPU, минимум 3 seed; не научный результат):
python train.py --data data/bots.jsonl --out artifacts/smoke --device cpu --width 32 --epochs 1
# Основной прогон:
python train.py --data data/bots.jsonl --out artifacts/full --device cuda --amp --width 64 --batch-size 64 --epochs 30 --seed 42
# Если OOM: batch 32 или 16; при успехе можно сравнить width 128.
# Контрольные архитектуры на том же split:
python train.py --out artifacts/pooled --device cuda --amp --variant pooled --seed 42
python train.py --out artifacts/no_history --device cuda --amp --variant no_history --seed 42
python train.py --out artifacts/no_competitors --device cuda --amp --variant no_competitors --seed 42
```

По умолчанию JSONL загружается в RAM. Для очень крупных наборов перейти на Parquet/shards и streaming dataset; сначала измерить RAM и I/O. Данные не загружаются целиком в GPU. FP32 используется при отсутствии BF16. Записывается пиковая allocated CUDA память (не полная VRAM процесса). Ориентир ширины 64/128 — стартовая гипотеза, не измеренная производительность.

Выход: artifacts/full/model.pt (лучший validation checkpoint), report.json (SHA256 датасета, seed, split, параметры, эпохи, MAE/RMSE, Brier, prevalence, peak memory). Использовать уникальную папку для каждого запуска. Воспроизводимость split обеспечена, CUDA результаты не обещают побитовое совпадение.

Validation используется для выбора модели и гиперпараметров, test только для финального сравнения заранее определённых вариантов. Не подбирать параметры после просмотра test; для новых экспериментов собрать отдельные holdout seed. Проверять также результаты по рынкам, политикам и новым распределениям действий. Если prevalence около 0 или 1, не выдавать риск пользователю как надёжную вероятность. Нужны калибровка и доверительные интервалы по играм.

## 4. Notebook

```bash
jupyter lab --no-browser --ip=127.0.0.1
```

С локального ПК можно сделать SSH tunnel: ssh -L 8888:127.0.0.1:8888 user@server. Не отключать токен Jupyter. Открыть notebooks/EconoFormer.ipynb из ml. Notebook импортирует настоящий код, не содержит второй несовместимой реализации модели.

## 5. Офлайн inference

Создать JSON с snapshot в формате StrategySnapshot и actions (productCount, price, quality, assortment, advertisingIntensity, advertisingDays, businessCreditAmount, horizonDays). Для первой проверки можно взять строку экспортированного датасета:

```bash
python -c "import json; r=json.loads(open('data/bots.jsonl').readline()); json.dump({'snapshot':r['snapshot'],'actions':[r['action']]},open('artifacts/example.json','w'))"
python score.py --checkpoint artifacts/full/model.pt --input artifacts/example.json
```

Это sanity check формата, а не оценка на независимых данных. score.py отдаёт прогнозы в денежных/товарных единицах. Не интерпретировать оценки как гарантированные причинные эффекты.

## 6. Интеграция в игру (следующий этап)

1. Java формирует StrategySnapshot и список допустимых StrategyPlan, рассчитав кредит и duration теми же правилами, что и при исполнении.
2. Python API (будущий POST /api/v1/score) принимает snapshot + actions; модель кодирует состояние один раз, оценивает кандидатов.
3. Java ранжирует на едином горизонте, повторно валидирует действие в актуальном состоянии; если состояние изменилось, пересчитывает.
4. В /game/{id}/strategies показать план, прогнозы, границы применимости, версию модели. При недостатке данных вернуть существующие правила.
5. Игрок подтверждает действие сам; модели нельзя менять игру напрямую. Разделить экспериментальные данные и production; выкладывать проверенный checkpoint вручную.

## 7. Передача локальному агенту

- [ ] Проверить ветку, GPU, зависимости, запустить pytest.
- [ ] Проверить действующую схему PostgreSQL, наличие COLLECT/COMPLETED, сопоставить 10 экспортированных строк с журналом и дневными срезами; проверить debt NULL, snapshot.balance, даты и параметры рекламы.
- [ ] Провести 20–50 пилотных игр, экспортировать, исследовать покрытие действий, пропуски и дисбаланс риска. Увеличивать сбор только после этого.
- [ ] Запустить CPU smoke и CUDA обучение; зафиксировать версии, память и время, сохранить отчёты.
- [ ] Сравнить full, pooled, no_history, no_competitors; затем добавить baseline CatBoost/TabM/TabICL на тех же seed и сопоставимых признаках (см. ARCHITECTURE.md).
- [ ] Не выдавать рекомендации реальным игрокам до проверок качества решений на новых играх. Проверить симуляцию под альтернативными действиями и общий горизонт.
- [ ] Не менять правила игры, схему БД и main без отдельной задачи. Не коммитить датасеты, веса и секреты.

Статус: код и notebook подготовлены по исходникам, реальные игры и обучение на сервере автором этого коммита не запускались. Проверки должны быть выполнены локальным агентом.

## Структура и версия

Реализация Python находится в `src/econoformer/`; корневые CLI — совместимые обёртки. Установка `pip install -e .` обязательна. Данные и веса схемы 1 несовместимы со схемой 2. Экспорт принимает только economy-v2. Добавлены три признака задолженности, score.py отклоняет сравнение планов разной длительности. Фиксированные горизонты и WAIT-траектории пока не реализованы; см. [backlog](../docs/TECHNICAL_BACKLOG.md). Перед сбором массового датасета обязательно проверить экономику и SQL на отдельной БД.

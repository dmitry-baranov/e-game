# EconoFormer — прямой рекомендательный агент

Активный этап: V1 MLP. Модель получает состояние и самостоятельно формирует параметры производственного плана. Java не создаёт ML-кандидатов, только проверяет и отображает план. Игрок подтверждает действие сам.

[Архитура и API](ARCHITECTURE.md) · [V1–V4](STAGES.md) · [Эксперименты](TRAINING.md) · [Notebook V1](v1/notebooks/00_Quickstart.ipynb)

Историческая архитектура, в которой Java генерировала варианты, а модель их оценивала: [архив Action Evaluator](archive/action-evaluator/README.md). Не входит в действующую архитектуру.

[Исследовательский контур V1: notebooks, подбор, gameplay и Grafana](v1/RESEARCH.md).

После установки пакета используйте `econo-export`, `econo-train` и `econo-score`.
Для запуска через Python доступны те же точки входа: `python -m econoformer.export`,
`python -m econoformer.train` и `python -m econoformer.score`.
Корневые скрипты `python export.py`, `python train.py` и `python score.py` больше не поддерживаются.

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
python -m pip install -e ".[dev]"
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
econo-export --output data/bots.jsonl
# Необязательно: --series 10 11
```

DSN не записывать в notebook, git или отчёты. Экспорт не изменяет базу; транзакция repeatable read/read only. Если сервер удалён — выполнять экспорт на самом сервере или использовать SSH tunnel, не открывать PostgreSQL наружу.

### Контракт данных

Источник: bot_decision_log.snapshot_json, accepted_cycle_id → production_parameters → cycle_observation, experiment_run, experiment_series, statistics_info. SQL использует миграции V1–V5 текущей ветки (старый strategy_training_episode удалён).

Фильтры включают завершённые игры COLLECT и принятые планы с полным циклом и дневными балансами. Для первого хода на дне 0 используется баланс из снимка до открытия. При отсутствии баланса берётся ноль. Для последующих циклов нужен дневной финансовый срез в момент решения. Незавершённые циклы и отклонённые планы не попадают в датасет.

Одна строка — один принятый цикл. Вход snapshot до решения, action — фактически применённые параметры плана, включая мощность в `capacity`. horizonDays — длительность цикла, вычисляемая игровыми правилами до запуска. Кредит и рекламу предлагает политика, Java проверяет допустимость. Идентификаторы, seed, тип рынка, политика и версии генератора остаются metadata, не признаки. Скрытые параметры покупателя и будущие действия конкурентов не передаются модели.

Цели:
1. sales: products_sold за дни (start, end].
2. net_capital_change: (баланс - инвестиционный долг - оборотный долг) на end минус аналогичный показатель до решения; NULL долг предполагается равным нулю (проверить на сервере).
3. ending_stock: остаток на конец цикла.
4. cash_zero_risk: хотя бы один дневной баланс <=0 в цикле; прокси финансового риска, НЕ вероятность банкротства/отказа по кредиту.

Наблюдаемые продажи могут ограничиваться запасами и не равны латентному спросу. Цели относятся к циклам разной длины, поэтому сравнение прироста капитала без учёта horizonDays может предпочитать длинные планы. V1–V3 взвешивают фактический результат за день; итоговый капитал сравниваем на общем игровом горизонте. Уточнить смысл NULL долгов и совпадение статистики дня решения со snapshot.balance при проверке данных.


## 3. Обучение

```bash
econo-train --data data/bots.jsonl --out artifacts/v1-smoke --version v1 --width 16 --epochs 2 --device cpu --validation-only
econo-train --data data/bots.jsonl --out artifacts/v1 --version v1 --width 64 --epochs 30 --device auto --validation-only
```

Подбор выполняется на validation. После выбора по validation-играм зафиксируйте checkpoint и оцените **его же** на независимом test без повторного обучения; порядок и команды — в [протоколе V1](v1/RESEARCH.md#8-research-results-и-финальный-test). Если test уже использовался для подбора, нужен новый независимый test. Модель `model.pt` и `report.json` находятся в `--out`. Для других версий используйте отдельные артефакты. Полные переходы обязательны для V4. Старые прогнозные checkpoint не поддерживают `/recommend`, нужно переобучить.

## 4. Проверка и запуск

```bash
python -m pytest -q
econo-score --checkpoint artifacts/v1/model.pt --input snapshot.json
econo-serve --checkpoint artifacts/v1/model.pt --host 0.0.0.0 --port 8090
```

snapshot.json — объект с snapshot и необязательным maxCashRisk (см. ARCHITECTURE.md). Для Docker использовать ml/Dockerfile и монтировать новый model.pt в /weights/model.pt. Настроить strategy.econoformer.url на HTTP-адрес сервиса. При отключённом URL — отдельный rules baseline; если включён и ML недоступен — без рекомендованного плана. 

Устаревшие forecast/rank оставлены отдельными экспериментальными методами: --objective forecast или --objective rank, econo-score --forecast. Они не используются Java для рекомендации.

Проверка в играх и сравнение моделей описаны в TRAINING.md. Реальных результатов обучения пока нет.

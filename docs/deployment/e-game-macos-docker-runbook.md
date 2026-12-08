# e-game на Mac через Docker

Задание локальному агенту. Разверни и прогони e-game на MacBook с Apple Silicon. Доведи проверку до рабочего совета EconoFormer для игрока. Запускай команды сам. Для действий, которым действительно нужен браузер или подтверждение macOS, используй доступный интерфейс или сообщи конкретный блокер.

Репозиторий [dmitry-baranov/e-game](https://github.com/dmitry-baranov/e-game), ветка `develop`. Контрольный коммит [ac755da](https://github.com/dmitry-baranov/e-game/commit/ac755da1e2892d552720580437ce87b31c58d4aa) содержит новый советник. Проверь, что он входит в историю текущего `develop`. Запиши фактический SHA, на котором запускаешь проверку.

Все контейнеры ниже предназначены для локального теста. Используй CPU PyTorch внутри Linux-контейнера, нативную архитектуру `linux/arm64` там, где образ её поддерживает, и PostgreSQL из штатного Compose. Локальный Java, Maven и Python для этих шагов не нужны.

## 1. Проверь Docker и разверни два контура

Установи официальный Docker Desktop для Apple Silicon, если его ещё нет. Запусти Desktop и дождись успешного `docker info`. Для override синтаксиса требуется Docker Compose 2.24.4 или новее. Выполняй блоки по порядку из корня checkout в одной оболочке Bash, чтобы сохранить функции и переменные. При ненулевом коде сначала выясни причину. У штатных образов и CPU-колеса PyTorch 2.15.0 для Python 3.12 проверено наличие сборок для ARM64.

```bash
uname -m
docker info --format '{{.OSType}}/{{.Architecture}}'
docker compose version

# Если локального checkout ещё нет
# git clone --branch develop https://github.com/dmitry-baranov/e-game.git
# cd e-game

git status --short --branch
git fetch origin develop
git rev-parse HEAD
git merge-base --is-ancestor ac755da HEAD

# При другом HEAD или незакоммиченных правках используй отдельный чистый
# checkout/worktree ветки origin/develop. Не сбрасывай чужие изменения.
```

В отдельном рабочем каталоге создай настройки. Игровая и экспериментальная БД получат собственные volumes. Приложения будут доступны только на Mac по адресам [игра](http://127.0.0.1:18080) и [эксперименты](http://127.0.0.1:18081/admin/bot-experiments). Базы и Python-сервис доступны внутри Docker.

```bash
umask 077
mac_dir="$(mktemp -d "${TMPDIR:-/tmp}/egame-macos.XXXXXX")"
mac_run="mac-$(date -u +%Y%m%dT%H%M%SZ)"
game_project='egame-mac-game'
lab_project='egame-mac-lab'
game_db_password="$(openssl rand -hex 24)"
lab_db_password="$(openssl rand -hex 24)"
ml_image='egame-mac-ml:dev'

printf 'EGAME_DB_PASSWORD=%s\nEGAME_EXPERIMENT_DB_PASSWORD=%s\nEGAME_SOURCE_COMMIT=%s\n' \
    "$game_db_password" "$lab_db_password" "$(git rev-parse HEAD)" > "$mac_dir/compose.env"
printf 'EGAME_DSN=postgresql://postgres:%s@experiment-db:5432/experiments\n' \
    "$lab_db_password" > "$mac_dir/ml.env"
printf 'SPRING_DATASOURCE_PASSWORD=%s\n' "$game_db_password" > "$mac_dir/java-test.env"
unset game_db_password lab_db_password

cat > "$mac_dir/game.yml" <<'YAML'
services:
  db:
    ports: !reset []
  app:
    ports: !override
      - "127.0.0.1:18080:8080"
YAML
cat > "$mac_dir/lab.yml" <<'YAML'
services:
  experiment-db:
    ports: !reset []
  experiment-app:
    ports: !override
      - "127.0.0.1:18081:8080"
YAML

game() {
    docker compose --env-file "$mac_dir/compose.env" -p "$game_project" \
        -f compose.yml -f "$mac_dir/game.yml" "$@"
}
lab() {
    docker compose --env-file "$mac_dir/compose.env" -p "$lab_project" \
        -f compose.experiment.yml -f "$mac_dir/lab.yml" "$@"
}
game_ml() {
    docker compose --env-file "$mac_dir/compose.env" -p "$game_project" \
        -f compose.yml -f "$mac_dir/game.yml" -f compose.ml.yml "$@"
}

game config --quiet
lab config --quiet
game up -d --build
lab up -d --build
game ps
lab ps
```

Если проекты с этими именами уже существуют, выбери новые имена до `up` или используй их исходный env-файл. У PostgreSQL смена переменной окружения существующего volume не меняет пароль роли. Для проверки старта используй `game logs --tail=100 app` и `lab logs --tail=100 experiment-app`. PostgreSQL должен стать `healthy`, а в Java должны пройти миграции Flyway. Для проверки HTTP открой `/sign-in` на обоих портах.

Если образ не скачивается или Docker сообщает `no matching manifest`, проверь `docker buildx imagetools inspect <image:tag>` для точного тега из сообщения. Штатные Dockerfile используют Maven с Temurin 25, Temurin 25 JRE, Python 3.12 и PyTorch 2.15.0 CPU. Обход через `linux/amd64` используй только для конкретного проблемного образа после проверки тега. Зафиксируй, какой контейнер пришлось запустить в эмуляции.

## 2. Проверь первую рекомендацию по правилам

1. В обычной игре на порту 18080 зарегистрируй первого пользователя через `/sign-up`. На пустой БД он станет администратором. В отдельной сессии браузера зарегистрируй ещё минимум одного пользователя с ролью игрока. Если форма создания игры требует несколько игроков, добавь нужное количество.
2. Из профиля администратора открой «Новая игра» (`/game`) и создай локальную партию с тестовыми игроками. Под игроком открой `/game/{id}/strategies` или нажми «Получить стартовый план» на форме открытия предприятия.
3. Убедись, что совет появляется без ввода своего плана и помечен «Совет по игровым правилам». Перенеси его в форму и сравни цену, объём, качество, ассортимент, мощность и рекламу с карточкой. Проверь, что форма редактируется и предприятие открывается только после отправки формы. Для второго теста можно пока оставить другого игрока или новую партию с неоткрытым предприятием.

При HTTP 500 зафиксируй URL и первое исключение из логов. В старых шаблонах входа и экспериментов встречается `?html`. Если FreeMarker явно сообщает конфликт с auto-escaping в `.ftlh`, в локальной ветке убери ручной `?html` у конфликтующих выражений в упавшем шаблоне и повтори запрос. Оставь штатное HTML-экранирование и CSRF. Если ошибки нет, этот шаг пропусти.

## 3. Запусти ботов, экспортируй данные и обучи модель

В экспериментальном контуре на порту 18081 зарегистрируй первого администратора отдельно. Открой `/admin/bot-experiments` и запусти пилотную серию через интерфейс.

| Поле | Значение для первого прогона |
|---|---|
| Режим | `COLLECT` |
| Завершённых игр | 8 |
| Одновременно | 1–2 |
| Количество ботов | От 4 до 6 |
| Дней в игре | От 30 до 40 |
| Seed | 42 |
| Рынки и политики | Несколько рынков и политики по умолчанию |

Дождись завершения и запиши ID серии. Для обучения нужны минимум три различных игровых seed. Ориентируйся на завершённые игры и полные циклы, поэтому при нехватке строк запусти дополнительную серию с другим seed. Короткие игры здесь нужны для проверки запуска. В исследовательском прогоне используй диапазон 100–200 дней и отдельную выборку игр.

Из того же checkout собери CPU-образ один раз. Контейнер обучения пишет в `ml/data` и `ml/artifacts` на Mac. Подключение к БД идёт по имени сервиса `experiment-db`.

```bash
docker build -t "$ml_image" ./ml
mkdir -p ml/data "ml/artifacts/$mac_run"

ml_run() {
    docker run --rm -i --network "${lab_project}_default" \
        --user "$(id -u):$(id -g)" \
        --env-file "$mac_dir/ml.env" \
        --mount "type=bind,src=$PWD/ml,dst=/work" \
        -w /work -e OMP_NUM_THREADS=2 -e MKL_NUM_THREADS=2 "$ml_image" "$@"
}

ml_run python -c 'import platform, torch; print(platform.machine(), torch.__version__); assert not torch.cuda.is_available()'

# Вставь фактический ID серии. Для нескольких серий укажи все ID через пробел.
series_id=1
ml_run econo-export --series "$series_id" --output "data/$mac_run.jsonl"

ml_run python - "data/$mac_run.jsonl" <<'PY'
import sys
from collections import Counter
from econoformer.data import read_rows
rows = read_rows(sys.argv[1])
counts = Counter(r["snapshot"]["opened"] for r in rows)
seeds = {int(r["seed"]) for r in rows}
print(f"Строки: {len(rows)}, старт: {counts[False]}, следующие циклы: {counts[True]}, seed: {len(seeds)}")
assert len(seeds) >= 3 and counts[False] and counts[True]
PY

ml_run econo-train --data "data/$mac_run.jsonl" \
    --out "artifacts/$mac_run/action_attention" \
    --device cpu --variant action_attention --objective forecast \
    --width 32 --batch-size 64 --epochs 1 --seed 42

export EGAME_MODEL_CHECKPOINT="$PWD/ml/artifacts/$mac_run/action_attention/model.pt"
test -s "$EGAME_MODEL_CHECKPOINT"
test -s "ml/artifacts/$mac_run/action_attention/report.json"
chmod a+r "$EGAME_MODEL_CHECKPOINT"

ml_run python - "artifacts/$mac_run/action_attention/report.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as file:
    report = json.load(file)
print("Этапы в train:", report["trained_stages"])
assert set(report["trained_stages"]) == {False, True}
assert report["test"]["n"] > 0
PY
```

Если в `trained_stages` отсутствует одна стадия, собери дополнительные игры и повтори обучение. Одноэпоховый checkpoint нужен для проверки интеграции. Из него нельзя выводить качество научного метода.

## 4. Подключи веса и проверь совет через игру

```bash
game_ml config --quiet
game_ml up -d --build
game_ml ps
game_ml logs --tail=80 econoformer app
```

У сервиса `econoformer` нет опубликованного порта. Java обращается к `http://econoformer:8090`. Проверь HTTP-контракт из контейнера отдельно от интерфейса.

```bash
game_ml exec -T econoformer python - <<'PY'
import json
from urllib.request import Request, urlopen

action = dict(productCount=20, price=12, quality=.5, assortment=2,
              advertisingIntensity=0, advertisingDays=0, businessCreditAmount=0,
              horizonDays=2, capacity=10)
for opened in (False, True):
    snapshot = {"day": 8 if opened else 0, "opened": opened,
                "balance": 100 if opened else None, "capacity": 10 if opened else None}
    data = json.dumps({"snapshot": snapshot, "actions": [action, dict(action, price=13)]}).encode()
    request = Request("http://127.0.0.1:8090/forecast", data=data,
                      headers={"Content-Type": "application/json"})
    with urlopen(request, timeout=5) as response:
        values = json.load(response)
    assert len(values) == 2
    assert all(set(item) == {"sales", "capitalChange", "stock", "cashRisk"} for item in values)
    assert all(0 <= item["cashRisk"] <= 1 for item in values)
    print("Прогноз получен", "после открытия" if opened else "для первого хода")
PY
```

Под игроком проверь следующие сценарии.

1. **Первый ход.** На неоткрытом предприятии снова получи рекомендацию. Ожидается текст «EconoFormer прогнозирует» и четыре оценки. В логах Python должен быть `POST /forecast` с 200. Проверь перенос параметров и запуск только после подтверждения игроком.
2. **Следующий ход.** Запусти игровые дни под администратором, заверши текущий цикл и при необходимости поставь торговлю на паузу. Под игроком обнови совет. При наличии хотя бы двух допустимых вариантов одинаковой длительности Java должна получить прогноз. Проверь, что старый совет после смены дня не переносится как актуальный, а собственные параметры по-прежнему можно ввести вручную.
3. **Запасной режим.** Выполни `game_ml stop econoformer` и обнови совет. Должна появиться рекомендация по правилам вместо ошибки. Запусти сервис обратно командой `game_ml start econoformer` и проверь возвращение прогноза. Если после открытия всё ещё видны правила, сверяй логи. Возможные причины — мало допустимых вариантов на одном горизонте, другой checkpoint или ошибка запроса.

## 5. Прогони тесты и варианты модели

Юнит-тесты Python используют тот же образ, что и сервис, и проверяют все пять архитектур, загрузку весов и подготовку пар для ранжирования.

```bash
docker run --rm --user 0:0 --mount "type=bind,src=$PWD/ml,dst=/work,readonly" \
    -w /work -e OMP_NUM_THREADS=2 -e PYTHONDONTWRITEBYTECODE=1 "$ml_image" \
    sh -ec 'python -m pip install --no-cache-dir pytest==9.2.0 && python -m pytest -p no:cacheprovider -q tests'
```

Для Java-тестов используй отдельную тестовую БД внутри локального PostgreSQL. Maven запускается в Docker с JDK 25.

```bash
check_db="egame_checks_$(date +%s)"
game exec -T db psql -U postgres -d postgres -v ON_ERROR_STOP=1 \
    -c "CREATE DATABASE $check_db"

docker run --rm --network "${game_project}_default" \
    --env-file "$mac_dir/java-test.env" \
    -e SPRING_DATASOURCE_USERNAME=postgres \
    -e "SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/$check_db" \
    --mount "type=bind,src=$PWD/backend,dst=/src,readonly" \
    maven:3.10.2-eclipse-temurin-25 \
    sh -ec 'cp -R /src /tmp/egame-backend && cd /tmp/egame-backend && mvn -B clean test'
```

Для проверки сменных моделей обучи на одинаковых данных и seed ещё четыре одноэпоховых checkpoint. Каждый вывод сохраняется отдельно.

```bash
for variant in full pooled no_history no_competitors; do
    ml_run econo-train --data "data/$mac_run.jsonl" --out "artifacts/$mac_run/$variant" \
        --device cpu --variant "$variant" --objective forecast --width 32 --batch-size 64 --epochs 1 --seed 42 || break
    chmod a+r "ml/artifacts/$mac_run/$variant/model.pt"
done

# Проверить хотя бы одно переключение, например на full.
export EGAME_MODEL_CHECKPOINT="$PWD/ml/artifacts/$mac_run/full/model.pt"
test -s "$EGAME_MODEL_CHECKPOINT"
game_ml up -d --force-recreate econoformer
```

После переключения повтори HTTP-проверку и запрос совета. Веса каждого варианта загружаются в один и тот же сервис. Для возврата на `action_attention` укажи исходный путь и пересоздай `econoformer` той же командой.

### Граница текущего прогона

- `--objective rank` требует альтернативных прогонов из одного состояния. Обычный `COLLECT` подходит для `--objective forecast`. Код ранжирования можно проверить на синтетических парах схемы 3. В каждой паре должны совпадать `seed`, `state_id`, `snapshot` и `action.horizonDays`; действия и результаты различаются. Группы должны попасть в train, validation и test. Автоматическое ветвление игрового состояния ещё предстоит реализовать. Синтетика подтверждает работу кода, реальное качество совета проверяется уже на игровых альтернативах.
- CatBoost, Ridge, TabM и TabICLv2 пока описаны как будущие сравнения. Разворачиваем реализованные варианты EconoFormer и Java-советник на правилах.

Для отдельной технической проверки `rank` можно создать маленький искусственный набор из реальных снимков, подставив условные результаты. Такие отчёты маркируй как синтетические.

```bash
ml_run python - "data/$mac_run.jsonl" "data/$mac_run-rank-synthetic.jsonl" <<'PY'
import json, sys
from econoformer.data import read_rows

samples = {}
for row in read_rows(sys.argv[1]):
    samples.setdefault(row["snapshot"]["opened"], row)
assert set(samples) == {False, True}
with open(sys.argv[2], "x", encoding="utf-8") as output:
    for seed in range(6):
        for stage, row in enumerate((samples[False], samples[True])):
            for variant in (0, 1):
                action = dict(row["action"], price=float(row["action"]["price"]) + variant * .10)
                item = dict(row, seed=seed, state_id=f"synthetic:{seed}:{stage}",
                            decision_id=seed * 4 + stage * 2 + variant + 1,
                            action=action, target=[5, 10 + 3 * variant, 2, 0])
                output.write(json.dumps(item, ensure_ascii=False) + "\n")
PY

ml_run econo-train --data "data/$mac_run-rank-synthetic.jsonl" \
    --out "artifacts/$mac_run/rank-synthetic" --device cpu \
    --variant action_attention --objective rank --width 32 --epochs 1
```

Проверь появление `report.json` с `test.pair_loss` и `test.pair_accuracy`. Оставь игровой сервис на checkpoint из настоящего экспорта.


## 6. Что вернуть по итогу

- SHA, версия macOS и Docker Compose, архитектура контейнеров и адреса обоих контуров.
- ID серии, количество завершённых игр, экспортированных циклов, первых ходов и уникальных seed.
- Варианты, для которых получены `model.pt` и `report.json`, итог Java/Python-тестов и отдельно результат сценариев «старт», «следующий ход», «перенос в форму», «запасной режим» и «смена весов».
- Если есть блокер, приведи точную команду или URL, первую значимую ошибку и результаты попыток восстановления. Пароли, DSN, cookies и полные env-файлы в отчёт не включай.
- После проверки можно оставить оба контура запущенными или остановить через `game_ml stop` и `lab stop`. Тестовые базы и результаты сохрани для следующего прогона.

## Ссылки

- [Инструкция ML и контракт экспорта](https://github.com/dmitry-baranov/e-game/blob/ac755da1e2892d552720580437ce87b31c58d4aa/ml/README.md)
- [Исследовательский план и модели](https://github.com/dmitry-baranov/e-game/blob/ac755da1e2892d552720580437ce87b31c58d4aa/ml/ARCHITECTURE.md)
- [Docker Desktop для Mac](https://docs.docker.com/desktop/setup/install/mac-install/)
- [Правила merge и override Docker Compose](https://docs.docker.com/reference/compose-file/merge/)
- [CPU-колёса PyTorch](https://download.pytorch.org/whl/cpu/torch/)

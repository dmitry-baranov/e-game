# Развёртывание

См. [корневой README](../../README.md) и [ML README](../../ml/README.md). Сохранять имя Compose-проекта, volume и текущие пароли существующих БД. V5 добавляет engine_version и source_commit, приостанавливает старые RUNNING серии. Сделать резервную копию БД перед миграцией. Не запускать массовые эксперименты до проверок в backlog. Java 25, Docker Compose, PyTorch CUDA для RTX 5060.

Для проверки на Mac с Apple Silicon см. [запуск e-game и проверка советника в Docker](e-game-macos-docker-runbook.md).

## PostgreSQL 19

На 2026-12-07 актуальная стабильная версия — PostgreSQL 19.0. Базовые Compose-файлы закреплены на последнем патче 14.25 только для доступа к существующим данным. 14.x больше не поддерживается. Не заменять major tag на старом PGDATA.

Для **пустых тестовых БД**, с отдельными Compose project names и свободными портами (не одновременно с действующими сервисами):

```bash
docker compose -p egame-pg19-test -f compose.yml -f compose.postgres19.yml config
docker compose -p egame-pg19-test -f compose.yml -f compose.postgres19.yml up -d --build --pull always
docker compose -p egame-lab-pg19-test -f compose.experiment.yml -f compose.experiment.postgres19.yml config
docker compose -p egame-lab-pg19-test -f compose.experiment.yml -f compose.experiment.postgres19.yml up -d --build --pull always
````

Overrides используют !override (Docker Compose >=2.24.4) и новые volumes с путём /var/lib/postgresql. Не переключать работающий проект без миграции: новая БД будет пустой. Проверить Flyway, Hibernate, JDBC и весь игровой цикл на PostgreSQL 19, включая экспорт ML. Проверка ещё не проводилась.

Миграция действующих БД: инвентаризировать оба проекта и volumes, остановить запись (включая экспериментальный scheduler), создать защищённые резервные копии обеих БД и ролей через pg_dump/pg_dumpall с подходящей версией клиента, проверить восстановление в отдельном PG19 volume. Сверить количество строк, пользователей, игры, циклы, долги, журнал решений, Flyway schema history и sequence values; повторить тесты и ML export. Только после проверки переключить приложение на восстановленную БД. Старые volumes сохранить до подтверждения и использовать для отката, не удалять. Не запускать запись одновременно в старую и новую БД. Подробности: https://www.postgresql.org/docs/19/release-19.html .

# Архитектура e-game

Репозиторий: модульный монолит backend + локальный Python ML. Не выделяем микросервисы и отдельные Maven-модули до необходимости. Один движок используется для людей и ботов. Две БД и два запуска JAR сохраняют изоляцию данных.

## Фактическая структура

backend/ — Maven, Java, шаблоны, Flyway, тесты и Dockerfile; ml/src/econoformer — Python package; ml/v1–v4 — этапы архитектуры и эксперименты (notebook V1 в ml/v1); ml/tests — тесты; docs — знания и история; infrastructure — вспомогательные инструменты. Compose в корне для стабильных команд и volumes.

## Целевые предметные области (следующий отдельный рефакторинг)

```text
ru.itis.egame/
  EGameApplication.java
  game/          # жизненный цикл, участники, применение планов
  economy/       # production, market, finance; чистые правила
  experiment/    # series, scenario, runner, journal
  bot/           # policy interface, registry, implementations
  analytics/     # read models, queries, reports
  recommendation/# snapshot, advice, model port/adapter
  identity/      # account, authentication, authorization
  common/        # shared minimal primitives/config
```

Пока реальные Java-пакеты остаются ru.itis.diploma и имя BachelorDiplomaApplication сохранено; переименование и выделение предметных пакетов выполнять отдельным PR после зелёной сборки. JPA-сущности, имена таблиц и Flyway версии не меняются от перемещения исходников. Порядок: rename namespace + entrypoint, затем вынести чистую экономику, затем стратегии и аналитический read-side. На каждом шаге запускать Maven и интеграционные тесты. Не использовать глобальные замены по архивам или бинарным файлам.

Модуль experiment зависит от game/economy, не наоборот. Бот получает только публичный снимок; не читает экспериментальный журнал. Аналитика read-only. Recommendation зависит от контракта модели, а не от Python реализации. API с моделью — будущая задача, пока офлайн CLI. Тесты границ модулей обновлять вместе с пакетами.

ML: пакет через pyproject.toml, одно место реализации, CLI-обёртки сохранены для старых команд; notebook импортирует пакет. Выделить configs/ при появлении реальных версионируемых конфигураций запуска (сейчас argparse), не создавать пустые каталоги ради симметрии.

# e-game

Экономическая конкурентная игра и исследовательская платформа: автоматические игры, анализ экономических решений и обучение EconoFormer.

## Структура

| Каталог | Назначение |
|---|---|
| [backend/](backend/) | Java 25 / Spring Boot, единый движок, web, эксперименты, статистика |
| [ml/](ml/) | Python / PyTorch, экспорт, обучение, прогнозирование и notebook |
| [docs/](docs/) | Архитектура, исследования, решения, развёртывание, архив и backlog |
| [infrastructure/](infrastructure/) | Вспомогательные инструменты развёртывания и проверок |

Обычная игра и экспериментальный контур используют один JAR и разные PostgreSQL. Порты 8080 и 8081, базы на localhost:5436 и :5437. Корневые Compose-файлы сохранены, чтобы не менять имена существующих volumes.

## Запуск

Скопировать .env.example в .env и задать уникальные пароли. Для существующего PostgreSQL volume указать текущий пароль роли или согласованно сменить его в PostgreSQL: изменение POSTGRES_PASSWORD не меняет пароль существующей роли. Не удалять volumes.

```bash
docker compose up -d --build
# Отдельная база и приложение для экспериментов:
EGAME_SOURCE_COMMIT=$(git rev-parse HEAD) docker compose -p e-game-lab -f compose.experiment.yml up -d --build
```

Обычная игра: http://localhost:8080. Эксперименты: http://localhost:8081/admin/bot-experiments. Регистрация первого администратора выполняется в каждой отдельной БД; не выставлять пустое приложение наружу до регистрации. При существующем развёртывании сохранять исходное имя compose-проекта.

Для новых экспериментов — market-v6, bots-v9, economy-v2. Данные economy-v1 не смешивать с новыми. Перед массовой генерацией выполнить проверки из backlog и инструкции ML.

PostgreSQL 14.25 оставлен в базовых Compose-файлах только для безопасного доступа к существующим volumes; ветка 14 больше не поддерживается. Для новых тестовых установок предусмотрены отдельные PostgreSQL 19.0 override-файлы с новыми volumes. Порядок перехода: [развёртывание](docs/deployment/README.md#postgresql-19).

## Советник игрока

На странице игры выберите «Получить рекомендацию». Советник сам предложит стартовый или очередной производственный план. Кнопка переноса заполнит форму, где параметры можно изменить перед подтверждением. По умолчанию доступны советы по игровым правилам. Для прогнозов EconoFormer подключите обученный checkpoint по [инструкции](ml/README.md#6-советник-в-игре).

## Разработка и исследование

Java: `cd backend && ./mvnw clean package` (JDK 25 LTS, Maven 3.10.2, Spring Boot 4.2.0; тестовая PostgreSQL). Python: `cd ml`, CPython 3.15.2, PyTorch 2.15.0 / CUDA 13.2, создать venv, установить совместимое колесо, `pip install -r requirements.txt`, затем `python -m pytest`. Инструкция: [ml/README.md](ml/README.md).

[Границы модулей](docs/architecture/MODULES.md) · [Целевая структура](docs/architecture/STRUCTURE.md) · [Политики и рынки](backend/src/main/java/ru/itis/diploma/experiment/bot/README.md) · [Исследование архитектуры ML](ml/ARCHITECTURE.md) · [Notebook](ml/v1/notebooks/00_Quickstart.ipynb) · [Технический backlog](docs/TECHNICAL_BACKLOG.md) · [История изменений](CHANGELOG.md).

Статус исследовательской ветки: изменения экономики и структуры требуют полной проверки Java 25 + PostgreSQL и браузера. Main не изменён.

# Java backend

Java 25, Spring Boot, PostgreSQL, Flyway. Один JAR для обычной игры и экспериментального контура. Maven запускается из этой папки.

```bash
./mvnw clean package
```

Тесты требуют отдельной PostgreSQL. Не использовать production или базу собранных экспериментов для интеграционных тестов. Настройки: SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME, SPRING_DATASOURCE_PASSWORD. Корневой Compose собирает этот каталог.

[Модули](../docs/architecture/MODULES.md) · [Целевая архитектура](../docs/architecture/STRUCTURE.md) · [Backlog](../docs/TECHNICAL_BACKLOG.md).

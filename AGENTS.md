# e-game
- Spring Boot/Java 25, FreeMarker, PostgreSQL; preserve Russian UI and existing business semantics. Read `MODULES.md` for module boundaries, not every historical analytics task.
- Game rules and simulations: `src/main/java/ru/itis/diploma/service/` and adjacent model/repository; HTTP/forms: controller/dto; UI: `src/main/resources/templates/`; tests: `src/test/`. Verify exact feature symbols with search. `analitics/` holds staged experiment plans/reports; consult relevant stage only.
- Test: `./mvnw test`; package: `./mvnw clean package`; validate Compose: `docker compose config --quiet`. Integration tests require disposable test PostgreSQL; never use production data.
- Preserve reproducibility, experiment isolation and game-day transaction behavior. Do not run volume deletion or migration against user data. Read README's autonomous experiment section when changing bots/experiments; keep ordinary game and experiment deployments separate.

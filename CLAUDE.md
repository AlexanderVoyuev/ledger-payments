# ledger-payments

Double-entry ledger and payments service in one monorepo:

- `backend/`: one Spring Boot 4.2 application split into Spring Modulith modules, on PostgreSQL (one schema
  per module). Java 25, Gradle Kotlin DSL.
- `frontend/`: Angular 22 single-page app, standalone components, Vitest. It calls the backend only
  through its public REST API under `/api/v1`.

Each folder has its own toolchain and CI workflow (`.github/workflows/backend.yml`, `frontend.yml`), triggered
only by changes in that folder. Run commands from inside the folder.

## Commands

Backend (`cd backend`):
- `./gradlew build`: compile and run all tests. Needs a running Docker daemon (Testcontainers).
- `./gradlew test --tests '*ModularityTests'`: module boundary check only, no Docker needed.
- `./gradlew bootRun`: starts the app on :8080; Spring Boot Docker Compose support starts `compose.yaml` first.
- `./gradlew bootTestRun`: starts the app against Testcontainers instead of Compose.

Frontend (`cd frontend`):
- `npm start`: dev server on :4200; `proxy.conf.json` forwards `/api` to :8080, so no CORS config is needed.
- `npx ng test --watch=false`: unit tests once. `npm run build`: production build.

## Backend modules

Root package `io.github.alexandervoyuev.ledgerpayments`. Each direct subpackage is a module, and its
`package-info.java` declares `@ApplicationModule(allowedDependencies = ...)`. `ModularityTests` fails the
build on a cycle, an undeclared dependency, or access to another module's internals.

| Module | May depend on | Status |
|---|---|---|
| shared | nothing | week 1 |
| ledger | shared | week 1 |
| accounts | ledger, shared | week 1 |
| idempotency, outbox, transfers | see the Modulith design tab | week 2 |

Rules:
- Only a module's base package is public (API interfaces, view records, events). Put implementation in
  `internal/` and controllers in `web/`.
- The ledger is the only module that writes money. It calls no other module.
- No module reads another module's tables, and no JPA relation crosses a module; refer to other modules'
  entities by id.

## Data

- Flyway migrations live in `backend/src/main/resources/db/migration/<module>/`. A new module's schema must
  also be added to `spring.flyway.schemas` in `application.yaml`.
- Name migrations `V<yyyyMMddHHmm>__<module>_<what>.sql` so versions stay unique across modules.
- Hibernate runs with `ddl-auto: validate`; the schema comes only from Flyway.
- Money is `long` minor units in a `Money` record; never `double`, and `BigDecimal` only for FX rates. The
  API sends `amountMinor` + `currency`; the frontend formats for display and never does arithmetic on floats.
- Journal entries and postings are append-only; corrections are reversal entries.

## Scope

The MVP UI is deliberately thin: accounts list, account balance and posting history, send a transfer.
Anything else waits until the MVP definition of done passes.

## Docs

- The design spec is in Claude Docs: "Ledger & Payments Service — Discovery"
  (https://claude.ai/artifact/VMiJxLn4sGZBNGMsKYa9eg), tab "Modulith design" for modules, entities and API.
  It predates the monorepo and the UI decision (ADR 2).
- Architecture decisions go in `docs/adr/` as numbered ADRs, each with the options rejected.

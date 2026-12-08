# ledger-payments

Ledger & Payments Service: a double-entry ledger with a payments API and a thin web UI.

- `backend/`: Spring Modulith modular monolith on Java 25, Spring Boot 4 and PostgreSQL
- `frontend/`: Angular 22

Work in progress: the project skeleton is in place, and the ledger core is next.

## Run

Requirements: JDK 25, Node.js 24 or 26, and Docker.

```sh
cd backend
./gradlew build      # compile and run all tests (Testcontainers)
./gradlew bootRun    # start the API on :8080; Docker Compose starts Postgres

cd frontend
npm ci
npm start            # UI on http://localhost:4200, proxies /api to :8080
```

Health check: `curl localhost:8080/actuator/health`.

## Decisions

- [ADR 1: Modular monolith with Spring Modulith](docs/adr/0001-modular-monolith.md)
- [ADR 2: Monorepo with a thin Angular UI](docs/adr/0002-monorepo-with-angular-ui.md)

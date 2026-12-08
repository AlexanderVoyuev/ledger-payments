# ledger-payments

Ledger & Payments Service: a double-entry ledger with a payments API and a thin web UI, built as microservices.

- `backend/api-gateway`: the public entry point, Spring Cloud Gateway
- `backend/ledger-service`: accounts, journal, postings and balances; the only service that writes money
- `backend/transfers-service`: transfer requests, idempotency keys and transfer state
- `frontend/`: React

Java 25, Spring Boot 4, PostgreSQL with one database per service, and hexagonal architecture inside each service.

Work in progress: the project skeleton is in place, and the ledger core is next.

## Run

Requirements: Docker with Compose, and Node.js 24 or 26 for the UI. JDK 25 to work on the backend.

```sh
docker compose up --build    # Postgres and all services; the API is on http://localhost:8080

cd frontend
npm ci
npm run dev                  # UI on http://localhost:5173, proxies /api to :8080
```

Health check: `curl localhost:8080/actuator/health`.

## Decisions

- [ADR 1: Microservices cut by capability](docs/adr/0001-microservices.md)
- [ADR 2: Monorepo with a thin React UI](docs/adr/0002-monorepo-with-react-ui.md)
- [ADR 3: Hexagonal architecture inside each service](docs/adr/0003-hexagonal-architecture.md)

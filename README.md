# ledger-payments

Ledger & Payments Service: a double-entry ledger with a payments API and a thin web UI, built as microservices.

The guiding rule: **money moves inside one service**. Every booking is one local ACID transaction in `ledger-service`.

- `backend/api-gateway`: the public entry point, Spring Cloud Gateway
- `backend/ledger-service`: accounts, journal, postings and balances; the only service that writes money
- `backend/transfers-service`: transfer requests, idempotency keys and transfer state
- `frontend/`: React

Java 25, Spring Boot 4, PostgreSQL with one database per service, and hexagonal architecture inside each service.
`transfers-service` will be written in Kotlin (ADR 7).

## Status

Work in progress. The core of the ledger is built and tested; sending a transfer is not built yet.

| Part | State |
|---|---|
| `ledger-service` | Accounts, bookings, posting history and reversals work. Every booking is published to Kafka through an outbox; its guarantees are not finished yet. |
| `transfers-service` | Skeleton. The behaviour is agreed in a spec, none of it is implemented. |
| `api-gateway` | Routes `/api/v1/accounts/**` and `/api/v1/transfers/**`. No token checks or rate limits yet. |
| `frontend` | Skeleton: an empty page with a header. |
| Sign-in | No identity provider yet, so `ledger-service` starts only with its test setup (see [Run](#run)). |

Each feature starts as a spec with rules and examples, and its acceptance tests come from that spec:

| Spec | Service | State |
|---|---|---|
| [Open an account](docs/specs/open-account.md) | `ledger-service` | implemented, except the check that a read-only sign-in may not open an account |
| [Close an account](docs/specs/close-account.md) | `ledger-service` | implemented |
| [Book a journal entry](docs/specs/book-journal-entry.md) | `ledger-service` | implemented |
| [Posting history](docs/specs/posting-history.md) | `ledger-service` | implemented |
| [Reverse a journal entry](docs/specs/reverse-journal-entry.md) | `ledger-service` | implemented |
| [Publish journal entries](docs/specs/publish-journal-entries.md) | `ledger-service` | in progress: rules 1 to 5 of 7 |
| [Send a transfer](docs/specs/send-transfer.md) | `transfers-service` | agreed, not implemented |

Next: the rest of the ledger's outbox and its concurrency and property tests, then transfers with fee, idempotency and recovery after a timeout, then
the UI.

## What the ledger guarantees

- The postings of an entry sum to zero in each currency, and an entry is booked completely or not at all.
- Entries and postings are never changed or deleted. A correction is a new entry that mirrors the original.
- A customer account never drops below zero.
- A repeated request with the same key does not open a second account or move the money twice.
- Amounts are whole minor units (cents), never floating point.

## API of `ledger-service`

The full contract is in [docs/api/ledger-service.yaml](docs/api/ledger-service.yaml).

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/accounts` | Open an account |
| `GET /api/v1/accounts/{id}` | Read an account and its balance |
| `GET /api/v1/accounts/{id}/postings` | Read the posting history, newest first, in pages |
| `POST /api/v1/accounts/{id}/close` | Close an empty account |
| `POST /internal/bookings` | Book a journal entry |
| `POST /internal/reversals` | Reverse a booked transfer |
| `GET /internal/accounts`, `GET /internal/accounts/{id}` | Find the bank's own accounts |

The gateway never routes `/internal/**`; those endpoints are for other services and bank officers.

## Run

Requirements: Docker with Compose, and Node.js 24 or 26 for the UI. JDK 25 to work on the backend.

```sh
docker compose up --build    # Postgres, Kafka and the services; the gateway is on http://localhost:8080

cd frontend
npm ci
npm run dev                  # UI on http://localhost:5173, proxies /api to :8080
```

Health check of the gateway: `curl localhost:8080/actuator/health`.

**Known gap:** `ledger-service` checks signed tokens, but no identity provider is configured yet, so it stops at startup under Compose and
the accounts API does not answer. To start it with a test key and its own database:

```sh
cd backend
./gradlew :ledger-service:bootTestRun    # on http://localhost:8081
```

The test key exists only inside that process, so requests from outside get 401. For now, the acceptance tests are the way to see the
ledger work.

## Test

```sh
cd backend
./gradlew check                          # all backend tests; needs Docker for Testcontainers
./gradlew :ledger-service:check          # one service

cd ../frontend
npm test -- --run
```

The acceptance tests of the ledger are in
[`backend/ledger-service/src/test/.../acceptance`](backend/ledger-service/src/test/java/io/github/alexandervoyuev/ledgerpayments/ledger/acceptance).

## Decisions

- [ADR 1: Microservices cut by capability](docs/adr/0001-microservices.md)
- [ADR 2: Monorepo with a thin React UI](docs/adr/0002-monorepo-with-react-ui.md)
- [ADR 3: Hexagonal architecture inside each service](docs/adr/0003-hexagonal-architecture.md)
- [ADR 4: An advisory lock keeps a customer within the account limit](docs/adr/0004-account-limit-advisory-lock.md)
- [ADR 5: A flag on the account marks a customer's default account in a currency](docs/adr/0005-default-account-flag.md)
- [ADR 6: Closing an account shares the key store with opening, and reads after a lock are fresh](docs/adr/0006-close-account-key-store-and-fresh-reads.md)
- [ADR 7: `transfers-service` is written in Kotlin, with jOOQ on virtual threads](docs/adr/0007-transfers-service-kotlin-stack.md)
- [ADR 8: SETTLEMENT may go below zero, and the bank's own accounts have no owner](docs/adr/0008-settlement-below-zero-and-internal-accounts.md)
- [ADR 9: A booking claims its caller's request id before it locks the accounts](docs/adr/0009-booking-claims-the-request-id-first.md)
- [ADR 10: An account's postings are ordered by a sequence number taken under the account's lock](docs/adr/0010-posting-order-by-sequence-under-the-lock.md)

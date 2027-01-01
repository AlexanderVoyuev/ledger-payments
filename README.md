# ledger-payments

Ledger & Payments Service: a double-entry ledger with a payments API and a thin web UI, built as microservices.

The guiding rule: **money moves inside one service**. Every booking is one local ACID transaction in `ledger-service`.

- `backend/api-gateway`: the public entry point, Spring Cloud Gateway
- `backend/ledger-service`: accounts, journal, postings and balances; the only service that writes money
- `backend/transfers-service`: transfer requests, idempotency keys and transfer state
- `backend/events-contract`: JSON Schemas of the events that services publish
- `frontend/`: React

Java 25, Spring Boot 4, PostgreSQL with one database per service, and hexagonal architecture inside each service.
`transfers-service` is written in Kotlin (ADR 7).

## Status

Work in progress. The core of the ledger is built and tested; sending a transfer works, is safe to retry and recovers after a timeout.
Reversing one works in the same way.

| Part | State |
|---|---|
| `ledger-service` | Accounts, bookings, posting history and reversals work. Every booking is published to Kafka through an outbox. |
| `transfers-service` | In progress. A customer can send money from their own account, with a flat fee, and a request repeated within 24 hours never sends money twice. A transfer that `ledger-service` did not answer for in time is finished by a recovery job. The customer can look their transfer up. A bank officer can reverse a completed transfer, and look up any transfer with its reversals. It publishes to Kafka how every transfer ended, and when one is reversed, through an outbox of its own. |
| `api-gateway` | Routes `/api/v1/accounts/**` and `/api/v1/transfers/**`. Refuses a request without a valid sign-in. No rate limits yet. |
| `frontend` | Skeleton: an empty page with a header. |
| Sign-in | Customers can register and sign in with Keycloak, and `ledger-service` accepts their tokens. The UI has no sign-in yet (see [Run](#run)). |

Each feature starts as a spec with rules and examples, and its acceptance tests come from that spec:

| Spec | Service | State |
|---|---|---|
| [Open an account](docs/specs/open-account.md) | `ledger-service` | implemented |
| [Close an account](docs/specs/close-account.md) | `ledger-service` | implemented |
| [Book a journal entry](docs/specs/book-journal-entry.md) | `ledger-service` | implemented |
| [Posting history](docs/specs/posting-history.md) | `ledger-service` | implemented |
| [Reverse a journal entry](docs/specs/reverse-journal-entry.md) | `ledger-service` | implemented |
| [Publish journal entries](docs/specs/publish-journal-entries.md) | `ledger-service` | implemented |
| [Keep the ledger correct under load](docs/specs/ledger-under-load.md) | `ledger-service` | implemented, as tests |
| [Send a transfer](docs/specs/send-transfer.md) | `transfers-service` | implemented |
| [Reverse a transfer](docs/specs/reverse-transfer.md) | `transfers-service` | implemented |
| [Publish transfer events](docs/specs/publish-transfer-events.md) | `transfers-service` | implemented |
| [Sign in](docs/specs/sign-in.md) | `api-gateway` | implemented |

Next: contract and failure tests between the two services, then the UI.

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
docker compose up --build    # Postgres, Kafka, Keycloak and the services; the gateway is on http://localhost:8080

cd frontend
npm ci
npm run dev                  # UI on http://localhost:5173, proxies /api to :8080
```

Accounts, events and customers are kept when you stop and start it. `docker compose down -v` deletes them all.

Health check of the gateway: `curl localhost:8080/actuator/health`.

Customers register and sign in on Keycloak's own pages (http://localhost:8180), which return them to the UI. Two demo customers exist
already, anna.demo@example.com and john.demo@example.com, and a bank officer, officer.demo@example.com, all with the password
`demo-password-for-local-use`.

**Known gap:** the UI does not send customers there yet, so there is no simple way to get a token by hand. For now, the acceptance tests
are the way to see the ledger work; `SignInIT` registers, signs in and opens an account as a browser would.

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

# 1. Microservices cut by capability

- Status: accepted
- Date: 2026-12-15

## Context

The service books money between accounts. Every booking must write balanced postings and update cached balances
atomically, under heavy concurrency on a few hot accounts. The project should also show distributed-systems work
(timeouts, retries, contracts, tracing, partial failure) in running code. It is built by one person in about two
weeks for the MVP, and runs locally with Docker Compose.

The full design is in Claude Docs:
[Microservices Discovery](https://claude.ai/artifact/NztumXY6jc7tqZJNauxajX).

## Options

1. **One deployable**: cheapest to build and run, one transaction for everything, but no
   distributed-systems evidence.
2. **One service per entity** (accounts, journal, transfers, fees): every transfer would need a balance check in
   one service and a journal write in another, so a 2PC or a saga per booking.
3. **One service per capability**: accounts, journal and balances stay together.

## Decision

Option 3. The MVP has three deployables:

| Service | Owns | Database |
|---|---|---|
| api-gateway | Public entry point and routing; later JWT validation and rate limits | none |
| ledger-service | Accounts, journal, postings, balances | `ledger_db` |
| transfers-service | Transfer requests, idempotency keys, transfer state | `transfers_db` |

- **Money moves inside one service.** A booking is still one local ACID transaction in ledger-service.
- **No shared database.** Each service has its own database and login role, and no role can connect to another
  service's database. Locally they share one Postgres container.
- **No shared runtime code.** Services may share contracts (event schemas, API descriptions) only. `buildSrc`
  shares build settings.
- **One Gradle build, one project per service** in the monorepo. Each service has its own CI job and image.
- **Spring Cloud Gateway Server Web MVC** on virtual threads, not the WebFlux variant, so every service uses the
  same servlet stack.
- **Compose DNS and environment variables** for discovery and configuration, not Eureka and a config server.

## Consequences

- transfers-service cannot know whether a booking happened when its call to the ledger times out. It will
  answer 202 PENDING and retry with the transfer id as idempotency key; the ledger books once per source id.
- The outbox row commits with the state change of the service that writes it, not with a change in another service.
- Local runs cost three JVMs and an extra network hop.
- Fewer features fit in the same two weeks, because infrastructure and failure handling take the difference.
- The main risk is a distributed monolith: services that can only change together. The rules above and contract
  tests are the protection against it.

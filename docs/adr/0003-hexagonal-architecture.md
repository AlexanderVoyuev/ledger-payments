# 3. Hexagonal architecture inside each service

- Status: accepted
- Date: 2026-12-15

## Context

Process boundaries separate the services (ADR 1), but nothing protects the structure inside one. The booking rules
need to stay readable and testable without Spring, a database or HTTP, and transfers-service has to swap its ledger
client for a fake in tests.

## Options

1. **Layers** (controller, service, repository): least code, but JPA entities tend to become the domain model.
2. **Hexagonal, one Gradle module per layer**: the compiler enforces the direction, at the cost of three or more
   Gradle projects per service.
3. **Hexagonal, one Gradle module per service, packages checked by ArchUnit**: the same rules, enforced by a test.

## Decision

Option 3, in ledger-service and transfers-service:

```
domain/                  model and rules, plain Java
application/port/in/     use case interfaces
application/port/out/    what the application needs from outside
application/service/     implements port/in, uses port/out, owns the transaction
adapter/in/web/          REST controllers
adapter/out/persistence/ JPA and JdbcClient
adapter/out/ledger/      HTTP client of ledger-service (transfers-service only)
```

`HexagonalArchitectureTests` in each service fails the build when:

- `domain` uses anything but itself and the JDK;
- `application` uses anything but itself, the domain, the JDK, `@Service` and `@Transactional`;
- an inbound adapter uses anything in the application except the inbound ports;
- an outbound adapter uses an inbound port, an application service or an inbound adapter.

The application layer may use Spring's stereotype and transaction annotations. Keeping it free of Spring would need
hand-written bean configuration and a transaction port, for little gain.

api-gateway has no domain, so it has no hexagon.

## Consequences

- Domain rules are unit-tested without Spring; adapters are tested against real Postgres or a stubbed HTTP service.
- Domain objects and JPA entities are separate classes, so each persistence adapter carries mapping code.
- The rule test is copied into both services, because they share no code.

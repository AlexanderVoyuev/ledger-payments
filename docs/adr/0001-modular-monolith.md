# 1. Modular monolith with Spring Modulith

- Status: accepted
- Date: 2026-12-08

## Context

The service books money between accounts. Every transfer must write balanced postings, update cached
balances and record an outbox event atomically, under heavy concurrency on a few hot accounts. The
system is built by one person in about two weeks for the MVP, and runs locally with Docker Compose.

## Options

1. **Microservices** (gateway, transfers-service, ledger-service, later payouts, fx, recon, aml), each with its
   own database. A full design exists as a separate discovery document.
2. **Modular monolith**: one deployable, split into Spring Modulith modules with verified boundaries and one
   PostgreSQL schema per module.

## Decision

Option 2: a modular monolith.

## Consequences

- A booking is one local ACID transaction: postings, balances, idempotency record and outbox row commit
  together. No 2PC, no saga, and no "did the remote booking happen?" timeout handling for internal transfers.
- Boundaries are enforced, not just intended: `ApplicationModules.verify()` fails the build on cycles,
  undeclared dependencies and access to another module's internals.
- One schema per module and no cross-module JPA relations keep a later split mechanical: a module's
  package, schema and migrations move together.
- One JVM, one Postgres and Kafka: the full stack starts in under a minute on a laptop.
- Cost: modules cannot be deployed or scaled on their own. Splitting out the ledger would bring in the
  problems the microservices design solves with idempotent internal calls, 202 PENDING and a recovery job.
  That design stays documented, not built.

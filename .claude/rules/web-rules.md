---
paths:
  - "backend/*/src/main/java/**/adapter/in/web/**"
  - "backend/*/src/main/kotlin/**/adapter/in/web/**"
  - "backend/api-gateway/src/main/**"
  - "docs/api/**"
---

# Web adapter and public API

## Controllers

- Controllers only translate: request DTO → inbound port → response DTO. No business logic, no repositories, no application services or
  outbound ports.
- DTOs are records. Never expose a domain object or a JPA entity. `@Valid` on every request body. Constructor injection only.
- Public paths are under `/api/v1`. Service-to-service endpoints are under `/internal/**` and never get a gateway route.

## Contract

- Ids are UUIDs, timestamps are ISO 8601 in UTC.
- Money is `"amountMinor": 5000, "currency": "EUR"`. Never a float or a decimal string. `transfers-service` refuses a number with a decimal
  point as 400 `VALIDATION_FAILED` (`send-transfer.md` Q15); Jackson would cut it to a whole one (`spring.jackson` in `application.yaml`).
  It refuses a currency sent as a number, such as 1, the same way (Rule 3); Jackson would take it as a position in the enum.
- Lists use cursor pagination: `?limit=50&cursor=…` returns `items` and `nextCursor`. Never offset.
- Every public POST needs an `Idempotency-Key` header, otherwise 400. Same key and same body returns the first response plus
  `Idempotent-Replayed: true`. Same key and different body returns 422 `IDEMPOTENCY_KEY_REUSED`.
- Exception for transfers: a repeat returns the transfer's current state, not the first response, so a transfer first answered as PENDING
  shows COMPLETED or REJECTED once it is finished (`send-transfer.md` Q9). A REJECTED transfer uses up its key (Q8). A repeated reversal
  shows the transfer as it is now too, or its refusal again (`reverse-transfer.md` Rule 5 and Q5).

| Status | When |
|---|---|
| 200 / 201 | query / create |
| 202 | transfer still PENDING, or a repeat of one that is still REQUESTED (`send-transfer.md` Q17); or a reversal that the ledger has not answered for, while the transfer is still COMPLETED (`reverse-transfer.md` Rule 6) |
| 400 | validation |
| 401 | not signed in: no token, or an invalid one |
| 403 | missing scope |
| 404 | not found |
| 409 | state conflict |
| 422 | business rejection |
| 503 | the token cannot be checked, because the identity provider is down (`sign-in.md` Q10); or a new transfer's accounts cannot be checked, because the ledger is down or cannot name its fee accounts (`send-transfer.md` Q13) |

- 404 is for the resource in the path. An account named in a request body is data: within a booking or a transfer, an unknown one is 422
  `ACCOUNT_NOT_FOUND`, a business rejection like a closed account, because a caller could mistake a 404 for a wrong URL
  (`book-journal-entry.md` Q18, `send-transfer.md` Q14). In a transfer, a sender's account that is not the caller's own looks the same.
- A REJECTED transfer is 422 with the code of its reason, plus `transferId` in the problem body (`send-transfer.md` Q14).
  That is the answer to sending it. Looking it up is 200 with the state REJECTED and the same code as `rejectionReason` (Q18).
- A reversal that the ledger refused is 422 with the code of the refusal, or 409 `TRANSFER_NOT_REVERSIBLE` if the ledger knows no booking.
  The look-up shows it to an officer as REFUSED, with the ledger's own code as `refusalReason` (`reverse-transfer.md` Rule 4).

- Errors are RFC 9457 `ProblemDetail` (`application/problem+json`) plus `code` and `traceId`. Codes: `VALIDATION_FAILED`, `UNAUTHENTICATED`,
  `MISSING_PERMISSION`, `ACCOUNT_NOT_FOUND`, `ACCOUNT_LIMIT_REACHED`, `ACCOUNT_CLOSED`, `ACCOUNT_NOT_EMPTY`, `CURRENCY_MISMATCH`, `INSUFFICIENT_FUNDS`,
  `IDEMPOTENCY_KEY_REUSED`, `ENTRY_NOT_FOUND`, `TRANSFER_NOT_FOUND`, `TRANSFER_NOT_REVERSIBLE`,
  `TEMPORARILY_UNAVAILABLE`.
- Domain exceptions are mapped to HTTP here and nowhere else. Never swallow an exception or leak infrastructure details.
- `docs/api/<service>.yaml` (OpenAPI) describes only what the code implements, plus a "Not built yet" list. Update it in the same change
  whenever an endpoint, field, status code or error body changes.

## Security

JWT resource server with scopes `accounts:read`, `accounts:write`, `transfers:read`, `transfers:write`, `ledger:book`, `ledger:admin`. A
customer sees and moves only their own money. Reversing a transfer needs `ledger:admin` at `transfers-service`, which then reverses the
booking at `ledger-service` with its own identity and `ledger:book` (`reverse-journal-entry.md` Q10). Looking up a single transfer that is
not the caller's own needs `ledger:admin` too, never `transfers:read` (`reverse-transfer.md` Q1). Services forward the user's JWT, with
two exceptions, both made with the calling service's own identity and the `ledger:book` scope, on `/internal/**` only: a booking, because
the recovery job retries it without a user (`book-journal-entry.md` Q11), and the lookup of a customer's account, because a sender's token
cannot read the receiver's account (`open-account.md` Q11). The caller still checks that the customer owns the account they send
from. Funding from SETTLEMENT needs `ledger:admin` (Q12). A sign-in with `ledger:admin` and any customer scope, or `ledger:book`, may do
nothing as an officer: it is misconfigured (`sign-in.md` Q14, `book-journal-entry.md` Q17).

The gateway and every service each check that a token is genuine, current and ours (its `aud` names `ledger-payments`), with no extra time
once it has expired (`sign-in.md` Q15); only the service checks scopes and the owner (Q6). A service's token names it by a fixed name such
as `transfers-service`, never by a generated id: that name is part of the key that stops a double booking (Q4).

A service waits at most 1.5 seconds for the identity provider's keys (`identity-provider` in `application.yaml`). Then it goes on with the
last keys it got, however old (`IdentityProviderKeysClient`, `sign-in.md` Rule 7). It answers 503 only if it never got any, or if the token
is signed with a key that is not among them, because nobody knows then whether the token is good (Q10). The wait must stay below the
gateway's 2 seconds for a service, or the caller gets the gateway's own error instead.

Tests: `@WebMvcTest` for one controller. See `test-rules.md`.

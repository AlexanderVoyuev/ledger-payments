---
paths:
  - "frontend/**"
---

# Front-end

A thin React 19 client (TypeScript, Vite, React Router, Vitest) with three screens: accounts list, account balance with posting history, and
send a transfer. Any other UI waits until the MVP is done.

- Call only the public API under `/api/v1`, through the gateway. In development Vite proxies `/api`, so no CORS configuration.
- No business rules: show the fee, balance and state the API returns. Never compute them.
- Amounts stay integer minor units. Format them for display only, and never do float arithmetic on them.
- Reuse the same `Idempotency-Key` when the user retries the same transfer. A new transfer gets a new key.
- Show PENDING as its own state, not as an error.
- React Router, `fetch` and controlled inputs are enough. A data-fetching or form library needs a reason first (ADR 2).

Checks, from `frontend/`: `npx prettier --check .`, `npm test -- --run`, `npm run build`.

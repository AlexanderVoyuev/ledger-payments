# Frontend

React UI for ledger-payments: accounts, balances and posting history, and sending a transfer.

```sh
npm ci
npm run dev      # http://localhost:5173, proxies /api to the gateway on :8080
npm test         # Vitest unit tests
npm run build    # type check and production build into dist/
```

Start the backend first (`docker compose up --build` in the repository root).

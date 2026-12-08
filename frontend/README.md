# Frontend

Angular UI for ledger-payments: accounts, balances and posting history, and sending a transfer.

```sh
npm ci
npm start        # http://localhost:4200, proxies /api to the backend on :8080
npm test         # Vitest unit tests
npm run build    # production build into dist/
```

Start the backend first (`./gradlew bootRun` in `../backend`).

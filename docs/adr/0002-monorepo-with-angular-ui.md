# 2. Monorepo with a thin Angular UI

- Status: accepted
- Date: 2026-12-08

## Context

The discovery left a web UI out of scope and planned Swagger UI plus a demo script instead. A small UI
makes the demo easier to follow for reviewers who will not call an API by hand, as long as it does not
take time from the ledger's correctness work.

## Options

1. **No UI**: Swagger UI and a demo script only.
2. **Separate frontend repository**: independent history and CI, but two clones for a reviewer, and API
   changes land in two places.
3. **Monorepo**: `backend/` and `frontend/` in one repository, each with its own toolchain and CI workflow.

Frontend framework: Angular, chosen over React and Vue for its built-in router, forms and HTTP client,
which keep the dependency list short, and because it is common in banking teams.

## Decision

Option 3, with an Angular UI limited to the MVP: accounts list, account balance and posting history, and
a form to send a transfer.

## Consequences

- One clone and one pull request for a change that touches the API and the UI.
- The two builds stay independent: Gradle never runs npm, and each CI workflow runs only when its folder
  changes.
- In development the Angular dev server proxies `/api` to the backend, so the backend needs no CORS
  configuration. A production build would be served behind the same origin.
- The UI needs a way to get a JWT once Spring Security arrives in week 2 (open: Keycloak in Docker Compose,
  or a development token issuer).
- The UI adds time to the two-week plan; if the schedule slips, UI polish goes before any test.

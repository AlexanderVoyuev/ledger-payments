# 2. Monorepo with a thin React UI

- Status: accepted
- Date: 2026-12-15

## Context

The discovery left a web UI out of scope and planned Swagger UI plus a demo script instead. A small UI
makes the demo easier to follow for reviewers who will not call an API by hand, as long as it does not
take time from the ledger's correctness work.

## Options

Repository:

1. **No UI**: Swagger UI and a demo script only.
2. **Separate frontend repository**: independent history and CI, but two clones for a reviewer, and API
   changes land in two places.
3. **Monorepo**: `backend/` and `frontend/` in one repository, each with its own toolchain and CI workflow.

Frontend:

1. **React with Vite**: a client-side app; routing comes from a library.
2. **React with Next.js**: adds a Node server that a thin client of an existing API does not need.

## Decision

A monorepo with a React UI: TypeScript, Vite, React Router, and Vitest with Testing Library. The UI is limited to
the MVP: accounts list, account balance and posting history, and a form to send a transfer.

## Consequences

- One clone and one pull request for a change that touches the API and the UI.
- The two builds stay independent: Gradle never runs npm, and each CI workflow runs only when its folder
  changes.
- React brings no router, forms or HTTP client. React Router covers routing; `fetch` and controlled inputs are
  enough for three screens. A data-fetching or form library needs a reason first.
- In development the Vite dev server proxies `/api` to the gateway, so the backend needs no CORS configuration. A
  production build would be served behind the same origin.
- The UI needs a way to get a JWT once the gateway validates tokens in week 2. Settled on 2026-12-26: Keycloak in
  Docker Compose, not a development token issuer (`sign-in.md` Q1).
- The UI adds time to the two-week plan; if the schedule slips, UI polish goes before any test.

---
description: Write a failing acceptance test for the next spec rule
argument-hint: "<Rule N> @docs/specs/<feature>.md"
---

Write a failing acceptance test for: $ARGUMENTS

Read CLAUDE.md and `.claude/rules/test-rules.md`. Re-read the spec file: it is the contract.
If the rule still has an unresolved question, STOP and ask.

## Structure

- One class per spec: `<Feature>IT` in `backend/<service>/src/test/java/io/github/alexandervoyuev/ledgerpayments/<service>/acceptance/`,
  with a Javadoc naming the spec file. Add to it if it exists.
- The rule is a `@Nested` class: `@DisplayName("Rule N: <rule text>")`.
- Each example is one `@Test`: `@DisplayName("The one where ...")`, copied word for word from the spec.
- A spec table is one `@ParameterizedTest` with a `@CsvSource` text block.

## How to test

- One rule only, the one in the arguments. Do NOT invent examples beyond the spec.
- Go through the REST API with MockMvc, for setup too. NEVER call services or repositories directly.
- Wire the full stack on real PostgreSQL: controller → use case → domain → persistence. No mocks; WireMock stands in for another service.
- Every test opens its own accounts and uses its own client id and `Idempotency-Key`, because nothing rolls back.
- Assert exact values from the spec in minor units (50.00 EUR is `5000L`), every posting of an entry, and for an error both the status and the
  problem `code`.
- For a rejection, also assert that nothing was booked: the balances are unchanged.
- Do NOT write production code.

## When you're done

Run only this class, from `backend/`: `./gradlew :<service>:test --tests '*<Feature>IT'`.
Confirm it fails for the RIGHT reason:

- The endpoint is missing → 404 (good)
- The endpoint exists but this rule does not → wrong status, code or amount (good)
- Compilation error, container or context failure → the test is broken, fix the test setup
- The test passes → something is wrong, investigate

Report: which rule you tested, how many examples, and the failure reason.

STOP. Do not proceed to implementation.

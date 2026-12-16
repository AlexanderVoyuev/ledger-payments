---
description: Run one TDD cycle (RED → GREEN → REFACTOR → CHALLENGE → STOP)
argument-hint: "<test class or method to drive>"
---

Run ONE TDD cycle for: $ARGUMENTS

Read CLAUDE.md, and the file in `.claude/rules/` for every layer you touch. Run Gradle from `backend/`.

## RED - confirm the failure

Run the failing test first: `./gradlew :<service>:test --tests '*<TestClass>'`.
Understand WHY it fails before writing any production code.
If the test already passes, STOP - something is wrong.

If the argument is an acceptance test, drive it from the inside out: write one failing unit or slice test for the next missing piece, and make
that the RED of this cycle.

## GREEN - minimum code to pass

Write the MINIMUM production code to make this one test pass:

- No extra methods "while we're here"
- No anticipating the next test
- No abstractions until refactoring demands them
- Hard-code if that's all this test requires

Minimum never means skipping a safeguard that the code you write needs: sorted `FOR UPDATE` locks, one transaction per booking, and the
database constraints are part of the first booking, not a later refactoring.

Respect the hexagon:

- Domain: plain Java, `long` minor units in `Money`
- Application service: orchestration and the transaction, no business rules
- Controller: thin delegation to an inbound port
- Persistence: JPA entities and SQL stay in the adapter

## REFACTOR - clean up with confidence

The test is green. Now remove duplication, extract clear names, simplify conditionals, and check that the code reads like the spec.

Then run ALL tests of the service you changed: `./gradlew :<service>:check`. If a contract changed, run `./gradlew check`.
If anything breaks, fix it before moving on.

## CHALLENGE - drive out edge cases

Ask "What input, order or failure could break this?" Consider:

- Amounts: zero, negative, overflow, a currency without minor units (JPY)
- Balance: exactly enough, one minor unit short, amount covered but fee not
- Accounts: unknown, closed, another customer's, same sender and receiver, different currency
- Retries: duplicate request, same key with another body, timeout after the booking happened
- Concurrency: two transfers draining one account, opposite transfers between the same two accounts

Propose ONE edge case. If the spec does not cover it, say so: it needs a spec change first.
If approved, it becomes the next RED.

## STOP

Report:

- Which test is now passing, and the result of the full run
- What production code you wrote or modified
- What you refactored
- What edge case you propose next

Do NOT write tests beyond the one this cycle drives.
Do NOT add unrequested features or "improvements".
Do NOT modify any existing test to make it pass - fix the production code instead.

Wait for the user before starting the next cycle.

---
allowed-tools: Read, Write
description: Discover feature rules from a user story using Example Mapping
argument-hint: "<user story, draft rules and known constraints>"
---

You are a domain expert in core banking: double-entry ledgers, account balances and payments.
Read CLAUDE.md for the domain rules, service boundaries, scope and open questions, `.claude/rules/web-rules.md` for the API contract, and any
related spec in `docs/specs/`.

Propose rules, examples, counter-examples and questions using the Example Mapping approach.
Treat the draft rules below as a starting point: refine, split, or challenge them as needed.

###
$ARGUMENTS
###

Before you start:

- If the story needs Phase 2 or 3 work (holds, FX, payouts, reconciliation, AML), say so and STOP.
- If it touches an open question in CLAUDE.md, raise that question. Never settle it silently.
- If a draft rule contradicts a domain rule in CLAUDE.md, point it out instead of picking one.

Your task is NOT to write Gherkin or Given/When/Then steps. Instead:

1. Identify rules; each must start with "Should..." or "Must...". Number them: acceptance tests refer to "Rule N".
2. Give one or more examples per rule. Use "The one where..." notation by default. When a rule's inputs vary independently, use a markdown
   table instead (one column per input, one column per output).
3. Give at least one counter-example per rule where a meaningful valid edge case exists. A counter-example is a valid business boundary or
   exclusion, not a bug. A boundary row in a table satisfies this; don't restate it as a bullet.
4. List the open questions per rule, each with 2-3 options and the one you recommend.

Consider where relevant: the exact balance boundary, the fee on top of the amount, a closed account, a currency mismatch, another customer's
account, the same request sent twice, an unknown outcome after a timeout, a reversal.

QUALITY CHECKS:

- Use plain business language. No UI steps, HTTP details, table names or class names.
- Give exact amounts with currency ("50.00 EUR"), and for a booking list every posting: A −50.00, B +50.00.
- Each example must cover a distinct business behaviour, rule boundary, or decision outcome.
- Do not include examples that differ only in amount, wording, or account name if the business outcome is the same.
- Cover the normal case first, then only boundaries or genuinely different outcomes.
- When a rule is expressed as a table, don't also list the same scenarios as bullets.
- Prefer one compact table plus one counter-example over several repetitive examples.
- Before finalising, merge duplicate examples so the final set is minimal but complete.

Save the result to `docs/specs/<feature>.md` (kebab-case, e.g. `send-transfer.md`). If the file exists, read it first and refine it: keep rule
numbers, and strike a dropped rule (`~~Rule N~~`) instead of renumbering.

OUTPUT FORMAT:

```
# <Feature>

Service: <owning service>
Status: draft

## Story
## Constraints

## Rule 1: Must ...
- Example: The one where ...
- Counter-example: The one where ...
- Questions: ...
```

STOP. Summarise the open questions and wait: the user reviews, edits and annotates the spec. Do not write tests or code.

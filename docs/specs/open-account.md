# Open Account

Service: ledger-service
Status: agreed (2026-12-16)

## Story

As a bank customer, I want to open an account in a chosen currency and see its balance, so that I have somewhere to hold and receive money.

## Constraints

- An account holds exactly one currency, and it never changes.
- Opening an account moves no money, so it creates no journal entry and no postings.
- Only a booking can change a balance.
- There are no holds in the MVP, so the available balance equals the ledger balance. Both are shown.
- A customer is identified by a permanent customer id, never by email, because an email can change.
- Out of scope, each its own story: registration and login by email, finding another customer, transfers to a default account, listing
  the customer's own accounts, raising a
  customer's account limit through a manager, changing the default account.
- Also out of scope: closing an account, posting history, putting the first money into an account (open question 2 in CLAUDE.md), and creating
  internal accounts (FEE, SETTLEMENT, FX, SUSPENSE).

## Rule 1: Must open an account in exactly one supported currency

| Requested currency | Outcome | Opening balance |
|---|---|---|
| EUR | opened | 0.00 EUR |
| USD | opened | 0.00 USD |
| GBP (real, but not supported) | refused, no account created | - |
| none | refused, no account created | - |

- Decided (Q1): EUR and USD.
- Note for the transfer spec: the flat fee is defined only as 0.50 EUR, so a USD fee must be decided there.

## Rule 2: Must start open and with a zero balance

- Example: The one where Anna opens a EUR account, looks at it straight away, and sees it open with a balance of 0.00 EUR and no postings.
- Counter-example: The one where Anna already holds 100.00 EUR in another account. Her new EUR account still starts at 0.00 EUR, and the
  first account keeps its 100.00 EUR.
- Decided: two checks move to the booking story, because they need bookings and posting history: that a new account has no postings, and the
  whole counter-example. Until then, the acceptance test for this rule covers the open status and the 0.00 EUR balance.

## Rule 3: Must belong to the customer who opens it

- Example: The one where Anna opens an account and becomes its owner. The owner is taken from her verified identity, never from the request.
- Counter-example: The one where Anna already has a EUR account and opens a second one. Both exist, each with its own balance.
- Counter-example: The one where someone who is not signed in asks to open an account. It is refused, and no account is created.
- Counter-example: The one where someone asks to open an account with an invalid token: expired, or not signed by our identity provider.
  It is refused in the same way as someone who is not signed in, and no account is created.
- Counter-example: The one where someone asks to open an account with a token that is validly signed but carries no customer id. It is
  refused in the same way as someone who is not signed in, and no account is created.
- Counter-example: The one where someone asks to open an account with a token that is validly signed but whose customer id is not a UUID,
  such as "anna". It is refused in the same way as someone who is not signed in, and no account is created.
- Decided (Q3): customers register and sign in with their email through a ready-made identity provider (Keycloak, in Docker Compose). Our
  services never handle passwords: they check the signed token and read the customer id from it. Keycloak and registration are a separate
  story; until then `ledger-service` checks locally signed test tokens.
- Note from `close-account.md` (Q9, 2026-12-20): opening needs the permission to change accounts. A read-only sign-in is refused as
  "missing permission", and no account is created.

## Rule 4: Must show an account and its balance only to its owner

| Who asks | Account | Outcome |
|---|---|---|
| Anna | her own | shown: currency, status, balance |
| John | Anna's | "account not found" |
| John | does not exist | "account not found", the same answer as above |

- Decided (Q4): another customer's account is "not found", so account ids cannot be probed. Finding a customer by name or email is a separate
  story, and must never show their accounts or balances.
- Decided (Q5): a list of the customer's own accounts is the next story.
- Note from `sign-in.md` (Q7, 2026-12-26): reading an account needs the permission to read accounts. A sign-in without it is refused as
  "missing permission".
- Note (2026-12-28): a trusted service may read any customer's account on the internal network (Rule 8). Among customers, this rule stays as
  it is.

## Rule 5: Must open at most one account per request key and customer

The request key is the idempotency key: a unique value the client creates for one intended action and sends again on every retry.

Anna first sent key K1 to open a EUR account, and account A1 was opened.

| Next request | Outcome |
|---|---|
| Anna, K1, EUR (a retry, for example after a lost response) | first response again, marked as a repeat; still only A1 |
| Anna, K1, USD | refused: key already used for another request |
| Anna, K1, EUR, exactly 24 hours later | second account opened; the key is forgotten at 24 hours |
| Anna, K1, EUR, more than 24 hours later | second account opened; the key is no longer remembered |
| Anna, K2, EUR | second account opened |
| John, K1, EUR | account opened for John; keys are separate per customer |
| Anna, no key, EUR | refused, no account created |
| Anna, a blank key (empty or only spaces), EUR | refused in the same way as no key, no account created |
| Anna, a new key of 255 characters, EUR | account opened; 255 is the longest key allowed |
| Anna, a new key of 256 characters, EUR | refused in the same way as no key, no account created |

- Example: The one where Anna's first request and its retry arrive at the same moment. One account is opened, and both get the same answer.
- Counter-example: The one where Anna sends K3 for GBP and is refused, then sends K3 for EUR. The account is opened, because an invalid
  request does not use up its key.
- Decided (Q6): a refused request does not use up its key.
- Decided (Q7): a key is remembered for 24 hours. It is forgotten exactly 24 hours after the request that used it, so a request that
  arrives exactly 24 hours later is a new request.
- Decided (Q8): `ledger-service` keeps its own key store for account requests, saved in the same transaction as the account.

## Rule 6: Must not let a customer exceed their account limit

The default limit is 5 accounts per currency.

| Anna's open EUR accounts | Anna's open USD accounts | Request | Outcome |
|---|---|---|---|
| 4 | 0 | EUR | opened, the fifth |
| 5 | 0 | EUR | refused, no account created |
| 5 | 0 | USD | opened |

- Example: The one where Anna has 4 EUR accounts and sends two different requests for EUR at the same moment. One is opened and the other is
  refused.
- Counter-example: The one where Anna has 5 EUR accounts and retries the request that opened the fifth, with the same key. She gets the first
  response again, not a refusal.
- Decided (Q2, Q9): 5 accounts per currency.

## Rule 7: Must make a customer's first account in a currency their default for that currency

- Example: The one where Anna opens her first EUR account. It becomes her default EUR account, where money sent to her by name or email will
  arrive.
- Example: The one where Anna, who has a default EUR account, opens her first USD account. It becomes her default for USD, and the EUR default
  stays the same.
- Counter-example: The one where Anna opens a second EUR account. The first one stays the default.
- Decided (Q10): the default is chosen automatically, not by the customer.
- Decided: an account shows whether it is the customer's default in its currency as `isDefault`, in the response to opening it and
  to reading it.
- Note from `close-account.md` (2026-12-20): "first account in a currency" means the first *open* one. When the default closes, the open
  account in the currency opened earliest becomes the default (`close-account.md` Rule 6).

## Rule 8: Must show a customer's account to a trusted service

Added on 2026-12-28 for `send-transfer.md`: before `transfers-service` stores a transfer, it checks that the sender's account is Anna's and
that the receiver's is a customer's. Rule 4 shows an account only to its owner, so it cannot answer for John's account.

| Who asks | Account | Outcome |
|---|---|---|
| `transfers-service` | Anna's open EUR account, holding 100.00 EUR | shown: owner Anna, EUR, open, available 100.00 EUR |
| `transfers-service` | John's closed USD account | shown: owner John, USD, closed, available 0.00 USD |
| `transfers-service` | a bank account, such as a fee or settlement account | "account not found" |
| `transfers-service` | does not exist | "account not found", the same answer as above |
| Anna, with her own sign-in | her own account | refused: "missing permission" |
| someone not signed in | Anna's account | refused as not signed in |

- Decided (Q11, 2026-12-28): `ledger-service` answers this on the internal network only, to a service that signs in as itself with the
  permission to book, as for booking (`book-journal-entry.md` Q11). This is a second exception to "services forward the user's sign-in":
  Anna's sign-in cannot read John's account. The calling service must not pass the owner, status or balance on to a customer who does not
  own the account. Rejected: a public lookup of another customer's account, which would break Rule 4.
- Decided (Q12, 2026-12-28): it is separate from the internal read of the bank's own accounts, which never shows a customer's account. A
  caller then cannot take a fee account for a customer's.
- The answer is what was true when it was read, and holds nothing. The booking checks status, currency and balance again under its locks.

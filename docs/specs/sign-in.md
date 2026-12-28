# Sign In

Service: api-gateway (with the identity provider, and the permission checks of `ledger-service`)
Status: agreed (2026-12-26)

## Story

As a bank customer, I want to sign in with my email and stay signed in while I use the bank, so that I can reach my own accounts and
nobody else can.

## Constraints

- The identity provider knows emails and passwords and issues signed tokens. Our services check a token and never see a password
  (`open-account.md` Q3).
- There are three kinds of identity: a customer, a bank officer, and a service that signs in as itself. A service books with its own
  identity, never the customer's (`book-journal-entry.md` Q11), and no identity is both a service and an officer (its Q17).
- Services forward the customer's sign-in to each other, except for a booking (`web-rules.md`).
- The gateway never routes internal commands, whoever asks. Signing in does not change that.
- `ledger-service` checks tokens already, against test tokens. What a caller is told for "not signed in" and "missing permission" is agreed
  and does not change.
- Signing in moves no money. It needs no Phase 2 or 3 work.
- Out of scope, each its own story: rate limits, request ids and tracing in the gateway, finding a customer by email, deleting a customer,
  signing in with a second factor, locking an account after wrong passwords, and the sign-in screens of the UI.
- Open questions in CLAUDE.md: this story touches none of them. It settles the one that ADR 2 leaves open, where the UI's token comes from
  (Q1).
- Notes from earlier specs that this story picks up: opening an account needs the permission to change accounts (`open-account.md` Rule 3,
  from `close-account.md` Q9). It is Rule 5 here.

## Rule 1: Must let a customer register and sign in with an email, without our services seeing the password

- Example: The one where Anna registers with anna@example.com and a password, signs in, and opens her first EUR account at 0.00 EUR.
- Example: The one where Anna gives a wrong password, or an email nobody registered. Both get the same answer, so signing in tells nobody
  who is a customer.
- Example: The one where Anna chooses a password of 11 characters. It is refused and she is not registered. With one of 12 characters she
  is.
- Counter-example: The one where someone registers and hopes to become a bank officer. Registering only ever makes a customer; an officer
  is set up by the bank.
- Decided (Q1, 2026-12-26): tokens come from Keycloak in Docker Compose, as `open-account.md` Q3 said; ADR 2 still called it open.
  Registration, passwords and key changes are ready-made, at the price of one more container and its setup. Rejected: a small token issuer
  of our own for development, which is security code that no bank would run.
- Decided (Q2, 2026-12-26): anyone can register, without confirming the email. Nothing in the MVP uses the email to find a customer; the
  story that sends money by email must ask for confirmation first. Rejected: confirming it now, which needs a mail server in Docker
  Compose, and only prepared demo customers, which takes back "customers register" from `open-account.md` Q3.
- Decided (Q3, 2026-12-26): Anna types her password on the identity provider's own page, which then returns her to the bank. Rejected: a
  form of our UI that passes it on, because our code would then handle passwords, against `open-account.md` Q3.
- Decided (Q11, 2026-12-26): registering with an email that is already registered is refused, and the page says so. That tells anyone who
  tries whether an email belongs to a customer: a known limit of the MVP. The story that confirms emails (Q2) must close it, by giving the
  same answer for every email and sending the rest by mail. Rejected: hiding it now, which needs that mail.
- Decided (Q12, 2026-12-26): a password has at least 12 characters, and any characters will do. Wrong passwords do not lock an account in
  the MVP, so length is what protects it. Rejected: no rule, which accepts "1", and a shorter password that must mix digits and symbols,
  which people answer with "Password1!".

## Rule 2: Must know each customer, bank officer and service by an id that never changes

The ledger keeps these ids: an account belongs to a customer id, and a booking is unique by the id of the service or bank officer that asked
for it, the id of their request (for a service, the transfer) and the kind of booking (`book-journal-entry.md` Q9).

| What changes | Outcome |
|---|---|
| Anna changes her email | the same customer; she still sees her account with 100.00 EUR |
| Anna changes her password | the same customer |
| `transfers-service` gets a new password of its own | the same service; T1 sent again gets the booking it already has |
| the identity provider is set up again from nothing | `transfers-service` is still the same service; T1 sent again gets the booking it already has |
| the same, and a bank officer sends Anna's first money again | still the same officer; it gets the booking it already has, and Anna has 100.00 EUR, not 200.00 EUR |

- T1 is Anna −50.50, John +50.00, FEE +0.50. If the service's id changed, the ledger would take a retry of T1 for a new booking, and Anna
  would pay twice.
- Counter-example: The one where Anna gives up anna@example.com and someone else registers with it. That is a new customer, who sees none
  of Anna's accounts.
- Decided (Q4, 2026-12-26): the ledger knows a service by its fixed name, `transfers-service`, which the setup of the identity provider
  puts into the token. It is readable in the journal and the same in every environment. Keycloak by default gives a service a generated id
  instead, which is new after each fresh setup. Rejected: that generated id, fixed in the setup file, where one lost line allows a double
  booking.
- Decided (Q5, 2026-12-26): a local identity provider keeps its data across normal restarts. When it is set up again from nothing, the
  prepared demo customers keep their fixed ids; those who registered themselves are lost, and their accounts stay without an owner who can
  sign in. The demo customers are anna.demo@example.com and john.demo@example.com, and the demo bank officer is officer.demo@example.com
  (added 2026-12-27, with a fixed id as well), all with a password for local use only. Rejected: keeping nothing across restarts, because
  Anna would lose her accounts whenever Docker Compose is recreated.

## Rule 3: Must stop a request without a valid sign-in at the gateway

| Token of the request | Outcome |
|---|---|
| Anna's, valid | passed on to the service |
| none | refused as not signed in; no service is asked |
| expired | refused as not signed in; no service is asked |
| changed after it was signed, or signed by someone else | refused as not signed in; no service is asked |
| signed by our identity provider, but meant for another application | refused as not signed in; no service is asked |

- The refusal looks the same as the one from `ledger-service`, and does not say which check failed.
- Example: The one where the identity provider starts to sign with a new key. Anna's new token is accepted, and nobody restarts anything.
- Example: The one where a token meant for another application reaches `ledger-service` directly, past the gateway. It is refused as not
  signed in there too.
- Counter-example: The one where the operator asks the gateway whether it is running. It answers without a sign-in, and tells nothing about
  customers.
- Counter-example: The one where someone asks the gateway for an internal command, with or without a valid sign-in. There is no such
  address.
- Decided (Q6, 2026-12-26): the gateway checks that the token is genuine, current and ours. Each service checks that again, and also the
  permission and the owner, so a request that gets past the gateway still meets a closed door. The design doc called the gateway "one place
  for JWT checks"; this spec replaces that. Rejected: only the gateway checks, because anyone inside the network could then act as Anna and
  existing checks would be removed, and permission checks in the gateway, because each rule would then live in two places.
- Decided (Q13, 2026-12-26): when the bank withdraws a signing key, for example because it was stolen, the gateway and the services may
  still accept tokens signed with it for a while, because they remember the identity provider's keys. A known limit of the MVP: to end it at
  once, the operator restarts them. Rejected: asking the identity provider for its keys on every request, which breaks Rule 7.

## Rule 4: Must decide who is asking from the sign-in alone

- Example: The one where Anna asks for her account through the gateway. `ledger-service` gets her own sign-in, unchanged, and shows
  100.00 EUR.
- Counter-example: The one where John is signed in and adds Anna's customer id to his request. It is ignored: he is John, and Anna's account
  is "account not found".
- No question here: `open-account.md` Rules 3 and 4 decided this for the ledger, and the gateway follows.

## Rule 5: Must give each kind of identity only its own permissions

| Identity | May |
|---|---|
| customer | read and change their own accounts, read and send their own transfers |
| bank officer | book the first money, ask for a reversal, and look up a single transfer (`reverse-transfer.md` Q1, 2026-12-28) |
| `transfers-service` | book and reverse in the ledger |

| Who asks | For what | Outcome |
|---|---|---|
| Anna | to open an account | opened |
| Anna, signed in with read-only permission | to open an account | refused: "missing permission"; no account is created |
| a bank officer | to open an account | refused: "missing permission"; no account is created |
| `transfers-service`, as itself | to open an account | refused; no account is created |
| Anna | to book in the ledger, from inside the network | refused: "missing permission"; nothing booked |

- Example: The one where the bank gives Anna's own sign-in the officer's role by mistake. She cannot put the first money on her account:
  refused as "missing permission", and nothing is booked. She still sees her account.
- Counter-example: The one where a bank officer is also a customer. They have two sign-ins, and see their own account only with the
  customer's.
- Decided (Q7, 2026-12-26): reading an account and its balance needs the permission to read accounts, as the posting history does
  (`posting-history.md` Rule 3). Rejected: showing the balance to whoever is signed in, which makes the account and its history follow
  different rules.
- Decided (Q8, 2026-12-26): the MVP offers no read-only sign-in: every customer sign-in has all four permissions of a customer. The checks
  stay, and the tests keep covering them. Rejected: letting Anna choose one, for example for a statement viewer, because no MVP screen
  needs it.
- Decided (Q14, 2026-12-27): a sign-in with the officer's permission and any permission of a customer is misconfigured, and does nothing as
  an officer. What it may do as a customer stays, because that touches only their own money. It follows `book-journal-entry.md` Q17, where a
  sign-in is never both a service and an officer. Asking for a reversal must follow it too, once `transfers-service` is built. Rejected:
  trusting the setup alone, where one wrong click lets a customer put money on their own account, and refusing the sign-in everywhere, which
  locks a customer out of their account because of the bank's mistake.

## Rule 6: Must end a sign-in after a limited time

The times are those of Q9.

| When | Outcome |
|---|---|
| Anna uses the bank for 20 minutes without a break | she stays signed in, and never types her password again |
| Anna does nothing for 29 minutes, then goes on | she is still signed in |
| Anna does nothing for 31 minutes, then goes on | she must sign in again |
| Anna has been signed in for more than 10 hours, whatever she did | she must sign in again |
| Anna signs out | she must sign in again; no new token is issued |

- Example: The one where someone copied Anna's refresh token too, which the UI renews her sign-in with. It works only once: whoever uses it
  second, Anna or the thief, is refused, and neither of them gets a new token any more. Anna's browser is let in again without a password,
  and what was copied stays worthless.
- Example: The one where Anna changes her password because someone else knows it and is signed in with it. They must sign in again, and the
  old password no longer lets them in. Anna stays signed in where she changed it.
- Counter-example: The one where someone copied Anna's token before she signed out. It works until it expires, at most 5 minutes later,
  because services check a token without asking the identity provider.
- Counter-example: The one where Anna sends 50.00 EUR, the transfer is PENDING, and she signs out. It is finished all the same: Anna
  −50.50, John +50.00, FEE +0.50 (`book-journal-entry.md` Rule 6).
- Decided (Q9, 2026-12-26): a token lasts 5 minutes and is renewed in the background; the sign-in ends after 30 minutes without use, or 10
  hours in all. Rejected: a token for 1 hour without renewal, where a copied token works for up to an hour and Anna is interrupted every
  hour, and asking the identity provider about every token, which ends a sign-in at once but breaks Rule 7.
- Decided (Q15, 2026-12-27): the gateway and every service refuse a token from the moment it expires. Spring by default accepts it for 60
  seconds more, in case two clocks differ, so a copied token would work for 6 minutes. If a service's clock is a few seconds ahead of the
  identity provider's, tokens end that much earlier, which the renewal in the background covers. Rejected: keeping the 60 seconds and
  promising "at most 6 minutes".
- Decided (Q16, 2026-12-27): a refresh token works only once, and a second use ends what came from it, because nobody can tell who of the
  two is Anna. Otherwise a thief could renew for as long as Anna stays signed in, up to 10 hours. The price: the UI must not use the same
  one twice at once. Two tabs that each signed in do not disturb each other. A known limit: the identity provider counts in whole seconds,
  so a refresh token issued in the very second in which Anna is let in again may still work. Rejected: letting it work again and again,
  which is Keycloak's default, and refusing only the second use, where a thief who is faster than Anna keeps her sign-in.
- Decided (Q17, 2026-12-27): a new password always ends every other sign-in of the customer, and the page says so. A token that was already
  issued works until it expires, at most 5 minutes, as after signing out. Rejected: letting Anna choose, as Keycloak's own page does with a
  box that is empty by default. Whoever overlooks it changes the password and still has the other person in their account for up to 10
  hours.

## Rule 7: Must keep working for signed-in customers while the identity provider is down

| Identity provider is down, and ... | Outcome |
|---|---|
| Anna wants to sign in | not possible until it is back |
| Anna is signed in, and her token is still valid | served as usual |
| Anna's token expires | she must wait until it is back |
| the gateway or a service restarts and cannot check any token | it starts; Anna is told to try again later (Q10), and is served once the identity provider is back |

- Example: The one where Anna sends 50.00 EUR, her accounts are checked, and then `transfers-service` cannot renew its own sign-in to ask for
  the booking. The transfer is PENDING, not REJECTED. When the identity provider is back, the recovery job books it once: Anna −50.50,
  John +50.00, FEE +0.50.
- Example: The one where Anna sends 50.00 EUR while `transfers-service` cannot renew its own sign-in, so it cannot check the accounts either.
  She is told to try again later, and no transfer is created (changed on 2026-12-28 to follow `send-transfer.md` Q13; it was PENDING).
- Decided (Q10, 2026-12-26): when her token cannot be checked at all, Anna is told to try again later. She is signed in, and the problem is
  ours. `web-rules.md` has a new answer for it. Rejected: "not signed in", which would send her to a sign-in that is down as well.
- Decided (Q18, 2026-12-27): while the identity provider is down, the gateway and every service go on with the last keys they got, however
  old. An answer without keys, such as a maintenance page, counts as down. A token signed with a key that is not among the last ones cannot
  be checked, so Anna is told to try again later (Q10). This stretches the "for a while" of Q13: a withdrawn key may be accepted until the
  identity provider is back and for up to 5 minutes after, unless the operator restarts the gateway and the services. Rejected: forgetting
  the keys after 5 minutes, which is Spring's default and refuses Anna while her token is still valid, and a limit counted from the last
  keys, because after a quiet hour they are an hour old and her token is not.

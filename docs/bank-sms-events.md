# Bank SMS events: the reader contract

Every bank SMS becomes one **event**. `app.py` acts on events only, so it doesn't care which reader produced one:

| Reader | Reads | Figures |
|---|---|---|
| `bank_sms.parse()` | Wordings it knows exactly (CIB) | Recorded at once |
| A learned shape (`llm_reader.match_shape()`) | A wording the user confirmed before | Recorded at once |
| `llm_reader.read()` | Everything else, with a tiny model on this server (`deploy/llm/`), in the background | Checked against the text; the first of each shape waits for one tap |
| The user ("Record it" on the card) | Anything still unread | As above |

The model reads every message. On one that is already recorded it only adds `tags` and `category`; a different amount or direction is flagged on the card and never applied.

The fields are defined in `bank_sms.EVENT_FIELDS` and the kinds in `bank_sms.KINDS`. If this file and the code disagree, the code wins.

## Fields

| Field | Meaning |
|---|---|
| `kind` | One of the kinds below |
| `direction` | `debit` = money out (or more owed on a card), `credit` = money in (or less owed on a card), `none` = no money moved |
| `amount` | Number as written, with no sign |
| `currency` | ISO code, e.g. `EGP` |
| `digits` | Last digits of the card or account, as written (e.g. `1111`) |
| `merchant` | Shop or service, for card and debit card alerts |
| `counterparty` | Sender's name for money in, as written |
| `ref` | Bank reference, e.g. an InstaPay reference |
| `event_at` | `YYYY-MM-DD HH:MM`, or `YYYY-MM-DD` when there's no time; leave it out when the SMS has no date |
| `has_time` | `true` when the SMS gave a time |
| `bank_balance` | Account balance after it, when the SMS says |
| `card_available` | Card's available limit after it, when the SMS says |
| `detail` | Extra wording, e.g. `transfer to another account` |
| `tags` | List of `subscription`, `supplementary`, `cash`, `salary`, `fee`, `instalment`, `loan`. All but `subscription` come only from the message's own words |
| `category` | Spending category hint from the model (`llm_reader.CATEGORIES`), or empty |

`app.py` stores a few more keys beside these: `reader` (`rules`, `learned`, `llm`, `user`), `bank`, `shape`, `unsure` (two amounts, or a later payment), `undated`, `date_from_paste`, `short_digits` (under 3 digits, too few to name a card).

## Kinds

| Kind | Direction | What it is |
|---|---|---|
| `card_charge` | debit | Credit card purchase |
| `card_refund` | credit | Credit card refund |
| `card_payment` | credit | Payment toward a credit card |
| `debit_card` | debit | Debit card purchase |
| `debit_card_refund` | credit | Debit card refund |
| `instapay_out` / `instapay_in` | debit / credit | Instant transfer out / in |
| `account_debit` / `account_credit` | debit / credit | Other account transfer out / in |
| `ad` | none | Offer or marketing |
| `notice` | none | No money in it (e.g. an appointment reminder) |
| `unknown` | none | Money wording, but the reader can't tell what happened |

## Rules for a reader

- Leave out any field the SMS doesn't state.
- Copy figures; never work them out. Don't add fees, don't compute balances, don't guess a year or a time.
- Phones show dashed Arabic dates reversed (`26-12-14` on screen is `14-12-26` in the text). Read the logical text: DD-MM-YY or DD-MM-YYYY.
- When unsure, the kind is `unknown`. A wrong kind moves money, but an unknown one only waits for the user.
- One-time codes and passwords (`bank_sms.is_security_code()`) are dropped before anything is stored, logged or sent to a reader.

## What the model fills, and the checks

The model is asked for `kind, amount, digits, name, balance, category` only (`llm_reader.FIELDS`), in a grammar that allows nothing else. Code reads the currency, date, time and reference. `llm_reader.validate()` then refuses the whole answer unless:

- the amount is in the text as money, and isn't labelled a balance, limit or fee, or part of a card number, date or name;
- the balance is a number the text calls a balance or limit;
- the card number, name and reference are in the text;
- the wording says money moved (not declined, not due later), in that direction, on that kind of card.

An answer that fails leaves the message waiting. An offer or notice is never accepted for wording that says money moved. So text inside an SMS can't give the reader orders: the answer can only point at things in the message.

A **shape** is the message with its names, numbers, codes and months taken out, plus which number is the amount, the balance and the card. It is kept per bank (`sms_shapes`) when the user records a message the model or they read.

## Examples (made-up values)

```yaml
kind: card_charge
direction: debit
amount: 250.00
currency: EGP
digits: "1111"
merchant: SOME SHOP
event_at: 2026-12-11 23:44
has_time: true
card_available: 800.00
```

```yaml
kind: debit_card_refund
direction: credit
amount: 5.00
currency: EGP
digits: "5555"
merchant: SOME RIDE APP
bank_balance: 6005.00
```

```yaml
kind: instapay_in
direction: credit
amount: 2000.00
currency: EGP
digits: "4444"
counterparty: SAMY KARIM
ref: 4e5f6a7b
event_at: 2026-12-09 15:54
has_time: true
```

```yaml
kind: ad
direction: none
```

## What the app does with an event (summary)

- **Account:** found from `digits` (each account lists its numbers). An unknown number is linked when only one account fits the bank's own figures.
- **Card holders:** a number set to someone in Debts (e.g. a supplementary card) puts every charge on their debts, and refunds come off.
- **Applied right away:** anything older than the account's last balance check is recorded as already counted. Only account credits (they may be a paycheck), foreign currency, unknown numbers, undated pastes, new shapes and messages the user undid wait.
- **Held for one tap (`features/sms_guard.py`):** sender names can be faked, so a message a phone sends in waits when the bank's figure is over EGP 1,000 and over 10% from what is expected, when an amount over EGP 5,000 has no fitting figure and is over 3 times the largest of its kind in 180 days (with fewer than 5 to compare: more than the account holds), or when it is dated in the future. Smaller gaps are still taken over from the bank. Held ones that a later SMS explains record themselves. On by default, per database (`hold_unusual` on `/api/bank-sms/reader`). Pastes aren't checked.

## Sending messages

`POST /api/bank-sms/ingest` takes `{"text", "received_at"?, "sender"?}`. `sender` is the SMS sender's name (optional; older apps don't send it). It keeps banks' shapes apart. Without it the bank is worked out from the text. The answer's `status` can also be `discarded` (a one-time code).

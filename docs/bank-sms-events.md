# Bank SMS events: the reader contract

Every bank SMS becomes one **event**. `app.py` acts on events only, so it doesn't care which reader produced one. Today `bank_sms.parse()` reads CIB's formats with regular expressions. The next step is an LLM reader (a small PocketFlow flow) that handles any bank and returns the same event as YAML.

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

- Return one event per SMS, as YAML, with only the fields above. Leave out any field the SMS doesn't state.
- Copy figures; never work them out. Don't add fees, don't compute balances, don't guess a year or a time.
- Phones show dashed Arabic dates reversed (`26-12-14` on screen is `14-12-26` in the text). Read the logical text: DD-MM-YY or DD-MM-YYYY.
- When unsure, return `kind: unknown`. A wrong kind moves money, but an unknown one only waits for the user.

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
- **Applied right away:** anything older than the account's last balance check is recorded as already counted. Only account credits (they may be a paycheck), foreign currency, unknown numbers, undated pastes and messages the user undid wait.

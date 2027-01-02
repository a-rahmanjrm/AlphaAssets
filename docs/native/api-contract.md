# AlphaAssets server API

Reference for the native apps ([iOS prompt](ios-prompt.md), [Android prompt](android-prompt.md)). The shapes were
captured from the running server on 2026-12-24 at commit `2fa44ad` (section 22: 2026-12-25), with invented data. Fields the example data left
empty got their type from the code. If a real answer disagrees with this page, the server is right: fix this page.

Contents: [Reading the shapes](#1-reading-the-shapes) · [Every call](#2-every-call) ·
[Made for the apps](#3-made-for-the-apps) · [Shared shapes](#4-shared-shapes) · [Dashboard](#5-dashboard-moods-first-steps) ·
[Balances and paychecks](#6-balances-cash-and-paychecks) · [Accounts and cards](#7-accounts-banks-and-cards) ·
[Budget](#8-budget-categories-and-next-month) · [Debts](#9-debts-people) · [Installments](#10-installments) ·
[Donations](#11-donations) · [Life and goals](#12-life-savings-and-goals) · [Marriage](#13-marriage-planner) ·
[Spending](#14-spending-and-exchange-rates) · [Bank SMS](#15-bank-sms) · [Loans](#16-loans) ·
[Alerts](#17-alerts) · [Reports](#18-reports) · [Log](#19-log) · [Account](#20-account-people-and-databases) ·
[Files](#21-files) · [Currencies, savings accounts, certificates, banks](#22-currencies-savings-accounts-certificates-banks)

## 1. Reading the shapes

A field with no type is text. The rest:

| Written | Means |
|---|---|
| `n` | A decimal number: money, percent or ratio. Read it as a decimal (never a binary float) and round money to 2 places. A whole number may arrive as `100`, `100.0` or `99.99999999999`. |
| `i` | A whole number |
| `b` | `true` or `false` |
| `date` `month` `stamp` | `2026-12-24`, `2026-12`, `2026-12-24 10:42:00` (some stamps have no seconds). All in the server's local time, with no zone. |
| `[x]` | A list of x |
| `{*: x}` | An object used as a map: any keys, each value an x |
| `field?` | Sometimes left out |
| `x\|null`, `date\|""` | May be null; may be an empty text. **null means "not known"**: show a dash and say what is missing, never 0. |
| `Name` | A shared shape from section 4. `Name + {…}` has its fields and these. |

A few flags are whole numbers `0`/`1` instead of `true`/`false` (`is_checked`, `is_included`, `is_archived`,
`is_received`, `is_purchased`, `is_primary` in some answers). Accept both everywhere. Ignore fields you don't know.

## 2. Every call

**Send** `Authorization: Bearer <token>`, `X-Workspace: <database id>`, `Accept: application/json`, and for a body
`Content-Type: application/json`. For every change also `Idempotency-Key: <16 to 64 letters, digits, - or _>`: a new
one for each thing the person does, the same one for every retry of it. Leave it out for calls about the account,
signing in and keys (`/api/account/…`, `/api/users…`, `/api/invites…`, `/api/mobile/…`, `/api/bank-sms/token`): their
answers aren't kept, so a repeat runs again. Never send `Origin`, `Referer` or `Sec-Fetch-Site`: a change that seems
to come from another site is refused with 403.

**Language.** `X-Language: ar` or `es` has the sentences and labels in an answer said in Arabic or Spanish: errors, alerts,
reasons, `…_label`. Without it, or with a server from before 2026-12-25, they are English. Names people typed, categories,
`kind`, `status` and everything else the app works with stay as they are saved, so nothing has to be turned back. Amounts keep
the digits 0 to 9 and stay `EGP 1,250.00`. A sentence the server's dictionary doesn't know comes in English, never half in
each. Religious texts, the privacy policy and the terms are English until someone who knows them has checked a translation.
Answers in two languages have different `ETag`s.

**Answers** are JSON. Many changes answer only `{"ok": true}`; after any change that worked, reload what is on screen.
`X-Alerts-Unread` in the answer to a change is the new number for the alerts badge.

**Refusals** look like `{"ok": false, "error": "a sentence for the person", "code"?: "…"}`. Older calls leave out `ok`.

| Status | Means | What the app does |
|---|---|---|
| 400, 422 | The server refuses this input; `error` says why in plain words | Show `error` next to the form and keep what was typed |
| 401 | The token ended (31 days unused, 180 days at most, or signed out elsewhere, by a new password too) | Go to sign-in; keep the waiting changes for the same person |
| 401 `two_step` | Only from the sign-in call: the password is right, a code is needed, or the code was wrong | Ask for the code (section 3) |
| 403 | Not allowed, or the account isn't active (`code`: `pending`, `suspended`, …) | Show `error` |
| 404 | It isn't there any more. **On a delete that was sent twice this means it worked.** | Reload the list |
| 409 `no_workspace` | This database isn't yours or was deleted | Let the person choose another |
| 409 `terms` | New privacy policy or terms, or the ones shown aren't the newest | Show the texts from `welcome`, accept with `agree` (section 3), then try again |
| 409 `two_step_setup` | This account must use two-step sign-in and doesn't yet | Set it up in the app: `two-step/start` and `/confirm` (section 20), then try again |
| 413 | Too much data: 1 MB a call, 16 KB for sign-in and account calls, or the database reached 200 MB | Show `error` |
| 422 `key_reused` | A bug in the app: one key, two different changes | Report it; don't retry |
| 422 `outcome_unknown` | An earlier try stopped half-way and may have been saved | Ask the person to look at the list, then "Add again" or "It's there" |
| 429 | Too many sign-in tries | Show `error`, which says how long |
| 500 | A server error; `error` holds a reference number | Show it, keep the change waiting |
| 503 | Busy, or `still_saving` | Retry by itself with growing pauses |

**`ETag`.** Every answer to a GET with a token has one. Send it back as `If-None-Match`: 304 means that nothing changed.

Every answer to an `/api/` call is JSON, refusals too; only 304 and the files of section 21 aren't. **Anything else came
from something on the way** (Cloudflare, a hotel's Wi-Fi). Whatever its status, treat it like no answer at all.

**Limits.** Amounts are finite, up to 1,000,000,000, 2 places. Names 80 characters, descriptions 200, notes 500
(an installment's note 2,000), an account's name 40. Pay day 1 to 31, an installment's payment day 1 to 28,
a budget item's day 0 to 31 (0 = no day). An empty date means today.

## 3. Made for the apps

How they work inside, and what to keep when changing them: [server-part.md](server-part.md). The first five need no token.

**`GET /api/mobile/welcome`** shows that this is an AlphaAssets server, and what a new person needs:

```
{
  app: "AlphaAssets", contact, username_rules, password_rules, password_min: i, terms_version,
  privacy: [Block], terms: [Block]
}
Block = {kind: "heading"|"text"|"item", rtl: b, parts: [{text, bold: b}]}
```

The blocks are the web pages' own words, in order. `rtl` ones are Arabic. `contact` may be empty.

**`POST /api/mobile/signup`** `{username, password, terms, phone}` → `{ok, username, codes: [text × 8], whatsapp}`. `phone` is
required since 2026-12-27: with the country code, or as it is written in Egypt; 400 says how when it can't be read. `whatsapp`
is a link that opens WhatsApp at the owner with this person's code already written, so the owner sees that the number is theirs;
empty when the owner doesn't show a number. Older servers leave it out and ignore `phone`. `terms` is the
`terms_version` the person read and accepted; 409 `terms` when there is a newer one. The recovery codes are shown once.
The account then waits for approval: signing in answers 403 `pending` until someone approves it.

**`POST /api/mobile/forgot`** `{username, code, password}` → `{ok}`: a new password with a recovery code.
**`POST /api/mobile/reset`** `{link, password?}` → `{ok, username}`: the same with the link an admin made. Without
`password` it only says whose account it is for. 404: the link was used or is older than a day. Both sign out every
device and stop the keys that send bank SMS.

**`POST /api/mobile/login`** `{username, password, device_name, known?, code?}` → `{ok: b, token, known}`.

- Keep `known` for this person and server, also after signing out, and send it at the next sign-in. It shows that this
  device signed in before, so strangers who keep guessing the name can't hold it up.
- 401: wrong name or password. **401 with `code: "two_step"`:** the password was right, and this account uses two-step
  sign-in. Ask for the 6 numbers from the authenticator app, or one recovery code, and send everything again with it as
  `code`. Each code works once.
- 403 with `code` (`pending`, `suspended`), 429. `pending` also has `whatsapp`, as at sign-up.

**`POST /api/mobile/logout`** `{}` → `{ok: b}`

**`POST /api/mobile/agree`** `{terms}` → `{ok}`: accepts the `terms_version` that was shown. 409 `terms` when it isn't the
newest.

**`GET /api/mobile/start`** works without a database (`workspace` is null then):

```
{
  today: date, user: {id: i, username, role},
  phone: {phone, confirmed: b, findable: b, whatsapp, shown: b|null},
  workspace: {id: i, name, shared_by}|null, workspaces: [{id: i, name}],
  theme: {c1, c2, c3, ink, mode, ref}, look: Look|null, life_plan: b, marriage_plan: b,
  riba_view: b, riba_asked: b, language: "en"|"ar"|"es"|null, main_currency,
  nav: {pins: [text], groups: [{name, pages: [{key, path, label}]}]},
  recovery_codes_left: i, two_step: {on: b, must: b, everyone: b}
}
```

`shared_by` is the owner's name when someone else shared this database, else empty. `today` is the server's day: use it
for "today", not the phone's. `two_step.must`: this account has to use it (the owner's rule for everyone, or an admin on
a public server), so after turning it off the next call asks to set it up again. `theme` is the web pages' theme.
`riba_view`: this person sees bank interest as riba; `riba_asked: false` = never asked (section 22). `language` is their choice
for the web pages, null when they never chose. `main_currency` names every total. A server from before 2026-12-25 leaves these
four out: true, true, null and `EGP`. `phone` (since 2026-12-27; no field at all from an older server) is the person's own
number, `""` when they never gave one: ask for it then, before the first screen (`PUT /api/account/phone`, section 20). `shown`
is the owner's switch, null for everyone else.

**`PUT /api/mobile/look`** `Look` → `{ok, look: Look}`: the app's colors this person chose, for all their devices.
`Look = {set: "blue"|"green"|"mono"}` or `{set: "own", colors: [text × 2 or 3]}`: cards, buttons and, if they like, the
background, each `#rrggbb`. `null` in `start` means they haven't chosen yet: use `blue`.

**`GET /api/mobile/summary`** for widgets, tiles and watches. Send `If-None-Match` with the last `ETag`; 304 = nothing changed.

```
{
  as_of: stamp, workspace: {id: i, name}, free: n|null, to_confirm: i,
  bills: {left: n|null, count: i|null, done: i|null, next: [{name, amount: n, due: date|"", overdue: b, kind}]},
  enjoy: {state|null, today: n|null, pool: n|null, text|null},
  alerts: {unread: i, top: {id: i, level, title}|null}, theme: {c1, c2, c3, ink, mode, ref}
}
```

`to_confirm` above zero: bank messages wait, so `free` and everything in `enjoy` is null. Say "Hidden", never an old figure. `next` has at most three. `count` and `done` count budget items.

**Switches.** `POST /api/budget/{id}/check`, `/api/next-month/{id}/toggle` and
`/api/marriage/contributions/{id}/toggle` take `{"to": true}` or `{"to": false}`. Always send it, so that sending
twice changes nothing. Without `to` they flip.

**The iPhone's SMS key.** `POST /api/bank-sms/token {"device": "iphone"}` gives the iPhone app its own key next to the
old Shortcut's.

## 4. Shared shapes

```
Breakdown = {
  disc: n, have: {banks: [{amount: n, name}], cash: n, people_net: n, total: n},
  paycheck: {amount: n, count: i, date: date|""},
  to_pay: {
    budget: [{amount: n, category, items: [{amount: n, name}]}], budget_total: n,
    card_held: [{card, amount: n, statement_date: date, held_until: date}], card_owed: n, donation: n,
    installments: [{amount: n, name, on_card: b}], installments_total: n,
    loans: [{amount: n, id: i, name}], loans_total: n, total: n
  }
}

Position = {
  backup: n, backup_max: n, backup_min: n, invest_target: n, max_multiple: n, min_multiple: n,
  multiple: n, paycheck: n, ready_to_invest: b, savings: n, stage
}

StatementMonth = {amount: n, id: i, period: month, product}

CardState = {
  amount_on_hold: n, available: n, balance_key, bank_code: text|null, credit: n, credit_limit: n,
  cutoff_day: i, days_to_cutoff: i, held_installments_total: n, held_until: date, hold_months_count: i,
  id: i, installments_held: b, is_archived: i, is_primary: b, kind, last_verified: date|"",
  min_balance: n|null, name, next_cutoff: date, outstanding: n, product_type: text|null,
  raw_outstanding: n, sms_digits,
  statement_due: {installments: [StatementMonth], installments_total: n, spending: n, total: n},
  statement_estimate: n, statement_installments: [{amount: n, id: i, product}],
  statement_installments_total: n, statement_owed: n, statement_period: month, terms_json, warning
}

Installment = {
  amount_paid_advance: n, auto_bill_skip_period: month|"", card_id: i|null, card_name, end_date: date,
  fee_amount: n, first_statement_period: month|"", id: i, is_cc_installment: i,
  last_paid_month: month|"", monthly_amount: n, months: i, months_paid_advance: i, note, payment_day: i,
  plan_type, product, remaining_months: i, start_date: date, statement_paid_through: month|"", status,
  total_amount: n, billed_count?: i, billing_stage?, final_amount?: n, held_balance?: n,
  last_statement_period?: month, next_amount?: n, next_billing_date?: date, next_month_no?: i,
  statement_paid_on?: date|""
}

Alert = {
  created_at: stamp, href, id: i, level, read: b, resolved_at: stamp|"", snoozed_until: stamp|"", text,
  title
}

Message = {
  account_id: i|null, account_kind, account_name, amount: n|null, ask_whose: b, bank,
  bank_balance: n|null, bank_preview: BankPreview|null, card_available: n|null,
  card_preview: {included: b, verified: date|""}|null, category, check: SmsCheck|null, check_reading: b,
  choices: [{balance: b, text, value: n}], counterparty, currency, differs, digit_choices: [text],
  digits, direction, event_at: stamp, fx: SmsFx|null, holder: SmsHolder|null, id: i, kind, kind_label,
  name, older: b, pair: SmsPair|null, raw_text, reader, reader_state, reason, received_at: stamp,
  result: SmsResult, source, status, suggest_uid, tags: [text], title
}

LoanView = {
  account_id: i|null, annual_rate: n, apr: n|null, card_id: i|null, counted: n, due: n, due_date: date,
  due_day: i, ear: n|null, ends: month|null, fees_left: n|null, fees_paid: n, fixed: b, id: i,
  in_disc: b, interest_left: n|null, interest_paid: n, kind, kind_label, last_payment: LoanPayment|null,
  late_interest: b, lender, method, missed: [month], month_interest: n, monthly_fee: n, months: i,
  months_left: i|null, name, never_ends: b, note, opening_balance: n, owed: n, paid_months: i,
  paid_this_month: b, payment: n, payment_below_interest: b, payoff: n, principal: n, progress: n,
  riba: b, start_date: date, status, unexplained_extra: n, upfront_fee: n
}

LoanPayment = {
  amount: n, balance: n, day: date, fee: n, fees: n, id: i, interest: n, kind, note, period: month,
  principal: n, saved: n|null, took_bank: n
}

Plan = {
  base_ends: month|null, base_interest: n|null, base_months: i|null, can_save: b, ends: month|null,
  extra: n, interest: n|null, interest_saved: n|null, milestones: [{done: b, name}], months: i|null,
  months_saved: i|null, next_step: {action, loan_id: i, text}|null,
  order: [{ends: month|null, id: i, name}], riba_first: b, strategy
}

Bank = {code, islamic: b, name_ar, name_en, senders: [text], short, type}

Category = {icon, key, known: b, name, need, own_id: i|null, presets: [{name, subscription: b}]}

Asset = {asset_name, date_added: date, estimated_value_egp: n, id: i, quantity: n, unit}

CardEntry = {amount: n, card_id: i, card_name, description, id: i, txn_date: date, txn_type}

LogRow = {balance_after: n, balance_before: n, description, entity, id: i, logged_at: stamp}

Split = {
  after: Position, before: Position, cycle: {count: i, first: b, period: month, total: n}, donation: n,
  donation_percent: n, expenses: n, income: n, life: n, life_percent: n, life_plan: b, paycheck: n,
  rest: n, shares: b, to_backup: n, to_backup_max: n, to_backup_min: n, to_savings: n
}

Holder = {account_id: i, digits, full_name, is_archived: i, label, uid}

MarriageItem = {
  actual: n|null, category, estimate: n, id: i, is_purchased: i, name, overdue: b,
  planned_month: month|"", room, sort_order: i
}

Contribution = {amount: n, expected_month: month, id: i, is_received: i, name, overdue: b}
```

`overdue` is left out of what was bought or received already.

```
Figure = {value: n, unit, origin, source_url, as_of: date, as_of_kind, confidence, note, min_value?: n, max_value?: n}

BankPreview = {before: n, after: n, included: b, auto_included: b, figure: b, bank_id?: i, bank_name?}
SmsCheck = {bank_says: n, app_has: n, auto?: b, matched?: b, explained_by?: i|null, fx_open?: b, waiting?: i}
SmsFx = {currency, amount: n, rate: n, rate_day: date, source, source_name, near: b, egp: n, fee_percent: n|null,
  fee: n, total: n, estimated: b}   (once the bank's real figure is in: only currency, amount, estimated: false)
SmsHolder = {name, label, charge: b}
SmsPair = {id: i, kind, status, kind_label, account_name, event_at: stamp}
SmsResult = what recording it did; every field may be missing:
  {linked: {digits, account, why}, available_before: n, available_after: n, before: n, after: n, included: b, figure: b,
   verified: b, paired_with: i, explains: i, bank_moved: b, bank_id: i, bank_before: n, bank_after: n, self_transfer: b,
   person: {name, owed: n, auto: b}, debt_existing: b, from_person: {name}, holder: {name, label, charge: b},
   holder_debt_existing: b, sub_item_id: i, sub_name, sub_checked: b, sub_already_paid: b, sub_maybe: {id: i, name},
   sub_update: {amount_old: n, amount_new: n, day_old: i, day_new: i, done: b}, amount: n}
Subscription = {key, name, amount: n|null, charged: n, currency, day: i, times: i, sure: b, last_at: date, last_id: i,
  last_applied: b, budget_item: i|null}
BankFee = {account_id: i, account, kind, fee_key, label, amount: n, unit, period: month, expected_by: date|null,
  can_record: b, figure: Figure, in_budget: b}
```

What the fixed values are:

| Field | Values |
|---|---|
| `CardState.statement_owed` | What the last statement still asks for. Below zero: the bank owes you that credit |
| `CardState.available`, `outstanding`, `amount_on_hold`, `raw_outstanding` | Free on the card; used and already billed or spent; blocked for installments not billed yet; the last two together |
| `CardState.cutoff_day` | 1 to 28; 0 = the bank's own rule: the 21st in months with 31 days, else the 20th |
| `Installment.plan_type` | `triple_zero` (no fees), `with_fees` |
| `Installment.status` | `active`, `settled` |
| `Installment.billing_stage` (card plans only) | `upcoming` bills on `next_billing_date`; `billed` waits for a statement payment; `paid` on `statement_paid_on` |
| `CardEntry.txn_type` | `Debit` spent, `Credit` paid or refunded |
| `Position.stage` | `backup_min` → `backup_max` → `savings`: the bucket now filling |
| `Alert.level` | `info`, `warning`, `exceeded` |
| `Category.need` | `need`, `want`, `save` |
| `Message.kind` | `card_charge` `card_refund` `card_payment` `debit_card` `debit_card_refund` `instapay_out` `instapay_in` `account_debit` `account_credit` `ad` `notice` `unknown`; show `kind_label` |
| `Message.status`, `direction` | `pending` `applied` `ignored`; `out` `in` `none` |
| `Message.source` | `shortcut` `android` `iphone` `paste` |
| `Message.reader`, `reader_state` | `rules` `llm` `learned` `user`; empty, `queued` `done` `failed` `off` |
| `LoanView.kind` → its methods | `bank`: reducing, flat, free · `consumer`: flat, reducing, free · `card`, `overdraft`: revolving · `murabaha`: sale · `qard`: free · `other`: reducing, flat, revolving, free |
| `LoanView.status`, `LoanPayment.kind` | `active` `settled`; `due` `extra` `settle` `balance` |
| `Plan.strategy`, `next_step.action` | `avalanche` (dearest first) `snowball` (smallest first); `raise` `pay` `extra` `ask` `plan` |
| `Figure.origin`, `confidence` | `bank` (published) or `user` (typed by the person); `official` `official_low` `press` `third_party` |
| `Figure.unit` | `EGP` `EGP/month` `EGP/quarter` `EGP/year` `percent` `percent/month` `percent of minimum payment` `days`; labels come from `GET /api/banks` |

## 5. Dashboard, moods, first steps

**`GET /api/dashboard`** The main screen in one call. Also `to_confirm: i`: bank messages that wait (chapter 15); above zero, no balance may be shown.

```
{
  active_debt_net: n, active_expenses: n, assets: n,
  banks: [{
    balance: n, balance_key, bank_code: text|null, credit_limit: n, cutoff_day: i, id: i, is_archived: i,
    is_primary: b, kind, last_verified: date|"", min_balance: n|null, name, product_type: text|null,
    sms_digits, terms_json, unused: b
  }],
  cards: [CardState + {unused: b}], cash: n, cc_spent: n, disc: n, disc_breakdown: Breakdown, coming: Coming,     (section 22)
  life: {max_multiple: n, min_multiple: n, multiple: n, paycheck: n, ready_to_invest: b, stage}|null,
  moods: {
    attention: [{href, level, text, title}],
    bills: {
      count: i, credit: n, done: i,
      items: [{
        amount: n, covered: b, due: date|"", href, id?: i, kind, name, need?, overdue: b, paid?: n,
        total?: n, closes?: date
      }],
      total: n
    },
    debt: {
      ends: month|null, months_left: i|null, never: [text], next_payoff: {ends: month, name}|null,
      riba_owed: n,
      rows: [{ends: month|null, href, kind, monthly: n|null, name, owed: n, progress: n|null, riba: b}],
      step: {action, loan_id: i, text}|null, total: n, undated: [text]
    },
    enjoy: {
      changes_on: date|"", days: i,
      how: {
        kept: [{amount: n, key, label, note}], limit: {amount: n, end: date, left: n, per_day: n}|null,
        pool_raw: n, share: n, spent_today: n, start: n
      },
      next_pay: date, pay_day_set: b, pool: n, state, step: {href, label, text}|null, text, today: n,
      treat: {cost: n, name, planned_date: date, saved: n}|null
    },
    told: [text], told_unread: i,
    where: {
      bank_names: [text], banks: n, bills: n, cash: n, for_goals: n, free: n, owed_to_you: n, savings: n,
      you_owe: n
    }
  },
  overview: {
    bank_sms_waiting: i, bucket: {done: i, left_cost: n, spent: n, total: i},
    budget: {paid: i, total: i, unpaid: n}, donation: {given: n, target: n},
    flow_in: [{amount: n, kind, name}], flow_out: [{amount: n, kind, name}],
    installments: {held: n, monthly: n, plans: [{amount: n, card_name, done: i, ends: month, id: i, months: i, name}]},
    log_today: i,
    marriage: {bought: i, fund: n, gap: n, items: i, monthly: n, planned: n, projected: n, target: month}|null,
    next_month: {expected: n, needed: n, period: month, planned: b},
    people: {i_owe: n, i_owe_count: i, owed_to_me: n, owed_to_me_count: i}
  },
  pay: n, paycheck_account_id: i, recv: n, savings: n
}
```

- `disc` is **Free to spend**. `disc_breakdown` is how it adds up. `recv` is owed to the person, `pay` is what they owe.
- `moods` and `life` can be null (figures failed, or the Life plan is off). Show the rest.
- `moods.attention[].level` is `bad` or `warn`. `moods.told` are the titles of open alerts that say the same as something on
  the page already, so the page doesn't repeat them.
- `moods.bills.items[]`: `kind` is `budget` `installment` `loan` `card` `donation`; `covered` says whether bank and cash
  reach this far when paid in this order; `closes` (cards) is the next statement day.
- `moods.enjoy.state`: `ok`, `limit` (own limit used up), `used` (today's share used), `short` (this month doesn't
  add up), `tight` (nothing free), `empty` (no figures yet). Show `text`, and `step` as a button when it isn't null.
- `overview.flow_in[].kind`: `bank` `cash` `owed` `credit`. `flow_out[].kind`: `owe` `card` `budget` `installments`
  `loan` `donation`.
- `href` values are web paths, sometimes with a query: map them to native screens (`/credit-card?card=4`).

**`GET /api/account/moods`** The five dashboard views and their layouts.

```
{
  blocks: {bills, cards, cycle, debt, enjoy, free, goals, hand, installments, links, people, where},
  chosen: b, mood, moods: [{hidden: [text], key, line, name, order: [text], own: b}]
}
```

`order` lists block keys; everything after `fold` is folded under "Everything else". `own` = the person changed it.
`mood` is the chosen view, `chosen: false` = never asked yet.

| Call | Body | Answer |
|---|---|---|
| `POST /api/account/moods` | `{mood}` | same as the GET |
| `PUT /api/account/moods/{mood}/layout` | `{order: [text, "fold" included], hidden: [text]}` | same as the GET |
| `DELETE /api/account/moods/{mood}/layout` | none: back to the original | same as the GET |

**`GET /api/setup`** First steps; keys `bank` `cash` `payday` `bills`. Hide with `POST /api/setup/hide {}`.

```
{show: b, steps: [{detail, done: b, href?, key, title}], finished?: b}
```

## 6. Balances, cash and paychecks

| Call | Body | Answer |
|---|---|---|
| `POST /api/dashboard/payroll` | `{account_id, amount, description}`: the bank's balance as the bank shows it now | `{ok, paycheck_detected: false}` |
| `POST /api/dashboard/cc-balance` | `{card_id, balance, description, date}`: the card's **available** credit now. A description is needed when it changed; the difference is recorded as a card entry. | `{ok}` |
| `POST /api/dashboard/cash` | `{denominations: {"200": 3, "0.5": 2}}`: the whole wallet, how many of each. Notes: `notes` in `GET /api/currency` (EGP: 200 100 50 20 10 5 1 0.5 0.25); left out = 0 | `{ok, cash: n}` |
| `POST /api/dashboard/cash/add` | `{denominations, note}`: cash received; only the new notes, which join the ones counted before | `{ok, added: n, cash: n}` |

`GET /api/dashboard/cash` gives the last count: `{*: i}`.

**A paycheck** takes three calls.

1. **`GET /api/paycheck/readiness?account_id=&source=`** when "Add paycheck" opens. `source` (optional): which of the
person's paychecks it is, see "How the person is paid" below.

```
{
  balance: n, cycle: {count: i, first: b, period: month, total: n}, fresh_days: i, recorded_today: b,
  times: ""|"once"|"many", source: i|null, sources: [PaySource],
  rows: [{key, kind, id?: i, label, amount: n, verified?: date|"", status, items?: [{id: i, name, category, amount: n}]}]
}
```

With several paychecks (`times: "many"`) show `sources` as a choice; `source` is the one the answer is about: the one
asked for, else the likeliest. Another choice means asking again. `cycle.first` false with a source whose `shares` is
false: it only adds to the money.

`rows` is empty unless this is the cycle's first paycheck. Row `kind`: `bank` `card` `cash` `debts` `budget` `donation`
`installments` `loans`; its `key` is the kind, or `bank:<id>` / `card:<id>`. `status`: `ok`, `stale` (not checked in
`fresh_days` days), `confirm` (needs a yes), `info` (nothing to do). Every `stale` or `confirm` row must be corrected or
confirmed. A card row's amount is its available credit.

2. **`POST /api/dashboard/payroll`**

```
{mode: "paycheck", account_id: i, paycheck_amount: n, balance_after: n, description,
 source?: i, confirm_same_day?: true,
 precheck?: {banks: {"<id>": n}, cards: {"<id>": n}, confirmed: [row keys]}}     (only when rows weren't empty)
```

```
{ok: b, paycheck_amount: n, paycheck_detected: b, run_id: i, split: Split}
```

`balance_after` is typed by the person. 422 with `same_day: true`: a paycheck was already added today; ask, then send
again with `confirm_same_day: true` **and a new Idempotency-Key** (the body changed). 422 with `blockers: [row keys]`:
rows still open; load readiness again.

3. **`POST /api/paycheck/apply`** `{run_id, amount}` → `{ok, run_id, split, period, …}`, or
`POST /api/paycheck/{run_id}/skip {}`. Left alone it stays pending and can be applied later from the Life or Savings
screen. `POST /api/paycheck/{run_id}/undo {}` works for the latest applied one only (`undo_run_id` in `GET /api/life`).

**`GET /api/paycheck/split?amount=&run_id=`** shows a split without saving: `Split`. Send `run_id` for a paycheck that
was added: one of several may not open the month, or may not share in donation and Life (`shares: false`).

**How the person is paid: `GET /api/paydays`**

```
{
  times: ""|"once"|"many", day: i, day_set: b, by_day: b, give: n, ask: b,
  sources: [PaySource], month: {from: date, until: date, by: "month"|"pay", due: date|""}
}
PaySource = {id: i, name, day: i (0: it changes), main: b, shares: b}
```

`times` is "" until they said it; until then months are the calendar's. `many`: at most one source is `main` and starts
the month; with none, `by_day` is true and the month starts on `day`. `give`: per cent of each paycheck for donation.
`ask`: show the question (they haven't answered and didn't put it away).

| Call | Body | Answer |
|---|---|---|
| `PUT /api/paydays` | `{times: "once", day: i, give?: n}` or `{times: "many", day: i (used when none is main), sources: [{id?: i, name, day: i, main: b, shares: b}], give?: n}`: 2 to 12 paychecks, all of them each time | same as the GET, with `ok` |
| `POST /api/paydays/later` | `{}`: don't ask on the Spending page | `{ok}` |

## 7. Accounts, banks and cards

**`GET /api/accounts`**

```
{
  banks: [{
    annual_fee_month: i|null, ask_bank: b, balance: n, balance_key, bank: Bank|null,
    bank_code: text|null, below_min: {minimum: n, short_by: n, fee: n|null, text}|null, credit_limit: n,
    cutoff_day: i, figures: {*: Figure}, holders: []  (always empty for banks), id: i, is_archived: i,
    is_primary: b, kind, last_verified: date|"", min_balance: n|null, name, product_label,
    product_type: text|null, savings_note: {links: [{label, url}], text}|null, sms_digits, sms_sender,
    terms_json, tier, unclaimed: {*: {count: i, total: n}}, unused: b,
    currency, fx_rate: n|null, fx_own: b, in_main: n|null, counted: n, is_savings: b, counts_in_disc: b  (section 22)
  }],
  cards: [CardState + {
    annual_fee_month: i|null, ask_bank: b, bank: Bank|null,
    below_min: {minimum: n, short_by: n, fee: n|null, text}|null, figures: {*: Figure},
    holders: [Holder], product_label, savings_note: {links: [{label, url}], text}|null, sms_sender, tier,
    unclaimed: {*: {count: i, total: n}}, unused: b
  }],
  persons: [{full_name, uid}]
}
```

`unclaimed` maps card digits nobody is named for to what they spent. `ask_bank: true` = the app doesn't know which bank
this is yet.

| Call | Body | Answer |
|---|---|---|
| `POST /api/accounts` | `{kind: "bank", name, balance, sms_digits, bank_code, product_type, tier, terms, sms_sender}` or `{kind: "card", name, credit_limit, cutoff_day, sms_digits, …}` | `{ok, id, backfilled: {count, total}\|null}` |
| `PUT /api/accounts/{id}` | only what changes; `holders: [{digits, uid, label}]` for a card | `{ok, backfilled}` |
| `DELETE /api/accounts/{id}` | none. Refused until the balance is 0. History stays. | `{ok}` |

`backfilled` = earlier SMS that were recorded because the number is known now; tell the person how many.

**`GET /api/accounts/{id}/costs?amount=`** What a card can cost, and what paying only the minimum of `amount` means.

```
{
  ask_bank: b, balance: n, figures: {*: Figure}, foreign: {amount: n, percent: n, fee: n, total: n}|null,
  grace_days: n|null, interest_free: b, islamic: b, late_fee: n|null, minimum: n|null,
  minimum_only: {first_payment: n, first_interest: n, months: i|null, total_interest: n|null, never_clears: b}|null,
  missing: [text], name, ok: b
}
```

**`GET /api/banks`** The bank list with names, products and field labels. **`GET /api/banks/terms?bank=&product=&tier=&kind=`**
the bank's published figures for one product.

```
{
  as_of: date, banks: [Bank], field_order: [text],
  fields: {*: {kind, label, max: n, units: [text], positive?: b, not_for?: [text], riba?: b}},
  products: {bank: {current, payroll, prepaid, savings, wallet}, card: {credit_card, islamic_card}},
  units: {*: text}
}
```

```
{by_tier: [text], figures: {*: Figure}, products: [text], tiers: [text]}
```

**`GET /api/bank-fees`** Fees the bank is about to take, and the ones recorded.

```
{expected: [BankFee], recorded: [{id: i, account, label, amount: n, day: date}]}
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/bank-fees/budget` | `{account_id, fee_key, period}`: plan it as a budget item | `{ok}` |
| `POST /api/bank-fees/charge` | `{account_id, fee_key, period, amount, day}`: the bank took it | `{ok}` |
| `DELETE /api/bank-fees/{id}` | undo that | `{ok}` |

**Card entries.** `GET /api/cc/balance?card_id=` → `CardState`. `GET /api/cc/transactions?card_id=` → `[CardEntry]`.

| Call | Body | Answer |
|---|---|---|
| `POST /api/cc/transaction` | `{card_id, amount, type: "Debit"\|"Credit", description, date}` | `{ok}` |
| `DELETE /api/cc/transaction/{id}` | none; the available credit goes back | `{ok}` |
| `POST /api/cc/pay-statement` | `{card_id, amount, bank_id\|null, date}`; no bank = the balance is not touched | below |

```
{
  amount: n, available: n, credit: n, installments: [{id: i, product, period: month, amount: n}], ok: b,
  spending: n, statement_left: n, still_owed: n
}
```

## 8. Budget, categories and next month

**`GET /api/budget`** The list, this month's installments and card statements, and the donation.

```
{
  cards: [{
    billed: [StatementMonth], credit: n, estimate: n, held: n, held_until: date, id: i, name,
    next_cutoff: date, owed: n, purchases: n, statement_period: month,
    upcoming: [{amount: n, id: i, product}]
  }],
  disc: {
    banks: n, budget_unpaid: n, card_statements: n, cash: n, discretionary: n, donation: n, i_owe: n,
    installments: n, loans: n, owed_to_me: n, to_pay: n
  },
  donation: {amount: n, paid: b, target: n}, installment_period: month, installments: [Installment],
  items: [{
    amount: n, billing_day: i, category, description, icon, id: i, is_checked: i, is_subscription: i,
    last_auto_deducted, paid_amount: n,
    currency: text|"", foreign_amount: n, fx_rate: n, fx_own: i     (a price in another currency: section 22)
  }],
  total_all: n, total_checked: n, total_unchecked: n,
  coming: Coming     (interest from certificates: section 22)
}
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/budget` | `{category, description, amount, billing_day: 0–31, is_subscription: b, icon?}`; `icon` (PUT too): "" = the brand its name says, "none" = its category's, or a `key` of `static/shared/brands.json` (an entry with `store` instead of `path` is an app: its picture is `static/shared/apps/<key>.webp`, which may be missing); anything else is 400 | `{ok, id, past_due: b}`; past due = its day already passed this month |
| `PUT /api/budget/{id}` | only what changes, `paid_amount` too | `{ok}` |
| `DELETE /api/budget/{id}` | | `{ok}` |
| `POST /api/budget/{id}/check` | `{to: b}` | `{ok, is_checked: b}` |
| `POST /api/budget/{id}/pay` | `{amount}`: a part of it | `{ok, completed: b}` |
| `POST /api/budget/donation/pay` | `{}`: gives what is left of the target | `{ok, recorded: b, amount: n}` |
| `POST /api/budget/reset` | `{}`: untick everything | `{ok}` |
| `POST /api/budget/start-cycle` | `{}`: a new month by hand | `{ok, period, reset_count, donation: {base_target, income, mode, percent, rollover}}` |
| `POST /api/budget/auto-reset-day` | `{day: 0–31}`; 0 = off | `{ok}` |
| `POST /api/budget/check-auto-reset` | `{}`: call it when the app opens | `{reset_performed: b, reason?, message?}` |

`GET /api/budget/settings` → `{auto_reset_day: i, last_reset_date: date|""}`. `GET /api/categories` → `[Category]`;
`POST /api/categories {name, need}` → `{ok, id, name}`; `DELETE /api/categories/{own_id}`.

**`GET /api/next-month`**. To try another salary without saving it, ask `GET /api/paycheck/split?amount=` (section 6).

```
{
  disc: n, donation_percent: n, expected: n, expected_source, expenses_needed: n,
  installments: [{amount: n, card_name, id: i, on_card: b, product}], installments_total: n,
  items: [{amount: n, category, description, id: i, is_included: i, replaced_by_auto: b, replaced_by_split: b}],
  items_total: n, life_percent: n, life_plan: b, loans: [{amount: n, id: i, name}], loans_total: n,
  needed: n, new_disc: n, period: month, split: Split|null, coming: Coming,     (section 22)
  debts: {
    mode: all|parts, owed: n, pay: n, later: n, cost: n,
    all: {pay: n, needed: n, new_disc: n}, parts: {pay: n, needed: n, new_disc: n},
    rows: [{uid, name, owed: n, own: b, monthly: n, fee: n, rate: n, this_month: n, part: n, cost: n, pay: n, later: n,
            ahead: {months: i, cost: n}, due: {amount: n, day: date}|null}]
  },
  forecast: {
    months: i, usual: n, extra: n, left: n|null, short: n, saved: n, still_short: n, fit_months: i|null,
    rows: [{category, usual: n, planned: n, extra: n, need: need|want|unsorted, aim: n|null}]
  }
}
```

**`debts`**: what the person owes people, for next month's plan only ("Free to spend" always takes all of it off). `mode` all =
paid at once; parts = in installments. `later` (owed, but not asked of next month) and `cost` (next month's fees and interest)
are in `expenses_needed` and `new_disc` already, and 0 when paid at once. A row: `part` off the debt + `cost` = `pay`;
`this_month` is still to pay from this month's money; `own` false = nobody chose yet, so 6 months; `due` = owed back by then.

**`cards`**: `{owed, pay, later, cost, rows}`: the credit cards' next statements. "Free to spend" takes off each one whole, so `way` full changes
nothing; `later` (what waits) and `cost` (interest and fees next month pays) are in `expenses_needed` and `new_disc` already. A card without
anything due is left out. The choice is about that month only; the next one starts with full again. A row:

```
{id: i, name: s, owed: n, purchases: n (what can be split), islamic: b, way: full|minimum|parts, pay: n, later: n, cost: n,
 due: {day: date, amount: n, late: b}|null, late_fee: n|null,
 minimum: {amount: n|null, own: b, rate: n|null (% a month), interest: n|null, months: i|null, total: n|null, never: b},
 parts: {months: i|null, rate: n|null, fee: n|null, monthly: n|null, total: n|null}}
```

`minimum.amount` and `rate` come from the person's own figures or the bank's published ones; null = ask for them. `interest` is what the bank adds
to the rest after a minimum payment (on the statement after, so not in `cost`), `months` and `total` what paying only the minimum takes, when known.
Installments: interest is on the whole amount every month, the fee comes once with the first one. Months of installments that are on the card
already stay in `installments` and can't be split again. Hide all of it while bank messages wait.

**`forecast`**: a usual month, counted from the person's own closed months (`months` 0 = fewer than two, say so). `extra` isn't in
the plan yet; `left` is what stays after it (null without an expected paycheck). When `short`, `aim` says what to spend on
each want, `saved` what that gives, `fit_months` over how many months the debts would fit. Hide both while bank messages wait.

`needed` is the paycheck that covers next month. `split` is null when nothing is needed. Items with `replaced_by_auto` or
`replaced_by_split` are not counted: the installments, or the donation share, already cover them. Say so on the row.

| Call | Body | Answer |
|---|---|---|
| `POST /api/next-month`, `PUT /api/next-month/{id}` | `{category, description, amount}` | `{ok}` |
| `POST /api/next-month/{id}/toggle` | `{to: b}` | `{ok}` |
| `DELETE /api/next-month/{id}` | | `{ok}` |
| `POST /api/next-month/copy-budget` | `{}`: replaces the whole plan, so ask first when it isn't empty | `{ok, count}` |
| `PUT /api/next-month/debts` | `{mode: all\|parts}`, `{months: 1–120}` for every debt, or one: `{uid, months or monthly, fee?, rate? (% a month)}` | `{ok}` |
| `PUT /api/next-month/cards` | `{id, way: full}`, `{id, way: minimum, minimum?, rate?}` (left out = the bank's figure; 400 when nobody knows it) or `{id, way: parts, months: 2–60, rate, fee?}` | `{ok}` |
| `POST /api/next-month/expected` | `{amount: 0 or more}`; until one is set, the last paycheck is expected | `{ok}` |

## 9. Debts (people)

`GET /api/persons` → `[{balance: n, full_name, is_archived: i, uid, face, phone, phone_shown, user: {username, waiting: i}|null,
next_due: {day: date, amount: n, owed_to_me: b}|null}]`. A positive balance is owed **to** the person using the app. `phone` is
`+201012345678` or empty, `phone_shown` the same with spaces. `face` (also on the rows of `debts` in `/api/next-month`): empty,
`d:skin-hair-color-beard-glasses-clothes` (numbers from 0 into the lists of `static/shared/faces.json`), or a square picture as
`data:image/png|jpeg|webp;base64,…` of at most 48,000 letters; anything else is 422. An older server leaves it out. `user`: the account this person is connected with; `waiting` = what
that person hasn't answered yet.
`GET /api/persons/{uid}` and `GET /api/persons/{uid}/transactions`:

```
{
  person: {full_name, is_archived: i, uid, phone, shared: Shared|null},
  transactions: [{
    amount: n, description, id: i, txn_date: date, txn_type, uid, due_date: date|"",
    shared: ""|"waiting"|"agreed"|"declined"|"closed", due_ask: date|""
  }]
}
Shared = {username, phone, agreed: n, waiting: n, rest: n}
```

`shared` is there while the person is connected. `agreed`: what both have, `waiting`: what the other hasn't answered, `rest`: what
they were never asked about; the sum is the balance. A row's `shared` is empty when it was never sent; `closed` = the other took it
off their list. `due_ask` = the new day the other is asked about. Older servers leave out everything about phones, days and sharing.

| Call | Body | Answer |
|---|---|---|
| `POST /api/persons` | `{full_name, phone?}` | `{ok, uid, full_name, match: {username}\|null}` |
| `PUT /api/persons/{uid}` | `{full_name?, phone?, face?}`; `phone: ""` or `face: ""` takes it away | `{ok, person}` |
| `POST /api/debt-transaction` | `{uid, type: "Gave"\|"Got", amount, date, description, due?}`; `name` (and `phone?`) instead of `uid` adds a new person | `{ok, uid, id: i, balance: n, asked, match: {username}\|null}` |
| `PUT /api/debt-transaction/{id}/due` | `{due: date\|""}`: the day to pay it back | `{ok, due}` |
| `DELETE /api/debt-transaction/{id}` | | `{ok}` |
| `POST /api/persons/{uid}/pay` | `{amount}`: paid back a part | `{ok, amount: n}` |
| `POST /api/persons/{uid}/settle` | `{}`: all of it | `{ok, amount: n}` |
| `POST /api/persons/{uid}/archive` | `{archived: b}` | `{ok, archived: b}` |
| `DELETE /api/persons/{uid}` | deletes their whole history | `{ok}` |
| `POST /api/people/find` | `{who}`: a username or a number, exact only | `{ok, found: {username, confirmed: b}\|null}`; 429 after many tries |
| `POST /api/persons/{uid}/connect` | `{who: username}` | `{ok, username, asked: b}` |
| `POST /api/persons/{uid}/ask` | `{}`: ask about `shared.rest` | `{ok, asked: b}` |
| `DELETE /api/persons/{uid}/connect` | both keep their own list | `{ok}` |

`Gave` = I gave them money, they owe me. `Got` = I got money, I owe them. `asked` (also from `pay` and `settle`): `"asked"` = the other person is
asked to confirm it, `"agreed"` = it answered a question of theirs, `""` = not connected. `match` (`{username}`) = someone here has this number: offer to connect.

**Debts two people keep together** ([how it works](../modules/shared_debts.md)). `GET /api/debts/asks`: what waits for this person's answer.

```
{asks: [{
  id: i, ask: "new"|"declined"|"delete"|"due"|"due_no", from, phone, text, detail, description,
  kind: "debt"|"paid"|"rest", amount: n, currency, i_gave: b, day: date, due: date|"", ask_due: date|"",
  person: {uid, full_name, sure: b}|null, workspace: {id: i, name, open: b}|null,
  own_amount: b, my_currency, has_row: b, there: b, first: b
}]}
```

Show `text`, and `detail` and `description` (typed by the other person: never translated) under it. The buttons:

| `ask` | yes | no |
|---|---|---|
| `new` | That's right: it is added to my list | They are told. With `block: true` also no more questions from them (offer it when `first`) |
| `declined`, `delete` | Delete mine too (only OK when not `has_row`) | Keep mine |
| `due` | Use that day | Keep my day |
| `due_no` | OK | |

`POST /api/debts/asks/{id}` `{yes: b, uid?, name?, have?: b, amount?: n, block?: b}` → `{ok, uid?, full_name?, balance?: n}`. For a `new` one
where `person.sure` is false, ask who it is in their list: `uid`, or `name` for someone new. `there` = the same money seems to be in
their list already: tick "It's in my list already" (`have`), which adds nothing. `own_amount` = their main currency is another one:
ask how much it is in `my_currency` (`amount`). Refusals: 404 `gone`; 409 `other_database` with `workspace: {id, name}` (send it with
that `X-Workspace`; also when `workspace.open` is false); 409 `same_database`.

## 10. Installments

`GET /api/installments` → `[Installment]`.

| Call | Body | Answer |
|---|---|---|
| `POST /api/installments` | `{product, total_amount, months: 1–120, plan_type, fee_amount, start_date, payment_day: 1–28, amount_paid_advance, months_paid_advance, is_cc: b, card_id}` | `{ok}` |
| `POST /api/installments/{id}/pay-month` | `{}`. Refused (400) for card plans: their statement pays them. | `{ok, is_cc, period, recorded: b}` |
| `POST /api/installments/{id}/unpay-month` | `{}` | `{ok, is_cc, period, reversed_credit: b}` |
| `POST /api/installments/{id}/settle` | `{}` | `{ok}` |
| `POST /api/installments/{id}/note` | `{note}` | `{ok, note}` |
| `DELETE /api/installments/{id}` | | `{ok}` |

## 11. Donations

**`GET /api/donations`** This donation month.

```
{donations: [{amount: n, description, donation_date: date, id: i}], monthly_total: n, target: n}
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/donations` | `{amount, description, date}` | `{ok}` |
| `DELETE /api/donations/{id}` | | `{ok}` |
| `POST /api/donations/target` | `{target}` | `{ok}` |
| `GET /api/donations/start-month?mode=&percent=&income=&target=` | shows the new month without saving | `{base_target: n, income: n, mode, percent: n, rollover: n}` |
| `POST /api/donations/start-month` | `{mode: "percent", percent, income}` or `{mode: "fixed", target}` | `{ok, base_target, rollover, compounded_target}` |

## 12. Life, savings and goals

**`GET /api/life`**

```
{
  assets: [Asset], backup_history: [{amount: n, id: i, record_date: date}], life_plan: b,
  pay: as GET /api/paydays, position: Position,
  runs: [{
    account_id: i|null, after: Breakdown (or {}), applied_at: stamp|null, applied_seq: i,
    before: Breakdown (or {}), created_at: stamp, cycle_period: month|"", disc_after: n|null,
    disc_before: n|null, id: i, paycheck_amount: n,
    source: name of the paycheck, "" when there is only one,
    split: Split + {
      donation_month: {base_target: n, compounded_target: n, rollover: n},
      restore: (for undo, server only: ignore),
      transfer: {account_after: n, account_before: n, account_id: i, account_name}
    },
    status
  }],
  savings_history: [{amount: n, id: i, record_date: date}],
  settings: {
    life_backup_max_multiple: n, life_backup_min_multiple: n, life_invest_target: n, pay_day: n,
    paycheck_donation_percent: n, paycheck_fresh_days: n, paycheck_life_percent: n
  },
  total_assets: n, undo_run_id: i|null,
  worth: {
    total: n, note: text, without_rate: [names of savings accounts left out for want of a rate],
    parts: [{key: "cash", amount: n, savings: n, backup: n},
            {key: "gold"|"silver", amount: n, count: i, typed: i, grams: n|null},
            {key: "accounts", amount: n, count: i}],
    apart: {certificates: {amount: n, count: i, ends: date|""}, goals: {amount: n, count: i}}
  }
}
```

`worth` = what the savings are worth, in the main currency. `typed` = how many count at the value the person typed, because
weight or purity isn't known. `apart` isn't in `total`. Hide `total` and `accounts` while a bank message waits.

`runs[].status`: `pending` `applied` `skipped` `undone`. `split` is what that paycheck did. The backup fund is "off
record": it is never part of Free to spend, and the log never shows its amount.

| Call | Body | Answer |
|---|---|---|
| `POST /api/life/settings` | any of the `settings` keys | `{ok, settings}` |
| `POST /api/life/backup` | `{amount}`: what the backup fund really holds | `{ok}` |
| `POST /api/savings` | `{amount}`: what savings really hold | `{ok}` |
| `POST /api/savings/move` | `{way: "in"\|"out", amount, account_id, pot: "savings"\|"backup"}`: an account in the main currency; `backup` only with the Life plan on | `{ok}` |
| `POST /api/assets` | `{asset_name, quantity, unit, value, purity?}` | `{ok}` |
| `PUT /api/metals/{asset id}` | `{purity}` or `{value}`: how pure this gold or silver is, or a new value for it | `{ok}` |
| `DELETE /api/assets/{id}` | | `{ok}` |
| `POST /api/account/life-plan` | `{enabled: b}` | `{ok, enabled}` |

`GET /api/savings` → `{assets: [Asset], savings_balance: n, total_assets: n}` (for people without the Life plan).

**`GET /api/goals`**

```
{
  banks: [{balance: n, id: i, name}], categories: [{name, need}],
  emergency: {amount?: n, enough: b, monthly_needs?: n, monthly_unsorted?: n, months: i, reason?},
  free: n,
  goals: [{
    bought: {amount: n, day: date, paid_from}|null, done: b, id: i, left?: n, monthly?: n|null,
    months_left?: i|null, name, note, planned_date: date|"", priority: i, saved: n, state?, target: n,
    type, type_label
  }],
  savings: n, set_aside: n, today: date
}
```

`type`: `goal` `treat` `emergency` `needed`. `state`: `open` (no date), `ready` (all set aside), `on_track`, `behind`.
`priority` 1 to 3. What is set aside is a label on the savings balance, never more than the savings.

| Call | Body | Answer |
|---|---|---|
| `POST /api/goals`, `PUT /api/goals/{id}` | `{name, target, type, priority, planned_date, note}`; PUT takes only what changes | `{ok, id}`, `{ok}` |
| `POST /api/goals/{id}/set-aside` | `{amount}`: the new total for this goal | `{ok}` |
| `POST /api/goals/{id}/buy` | `{amount, day, paid_from: "savings"\|"bank"\|"cash"\|"card", category, account_id, take_off: b}` | `{ok, recount_cash: b}`; true = ask to count cash |
| `POST /api/goals/{id}/unbuy` | `{}` | `{ok, note}`; show `note` when it isn't empty |
| `DELETE /api/goals/{id}` | | `{ok}` |

**`GET /api/metals`** Gold and silver today, in the main currency, and what the person's own is worth:

```
{
  main, rows: [{metal: gold|silver, purity, label, gram: n}], ounce: {gold: {usd: n, at}|null, silver: {usd: n, at}|null},
  dollar: {rate: n, day: date, source_name}|null, source, at, note, worth: n,
  mine: [Asset + {metal: {metal, purity, choices: [{key, label}], grams: n|null, now: n|null}}]
}
```

`purity` is a text: "24", "22", "21", "18", "14" (karat) for gold, "999", "925", "800" for silver, "" when not said yet. `rows` is empty until the first price came. An asset's typed value never
changes by itself: offer "Use today's worth", which sends `{value}`. Show `note` under the prices. The gold and silver in
`GET /api/life` carry the same `metal`.

## 13. Marriage planner

Off until the person turns it on: `POST /api/marriage/plan {enabled: b}`. **`GET /api/marriage`** is the whole planner:

```
{
  contributions: [Contribution],
  months: [{
    closing: n, contributions: [Contribution], contributions_total: n, month: month, opening: n,
    purchases: [MarriageItem], purchases_total: n, saved: n, saved_custom: b, shortfall: b
  }],
  purchases: [MarriageItem], settings: {budget: n, fund_balance: n, monthly_saving: n, target: month|""},
  summary: {
    budget: n, budget_remaining: n, current_fund: n, current_month: month, expected_total: n,
    funding_gap: n, items_bought: i, items_total: i, items_unpriced: i, left_to_buy: n,
    planned_saving: n, projected_funds: n, received_total: n, savings_account: n,
    shortfall_months: [month], spent: n, total_planned: n, unscheduled_count: i, unscheduled_total: n
  }
}
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/marriage/settings` | any of `{target: month\|"", budget, fund_balance, monthly_saving}`; the rest stays | `{ok}` |
| `PUT /api/marriage/savings/{month}` | `{amount: n\|null}`; null = the usual saving again | `{ok}` |
| `POST /api/marriage/purchases`, `PUT …/{id}` | `{category, room, name, estimate, planned_month}`; `PUT` takes any of them, and `actual` for what was bought | `{ok}` |
| `POST …/purchases/{id}/purchase` | `{actual}` | `{ok}` |
| `POST …/purchases/{id}/unpurchase`, `DELETE …/purchases/{id}` | | `{ok}` |
| `POST /api/marriage/contributions`, `PUT …/{id}` | `{name, amount, expected_month}`; `PUT` takes any of them | `{ok}` |
| `POST …/contributions/{id}/toggle` | `{to: b}`: received | `{ok}` |
| `DELETE …/contributions/{id}` | | `{ok}` |

## 14. Spending and exchange rates

**`GET /api/spending?at=`** the person's own month that holds the day `at` (empty: today): from one paycheck to the next
once they said how they are paid, the calendar's until then. **`GET /api/spending?month=`** a calendar month; the answer
is the same without `mine` and `pay`.

```
{
  banks: [{balance: n, id: i, name, sms: b}], by_category: {*: n}, by_need: {*: n}, by_source: {*: n},
  categories: [{name, need}], first_day: date|"",
  items: [{
    account, account_id: i|null, amount: n, bank_moved: b, can_learn: b, category,
    covers: [{label, source, amount: n, kind, ref}], created_at: stamp, day: date, direction, id: i,
    is_subscription: b, label, merchant, need, note, ref_id, ref_kind, source, put_back?: b
  }],
  mine?: {
    from: date, until: date, open: b, by: "month"|"pay", before: date, prev_from: date, after: date|"", due: date|"",
    since: {day: date, name, total: n}|null, months?: [{from: date, until: date}]
  },
  month: month, pay?: {times, ask: b}, prev_total: n,
  skipped: [{
    account, account_id: i|null, amount: n, bank_moved: b, can_learn: b, category,
    covers: [{label, source, amount: n, kind, ref}], created_at: stamp, day: date, direction, id: null,
    is_subscription: b, label, merchant, need, note, reason, ref_id, ref_kind, source
  }],
  today: date, total: n
}
```

`source`: `card` `sms` `budget` `cash` `manual` `loan`. `direction`: `out` or `refund` (counts as minus). `need` can also be
`unsorted`, `category` then `Uncategorised`. `covers` lists the same money recorded elsewhere (counted once). `skipped` are
entries the person took out; `reason` says why. In `mine`, `before` and `after` are days to ask for the neighbours with
`at`; the month before runs from `prev_from` to `before`. `due`: the pay day that passed without its paycheck, so the
month goes on. `since`: spending since the last of several paychecks, when that isn't the one that opened the month.
`months` (only in the running month): all of them, newest first, at most 60. The month's total never includes savings, donations' target or debts.
`by_need` and `by_category` can be below zero: a month with more refunds than spending in one of them.

| Call | Body | Answer |
|---|---|---|
| `POST /api/spending` | `{source: "bank"\|"cash", amount, day, category, merchant, note, account_id, take_off: b, anyway: b}` | `{ok, id, recorded: b, recount_cash: b, same?}` |
| `PUT /api/spending/{id}` | `{category, always: b, note}`; always = for this shop from now on | `{ok, also: i}`; how many others changed |
| `DELETE /api/spending/{id}` | only hand-added ones; `{put_back: b}` when the row said `put_back: true`: the money goes back on the account it came off | `{ok, put_back: b}` |
| `POST /api/spending/{id}/skip` | `{}`: doesn't count | `{ok}` |
| `POST /api/spending/restore` | `{kind, ref}` from the skipped row's `ref_kind`, `ref_id` | `{ok}` |
| `GET /api/spending/{id}/charges` | charges this could be the same as | `{charges: [{amount: n, day: date, id: i, label}]}` |
| `POST /api/spending/{id}/same-as` | `{id}` of the charge | `{ok}` |
| `POST /api/spending/separate` | `{kind, ref}` from `covers` | `{ok}` |

`recorded: false` with `same` = the server thinks it already has it, and saved nothing. Ask; "Add it anyway" sends it
again with `anyway: true` and a new key.

**`GET /api/fx/convert?amount=&currency=&date=&card_id=`** turns a foreign amount into EGP with the card's fee:

```
{
  amount: n, currency, egp: n, estimated: b, fee: n, fee_known: b, fee_percent: n|null, near: b, ok: b,
  rate: n, rate_day: date, source, source_name, total: n
}
```

`GET /api/fx` lists the rates it has. `near: false` = no rate close to that day; say "about".

## 15. Bank SMS

**Sending a message (the phone in the background):** `POST /api/bank-sms/ingest` with `Authorization: Bearer <the SMS
key>`, not the session token, and no `X-Workspace`: the key belongs to one person and one database.

```
{text, received_at: i (when it arrived, milliseconds since 1970), sender, alerts: true}
```

```
{alerts?: [{id: i, level, text, title}], ok: b, status, summary}
```

`status`: `applied` (recorded), `pending` (waits for the person), `ignored` (an offer or notice), `duplicate`,
`discarded` (a one-time code, not kept). Show `summary` as the notification. The same text with the same arrival time is
kept once, so sending again is safe. 401: the key was replaced; ask the person to open the app. Any other 4xx: drop it.
5xx or no answer: keep it and try again.

**`GET /api/bank-sms/senders`** → `{phone_linked: b, senders: [text], own: [text]}`: the only senders the phone may read; `own`
are the ones this person added. `POST {name}` adds one, `DELETE {name}` takes away one of `own`; both answer `{ok, senders, own}`.
A name has up to 11 characters, a short number up to 6 digits, so a person's own number is refused.

**`GET /api/bank-sms`** The whole screen: up to 300 waiting, 80 recorded, 40 ignored.

```
{
  accounts: [{id: i, kind, name, sms_digits}], applied: [Message], banks: [text], hold_unusual: b,
  ignored: [Message], ingest_url, newest_event_at: stamp|"", pending: [Message],
  persons: [{full_name, uid, balance: n}], phone_token: {created_at: stamp, last_used_at: stamp|null}|null,
  reader: {enabled: b, learned: i, queued: i, seconds: n|null, state}, subscriptions: [Subscription],
  token: {created_at: stamp, last_used_at: stamp|null}|null
}
```

After the server part also `iphone_token`, like `token` (the Shortcut's) and `phone_token` (Android's).
`reader.state`: `ready` `reading` `checking` `offline` `missing` (no reader installed) `off`.

On a waiting message: `reason` says why it waits. `ask_whose` = ask who holds that card. `check_reading` = a new kind of
message; show the reading and ask "Is this right?". `choices` and `digit_choices` are the numbers found in the text, for
correcting it. On a recorded one, `sub_doubt` = the bill it was matched with doesn't fit its price or day; `result.sub_maybe`
= the app asks whether it paid that bill. `suggest_uid` = who probably sent the money. `fee`: what InstaPay takes on top of a sent transfer. `plain`: nothing odd about it, the question says enough, so `reason` needn't be shown. `suggest` (InstaPay only): `{about: "debt"|"none"|"own"|"", bills: [{id, name, category, left: what is still to pay}: open ones, money out only], bill: the likely one's id or null (then `about` is "" and `why` is `bill`), uid, why, people: [uid, the likeliest first], typed: [uid: already typed in Debts]}`; `why`: `reference` `name` `name_before` `amount_before` `exact` `settled`. `bank_preview`, `card_preview`: what recording it changes.

| Call | Body | Answer |
|---|---|---|
| `POST /api/bank-sms/paste` | `{text, auto: true, sender}`; up to 200 messages in one text | `{ok, added, applied, waiting, ignored, duplicates, codes: i}` |
| `POST /api/bank-sms/{id}/apply` | see below | `{ok, also_applied: i}` |
| `POST /api/bank-sms/{id}/reading` | `{kind, amount, digits, name}` as written in the message; `ad` or `notice` ignores it | `{ok, ignored?: b}` |
| `POST /api/bank-sms/{id}/ignore`, `/restore`, `/undo` | `{}` | `{ok}` |
| `POST /api/bank-sms/{id}/checked` | `{}`: "I looked, the difference is fine" | `{ok}` |
| `POST /api/bank-sms/{id}/match-bank` | `{}`: set the card to the bank's figure | `{ok}` |
| `POST /api/bank-sms/{id}/update-subscription` | `{}`: take the new price into the budget | `{ok}` |
| `POST /api/bank-sms/{id}/subscription` | `{yes: b}`: whether this charge paid the bill in `result.sub_maybe`; `false` also for the one it was matched with (`result.sub_item_id`): the bill is unpaid again and the app remembers it | `{ok}` |
| `POST /api/bank-sms/{id}/real-amount` | `{amount}`: what a foreign charge really cost | `{ok}` |
| `POST /api/bank-sms/ignore-older` | `{}`: every waiting one older than its account's last check | `{ok, ignored: i}` |
| `POST /api/bank-sms/reader` | any of `{enabled: b, hold_unusual: b, forget: true, read_again: true}` | `{ok, reader}` |
| `POST /api/bank-sms/subscriptions` | `{key, hide: true}` or `{key, amount, name}` to add it to the budget | `{ok}` |
| `POST /api/bank-sms/token` | `{device: "iphone"\|"android"\|"shortcut"}`; a new key ends that device's old one | `{ok, device, token}` |
| `DELETE /api/bank-sms/token` | `{device}` | `{ok}` |

**InstaPay, in or out: the person always says what it is about.** `apply` needs `about`: `debt` (with `uid`), `bill` (with `bill_id`, money out only: it is marked paid), `none` (with `words` if they like, up to 60 letters: the name of the spending) or `own`. `balance` above zero: they owe the user. More than is open (`balance` for money in, `-balance` for money out, when that is above zero and `uid` isn't in `typed`): also `extra`, `debt` (the rest is owed the other way) or `none`. Nothing open: it becomes a new debt. 422 says what is missing. The result has `about`, `fee`, `debt_paid`, `debt_new`, `debt_existing`, `person`.

**While anything waits** (`to_confirm` in `GET /api/dashboard`, or the length of `pending`), show no bank balance, no Free to spend and nothing worked out from them.

`apply` takes `{account_id, remember: b, amount, already: b}` and, when asked for: `holder_uid`, `holder_label` (whose
card), `as: "money"|"person"` with `uid` (money in: a person paying back), `bank_id` and `bank_already` (which account paid
the card). `already: true` = the balance shows this already, so only record it. `remember` = these digits are this account
from now on; `also_applied` says how many others that cleared.

## 16. Loans

**`GET /api/loans`**

```
{
  banks: [{balance: n, id: i, name, sms: b}], cards: [{id: i, name, owed: n}], free_to_spend: n, ok: b,
  period: month, plan: Plan,
  summary: {
    loans: [LoanView + {duplicates: [{where, href, name, amount: n}]}], monthly_due: n,
    monthly_payments: n, next_payoff: {date: month, id: i, months: i, name}|null, riba_ahead: n,
    riba_never_ends: b, riba_owed: n, riba_paid: n, riba_total: n, total_owed: n
  },
  today: date
}
```

**`GET /api/loans/{id}`** also has `history`, `schedule` and `growth` (what a never-ending debt becomes).

```
{
  growth: [{owed: n, years: i}], history: [LoanPayment], loan: LoanView, ok: b, per_day: n,
  schedule: [{balance: n, fees: n, interest: n, payment: n, period: month, principal: n}]
}
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/loans`, `PUT /api/loans/{id}` | the **whole** form every time: `{kind, method, name, lender, principal, annual_rate, months, payment, profit, start_date, paid_months, owed_now, upfront_fee, monthly_fee, late_interest: b, due_day, account_id, card_id, in_disc: b, paid_this_month: b, note}` | `{ok, id}`, `{ok}` |
| `POST /api/loans/preview` | the same form, nothing saved | below |
| `DELETE /api/loans/{id}` | | `{ok}` |
| `POST /api/loans/{id}/pay` | `{kind: "due"\|"extra", amount, period, day, account_id, lower_bank: b, note}` | `{ok, payment_id}` |
| `DELETE /api/loans/payments/{id}` | newest first | `{ok, returned: n, account}` |
| `POST /api/loans/{id}/settle` | `{figure, fee, day, account_id, lower_bank: b, note, preview: b}` | `{ok, total, keep_paying, saved: n}` |
| `POST /api/loans/{id}/balance` | `{amount}`: what the lender says is owed | `{ok}` |
| `POST /api/loans/{id}/counting` | `{on: b}`: counts in Free to spend | `{ok}` |
| `GET /api/loans/plan?extra=&strategy=&riba_first=` | try a plan, nothing saved | `{ok, plan: Plan}` |
| `POST /api/loans/plan` | `{extra, strategy, riba_first: b}` | `{ok, plan: Plan}` |

```
{
  contract: {fees: n, interest: n, months: i, total: n}, duplicates: [{where, href, name, amount: n}],
  loan: LoanView, ok: b
}
```

`duplicates` = this debt seems to be recorded somewhere else too; `href` leads there. Card and overdraft debts are
already in Free to spend, so their payment isn't counted again.

In `POST …/pay`, `amount` left out = what is still due, `period` = an earlier month that has no payment (`missed`), and
`account_id` left out = the loan's own bank, null = no bank of this database. A payment above what is owed, or on a day
that is still to come, is refused. Only the newest entry of a loan can be undone. `preview` and `settle` with
`preview: true` record nothing. The preview of a loan that is here already doesn't know its recorded payments, so its
`owed` and `ends` are those of the first day. `contract.total`, `interest` and `months` are null where it never ends.

## 17. Alerts

`GET /api/alerts/unread` → `{alerts: [Alert], top: Alert|null, unread: i}`: light enough for a check in the background.
Questions about shared debts (section 9) are among the alerts, with an id over 1,000,000,000 and `href` `/debts`; reading and
snoozing them works like any other. They leave the list when they are answered.

**`GET /api/alerts`**

```
{
  alerts: [Alert], auto: [{key, label}], banks: [{id, name}], cards: [{id, name}],
  categories: [{name, need}], free: n,
  guard: {
    ayah: b, from: date, left: n|null, level, limit: n|null, limit_id: i|null,
    pace: {above: b, months: i, spent: n, usual_month: n, usual_so_far: n}|null, period, spent: n, tip,
    unsorted: n, until: date
  },
  history: [Alert], kinds: [{key, label, periods: [text], target, unit, way}],
  let_go: {amount: n, count: i},
  limits: [{
    amount: n, gone: b, id: i, kind, label, level, line: n|null, on: b, period, target, unit, until: date|"",
    value: n|null, warn_at: i, way
  }],
  now: stamp,
  prefs: {
    ayah: b, bills: b, card_full: b, debts: b, due_days: i, goals: b, interest: b, minimum: b, missed: b,
    overdue: b, pace: b
  },
  snoozed: [Alert], suggestions: [{amount: n, key, kind, label, period, target, why}], unread: i,
  waits: [{amount: n, category, created_at: stamp, decided_at: stamp|"", id: i, remind_at: stamp, status, what}]
}
```

Limit kinds: `bank_below` (a bank) · `cash_below` · `savings_below` · `free_below` · `card_available_below` (a card) ·
`card_used_above` (a card, percent) · `category_spend` (a category; `month` or `cycle`) · `wants_spend` (`month` or
`week`, which starts on Saturday) · `single_purchase`. `way`: `floor` `ceiling` `event`. `line` = where the warning
starts. `gone` = the account or category it watched isn't there any more; `value` and `line` are null then.

`guard` is the "Staying in balance" card. `let_go` = wants the person waited on and then skipped.

| Call | Body | Answer |
|---|---|---|
| `POST /api/alerts/{id}/read`, `POST /api/alerts/read-all` | `{}` | `{ok}` |
| `POST /api/alerts/{id}/snooze` | `{days: 0–31}` | `{ok}` |
| `POST /api/alerts/limits` | `{kind, target, period, amount, warn_at: 50–100}` | `{ok, id}` |
| `PUT /api/alerts/limits/{id}` | `{amount, warn_at, on: b}` | `{ok}` |
| `DELETE /api/alerts/limits/{id}` | | `{ok}` |
| `POST /api/alerts/prefs` | any of `prefs`; `due_days` 1 to 14 | `{ok}` |
| `POST /api/alerts/suggestions/dismiss` | `{key}` | `{ok}` |
| `POST /api/alerts/can-buy` | `{amount, category}`, one of `categories`; saves nothing; 422 while bank messages wait | below |
| `POST /api/alerts/waits` | `{what, amount, category}`, one of `categories`: remind me in 24 hours | `{ok, id}` |
| `POST /api/alerts/waits/{id}` | `{status: "bought"\|"skipped"}` | `{ok}` |

```
{
  amount: n, bills: [{amount: n, due: date|"", name, waits: b}], bills_set_aside: n, category,
  checks: [{level, text}], fits_up_to: n, free_after: n, free_before: n, ok: b, pay_day: date,
  safe: n|null, treat: {cost: n, name, planned_date: date, saved: n}, verdict, want: b
}
```

`verdict`: `yes`, `close` (fits, but look at `checks`), `no`. `safe` = the part of Free to spend not meant for anything
yet; null for needs. `bills[].waits` = a card month that isn't taken off yet. `bills_set_aside`
also counts what is left of the month's donation and leaves out the ones that wait, so it isn't the sum of `bills`.

## 18. Reports

**`GET /api/reports?kind=month|cycle&period=2026-12`** (both optional)

```
{
  bills: [{name, due: date, paid: date|"", on_time: b, from}],
  budget: {paid: n, planned: n, rows: [{category, name, paid: n, planned: n}], taken_on: date}|null,
  by_category: [{amount: n, avg: n|null, count: i, name, prev: n|null}],
  by_need: [{amount: n, avg: n|null, count: i, name, prev: n|null}],
  coach: {
    hidden: [i],
    items: [{action, figures: [{label, value}], href, id: i, rule, status, text, title, worked}],
    past: [{text, outcome, period: month}]
  }|null,
  compared: {average_of: i, days: i|null, prev}, end: date, end_is_guess: b, full_period: b,
  good: {figures: [{label, value}], text}|null, good_period, has_spending: b,
  history: [{
    debt: n|null, income: n|null, label, open: b, out: n|null, period: month, riba: n|null,
    savings_rate: n|null
  }],
  kind, kinds: [text], label, merchants: {more: i, rows: [{amount: n, category, count: i, name}]},
  money: {
    bank_fees: n, bills_due: i, bills_on_time: i, debt_end: n|null, debt_new: n|null, debt_start: n|null,
    donations: n, emergency_months: n|null, free_low: n|null, free_low_day: date|null, income: n|null,
    installments_paid: n, left_over: n|null, loan_principal_paid: n|null, monthly_needs: n|null,
    paychecks: i|null, people_owed_end: n, riba_paid: n|null, saved: n|null, savings_end: n|null,
    savings_rate: n|null, savings_start: n|null, spent: n|null
  },
  open: b,
  pace: {
    days: [n], gone: i, left_days: i|null, left_per_day: n|null, length: i, per_day: n|null,
    planned: n|null, prev: [n]|null, prev_label, start: date
  },
  period: month, periods: [{label, open: b, period: month}],
  score: {
    before: i|null, before_label, best: i|null, history: [{label, period: month, score: i|null}],
    parts: [{counted: b, how, key, label, value: n|null, weight: i, why}], period, same_parts: b,
    score: i|null
  }|null,
  spending_link, spent: {amount: n|null, avg: n|null, prev: n|null}, start: date,
  subscriptions: {
    rows: [{amount: n, every, guessed: b, last: date|"", name, planned: b, was: n|null, yearly: n}],
    yearly: n
  },
  today: date, unsorted: {amount: n, count: i}
}
```

- `open` = the period isn't over: compare `pace.days` with `pace.prev` up to the same day, never a part with a whole.
- Someone without a paycheck yet has no cycles: asking for `cycle` then answers with months (`kind`, `kinds`).
- `score` is null until a period is over; `before_label` is only there with an earlier score. It is about the last period
  that is over (`score.period`). `score.score` is null until two parts can be worked out. `parts[].key`: `bills` `plan` `savings` `debt` `emergency`;
  `counted: false` = not enough data; say `why`.
- `coach` is null for old periods; the last one that is over still has it. `items[].status`: `shown` `accepted`
  `dismissed`; `items[].worked` = the month in which advice like it last helped, or `""`; `past[].outcome`: `better`
  `same` `worse`.
- `subscriptions.rows[].every`: `monthly` `yearly`. `was` = the price before, when it changed. `bills[].from`: `loan`
  `installment` `budget`.

| Call | Body | Answer |
|---|---|---|
| `POST /api/insights/coach/{id}` | `{status: "accepted"\|"dismissed"\|"shown"}` | `{ok}` |
| `POST /api/insights/recompute` | `{}` | `{ok, periods: i}` |

## 19. Log

`GET /api/log/{budget|cc|debts|disc|donations|events|savings}`: `{monthly: […], rows: […]}`. Rows come newest first, but
the ones of `savings` oldest first, and `monthly` always has the oldest month first. `budget`, `disc` and `events` hold the
latest 2,000 rows; the months of `disc` and `events` are counted from those.

```
{
  monthly: [{by_type: {*: i}, event_count: i, month: month}],
  rows: [{action, amount: n|null, description, entity_name, entity_type, id: i, logged_at: stamp}]
}
```

```
{
  monthly: [{event_count: i, final_balance: n, month: month}], rows: [LogRow],
  totals: [{entity, net_change: n, tx_count: i}]
}
```

```
{
  monthly: [{event_count: i, month: month, total_checked: n, total_unchecked: n}],
  rows: [{action, amount: n, category, id: i, item_description, item_id: i, logged_at: stamp}]
}
```

```
{monthly: [{month: month, total_credit: n, total_debit: n}], rows: [CardEntry]}
```

```
{
  monthly: [{month: month, total_gave: n, total_got: n}],
  rows: [{amount: n, description, full_name, id: i, txn_date: date, txn_type, uid}]
}
```

```
{monthly: [{month: month, total: n}], rows: [{amount: n, description, donation_date: date, id: i}]}
```

```
{monthly: [{final_balance: n, month: month}], rows: [{amount: n, delta: n, id: i, record_date: date}]}
```

`GET /api/disc-log` → `{log: [LogRow], totals: [{entity, net_change: n, tx_count: i}]}`

## 20. Account, people and databases

`GET /api/account/sessions` → `[{created_at: i, current: b, device, id: i, last_seen: i}]` (seconds since 1970).
`GET /api/account/themes`:

```
{
  current: {c1, c2, c3, ink, mode, ref}, custom: [{c1, c2, c3, id: i, name, ref}],
  presets: [{c1, c2, c3, name, ref}]
}
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/account/theme` | `{theme: "preset:<key>"\|"custom:<id>"}` (a theme's `ref`) | `{ok, theme}` |
| `POST /api/account/themes` | `{name, colors: ["#rrggbb" × 3]}`: background, tint, accent | `{ok, id, theme}` |
| `DELETE /api/account/themes/{id}` | | `{ok}` |
| `POST /api/account/nav` | `{pins: [1 to 3 page keys, "dashboard" always among them]}` | `{ok}` |
| `POST /api/account/language` | `{language: "en"\|"ar"\|"es"}`: the web pages of this person. The app keeps its own choice on the phone and sends `X-Language` | `{ok, language}` |
| `POST /api/account/riba-view` | `{enabled: b}` | `{ok, enabled}` |
| `POST /api/account/password` | `{current, new}`; other devices are signed out | `{ok}` |
| `POST /api/account/recovery-codes` | `{password}`; shown once | `{ok, codes: [text × 8]}` |
| `DELETE /api/account/sessions/{id}`, `DELETE /api/account/sessions` | one device; every device, this one too | `{ok}` |
| `POST /api/account/two-step/start` | `{password}` | `{ok, secret, link, qr}`: the key in groups of 4, an `otpauth:` link that opens an authenticator app, the QR code as SVG |
| `POST /api/account/two-step/confirm` | `{code}` from the authenticator app; turns it on and signs out other devices | `{ok, codes: [text × 8]}`: recovery codes, shown once |
| `POST /api/account/two-step/off` | `{password, code}`; a recovery code works too | `{ok}` |
| `POST /api/account/delete` | `{password}`; the owner can't | `{ok, next}` |
| `GET /api/account/phone` | | the `phone` of `start` (section 3) |
| `PUT /api/account/phone` | `{phone, show?: b}`; `show`: only the owner's switch, whether new people see the number | `{ok}` + the same. A new number has to be confirmed again |
| `PUT /api/account/findable` | `{on: b}`: whether others find this person by number or username | `{ok}` |
| `GET /api/account/blocked`, `DELETE /api/account/blocked/{id}` | people whose questions were stopped | `[{id: i, username}]`, `{ok}` |

**Databases.** `GET /api/workspaces`, `GET /api/invites`:

```
[{
  active: b, created_at: stamp, id: i, invites: [{id: i, invitee_name}], is_owner: b, member_count: i,
  members: [{added_at: stamp, id: i, role, username}], name, owner_id: i, owner_name, role
}]
```

```
[{from_name, id: i, workspace_name}]
```

| Call | Body | Answer |
|---|---|---|
| `POST /api/workspaces` | `{name}`; also becomes the active one | `{ok, id}` |
| `PUT /api/workspaces/{id}` | `{name}` | `{ok}` |
| `DELETE /api/workspaces/{id}` | deletes everything in it | `{ok}` |
| `POST /api/workspaces/{id}/switch` | `{}`: the active one for the web pages | `{ok}` |
| `POST /api/workspaces/{id}/members` | `{username}`: invite | `{ok, message}` |
| `DELETE /api/workspaces/{id}/members/{user_id}`, `…/invites/{id}` | | `{ok}` |
| `POST /api/invites/{id}/accept`, `/decline` | `{}` | `{ok}` |

**People** (owner and admins only). `GET /api/users`, `GET /api/users/log`:

```
[{
  can_manage: b, created_at: stamp, id: i, is_admin: i, limit: i|null, max_workspaces: i, owned: i, role,
  status, username, two_step: i, phone, phone_confirmed: i, phone_code
}]
```

```
[{action, actor, at: i, target}]
```

`role`: `owner` `admin` `user`. `status`: `pending` `active` `suspended`. `two_step`: 1 = uses it.
`POST /api/users/{id}/approve`, `/reject`, `/suspend`, `/restore` `{}`; `PUT …/limit {max_workspaces}`;
`approve` also takes `{phone_confirmed: true}`, and `POST …/phone {}` does the same later: their WhatsApp message with `phone_code`
came from that number. `POST …/role {role, password}`; `POST …/reset-link {password}` → `{ok, url}` (one day); `DELETE /api/users/{id} {password}`.
`POST /api/users/{id}/two-step-off {password}`: for someone who lost their phone and codes; signs them out everywhere.
`PUT /api/users/two-step {on: b}`: everyone must use it; only the owner may.

## 21. Files

CSV: `GET /api/export/{dashboard|cc|budget|debts|donations|savings|disclog|loans|bucketlist}` and
`GET /api/export/reports?kind=&period=`. JSON: `GET /api/insights/export`. Zip: `GET /api/account/export`, everything the
person owns: each database as an SQLite file and as CSV, 10 times an hour at most. Download with the token to a temporary file, open the share sheet, then delete the file.

## 22. Currencies, savings accounts, certificates, banks

Added 2026-12-25; how it works: [money.md](../modules/money.md). An older server answers 404 here: hide these pages then.

**`GET /api/currency`**

```
{
  ok: b, main, notes: [n], locked: b,
  choices: [{code, name, rate: n|null, sell_rate: n|null, rate_day: date|null, rate_from}],
  needs_rate: [{id: i, name, currency}]
}
```

`main` names every total. `notes` are its banknotes and coins. `rate` is what one is worth, `sell_rate` what buying one costs.
`needs_rate`: accounts that count as 0 until someone types a rate. `locked: true` = amounts are recorded already.
`POST {main}` changes it; when `locked` it answers 422 with `needs_rename: true` and a sentence. Show that, and after a yes send
`{main, rename: true}` with a new key. **Nothing is ever converted,** only the name changes.

**Bank accounts.** `balance` is in the account's `currency`; `in_main` is what that comes to (null without a rate), `counted` the
part that is in Free to spend. Send `currency`, `fx_rate` (0 = the published one), `is_savings`, `counts_in_disc`,
`account_number` and `hotline` with the other fields of `POST` and `PUT /api/accounts`; a field left out stays as it is. A new savings account is out of Free to spend until the person switches it on.
Cards are in the main currency only.

**A budget price in another currency:** `{currency, foreign_amount, fx_rate}` in place of `amount`, `fx_rate` 0 = the published
one. `amount` stays in the main currency and follows the rate until it is paid. To go back send `{currency: "", amount}`.

**Free to spend below zero** (`disc`, `free`): say what is missing ("Short by", in red), never "Free to spend" over a minus. **A card over
its limit** has an available credit below zero and `over_limit: true` in the overview: show the minus.

**`coming`** (in `GET /api/dashboard`, `/api/budget` and `/api/next-month`): the interest that certificates still pay, for the plans. It may be missing on an older server.

```
Coming = {
  until: date, total: n, this_cycle: n, free_then: n,
  rows: [{certificate_id: i, name, account_name, currency, day: date, amount: n, donation: n, net: n|null, by_itself: b, counts: b, this_cycle: b}],
  ends: [{certificate_id: i, name, account_name, currency, day: date, amount: n, plan, plan_label}]
}
```

`amount` and `donation` (the share the person gives) are in the row's `currency`; `net` is what is left of it in the main one. `counts: false` =
it won't be in Free to spend: no exchange rate, or an account that is kept out of it. `total` is every row that counts, `this_cycle` those before the next paycheck,
`free_then` Free to spend with these. **Free to spend now stays the big figure;** say the later one under it, with its day. `ends` is money that comes back or
renews: show it, never count it. In next month's answer `expenses_needed` is less by `total` already.

**`GET /api/certificates`**

```
{
  ok: b, today: date, main, riba_view: b, about: {links: [{label, url}], text}|null,
  certificates: [Certificate], donation_percent: n,
  totals: {count: i, principal: n, interest_received: n, interest_left: n, without_rate: i, this_month: Brings, this_year: Brings},
  accounts: [{id: i, name, currency, sms: b}], currencies: [text], payouts: [{key, label}], endings: [{key, label}]
}
Certificate = {
  id: i, name, bank, number, account_id: i|null, account_name, currency, principal: n, rates: [n], rate_now: n,
  payout, payout_label, term_months: i, started_on: date, maturity: date, days_left: i, matured: b, status, ended_on,
  at_maturity, at_maturity_label, note, renewed_from: i|null, created_at: stamp, payments: [Payment], next_payment: Payment|null,
  overdue: i, payouts: [the ones that came], total_interest: n, interest_received: n, interest_left: n,
  in_main: n|null, received_in_main: n|null, left_in_main: n|null,
  auto_add: b, adds_itself: b, waits_a_day: b, donate: b, listening: b, ends_soon: b, this_month: Brings, this_year: Brings
}
Payment = {due_on: date, amount: n, paid: b, payout_id: i|null, received: n|null, by_itself: b, auto: b, from_message: b}
Brings = {received: n, to_come: n, total: n, days: [date still to come]}
```

**Interest goes into the account by itself** on its day, when `adds_itself` (`auto_add` is on, and an account in the same currency is chosen).
With `waits_a_day` that account gets bank messages: the server waits one day for the bank's own message, and `listening` is true on that day.
`overdue` counts only the payments the person has to record. A payment with `auto` was added by itself, one with `from_message` was recorded by a bank
message: take that back on the message, not here. `ends_soon` = its last month: ask what comes next, and send `PUT {at_maturity}`
(`renew_principal`, `invest` or `withdraw`).

`rates` has one rate, or one for each year. `about` is a checked religious text: show it whole and unchanged, or not at all.
`sms: true` = that account's balance follows the bank's messages, so suggest not to raise it here as well.

| Call | Body | Answer |
|---|---|---|
| `POST /api/certificates` | `{name, bank, number, account_id, currency, principal, rate or rates, payout, term_months: i, started_on, at_maturity, note, auto_add: b, donate: b}`; `past_received: true` = the interest due until today came already; `preview: true` saves nothing | `{ok, id}` or `{ok, preview}` |
| `PUT /api/certificates/{id}`, `DELETE` | the same fields, only what changes; deleting leaves balances as they are | `{ok}` |
| `POST /api/certificates/{id}/payout` | `{amount, day, due_on, account_id, note}`: interest that came. An `account_id` also raises that balance. `{all_due: true}` records every one that was due and moves no balance | `{ok, recorded?: i}` |
| `DELETE /api/certificates/payouts/{payout_id}` | takes one back, the balance too; it doesn't go in by itself again | `{ok}` |
| `POST /api/certificates/{id}/end` | `{how: "withdraw"\|"invest"\|"renew_all"\|"renew_principal", amount, day, account_id, rate or rates, term_months}`; renewing makes a new certificate, `invest` raises the savings of the Life page | `{ok, id: i\|null}` |

**`GET /api/overview/banks`** (not `GET /api/banks`, the bank list): everything by bank, most money first.

```
{
  ok: b, main, riba_view: b,
  banks: [{
    name, full_name, name_ar, hotline, have: n, owe: n,
    accounts: [{id: i, name, product, account_number, balance: n, currency, rate: n|null, in_main: n|null, counted: n,
                counts_in_free: b, is_savings: b, debit_cards: [text], hotline, last_verified: date|""}],
    cards: [{id: i, name, account_number, digits: [text], limit: n, available: n, owed: n, due: n, over_limit: b, hotline,
             last_verified: date|""}],
    loans: [{id: i, name, owed: n, payment: n, due_date: date, months_left: i, ends: month, riba: b}],
    certificates: [{id: i, name, account_name, currency, principal: n, in_main: n|null, rate_now: n, payout_label,
                    maturity: date, days_left: i, matured: b, next_payment: Payment|null}]
  }],
  totals: {accounts: n, savings: n, certificates: n, have: n, cards_owed: n, cards_available: n, loans_owed: n, owe: n}
}
```

**`GET /api/report/full`** The one-page report, which only reads: `free`, `have`, `owe`, `net`, `today`, and `cash`, `cards`,
`bank_debts`, `people`, `certificates`, `installments`, `bills`, `donation`, each with its rows (shapes as above) and totals.

**Riba wording** is each person's choice (`riba_view`). Off: the same figures, called interest, with no Arabic word, no "riba
first" and no religious text. A loan's `interest` says that it carries interest; `riba` is that and the person sees it so. Ask
once, while `riba_asked` is false.

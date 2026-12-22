# Success data

What the Reports page works out about each month and each paycheck cycle, and what is kept to make later advice better. Code: `features/insights.py` (facts, score, memory) and `features/reports.py` (comparisons, advice). `schema_version` is 1; raise it when a field changes meaning.

**Privacy.** All of it is in the workspace's own database. Nothing is sent anywhere, joined with other users or pooled. People who share a database share this too. *All data (JSON)* on the Reports page (`GET /api/insights/export`) downloads it.

**Rules**
- A figure that can't be known is `null`, never 0.
- Facts are worked out from the source rows, so running it again gives the same rows, and a late correction to an old month corrects that month. `POST /api/insights/recompute` starts over. Periods up to 36 back are worked out.
- Only closed periods are stored.
- Amounts are EGP. Days are `YYYY-MM-DD`.

## `month_facts`: one row per closed period

Key: `kind` (`month` = calendar month, `cycle` = from the first applied paycheck of a budget cycle to the day before the next one's) and `period` (`YYYY-MM`). Columns that start with `json_` lose that prefix in the export; `json_score` is exported as `score_details`.

| Field | Meaning |
|---|---|
| `schema_version`, `computed_at` | Version of these definitions; when the row last changed |
| `start_day`, `end_day`, `days` | The period, both days included |
| `full_period` | 1 = spending was recorded from its first week, so it can be compared |
| `income`, `paychecks` | Paychecks recorded and not undone, by the day they were recorded. `null` before the first paycheck ever, 0 in a later period without one. Other money in isn't income |
| `spent` | Net spending in the ledger (`spending` table), refunds taken off. `null` = nothing recorded |
| `spent_need`, `spent_want`, `spent_unsorted` | The same, by kind. `unsorted` = no category |
| `spent_subscriptions` | The part marked as a subscription |
| `json_by_category` | `{category: amount}` |
| `savings_start`, `savings_end` | Savings balance the evening before the period, and at its end. The off-record backup fund and assets are never included |
| `saved` | `savings_end - savings_start`. `null` when no balance was known before the period: the first balance typed isn't money saved |
| `savings_rate` | `saved / income`, `null` without income |
| `planned` | Budget total of the period without savings items, from `month_plans` |
| `plan_used` | `spent / planned`. 1.1 = 10% over |
| `bills_due`, `bills_on_time` | Bills whose due day was in the period and has come, and how many were recorded as paid by then |
| `json_bills` | `[{name, due, paid, on_time}]`, `paid` '' = never recorded |
| `debt_start`, `debt_new`, `debt_end` | Owed on loans the evening before, first balance of loans added in the period, owed at the end. `null` = no loan by then |
| `loan_principal_paid` | Paid back on loans, without interest and fees (those are spending). Card and overdraft debts are left out: their charges were the spending |
| `riba_paid` | Interest part of loan payments. The profit of a sale (murabaha) isn't included |
| `people_owed_end` | What the user owed other people (Debts) at the end |
| `bank_fees` | Fees recorded on the Accounts page. They are also inside `spent` |
| `donations`, `installments_paid` | Recorded in the period. Neither is inside `spent`. A card plan's month counts when it was billed |
| `left_over` | `income - spent - donations - installments_paid - loan_principal_paid - saved`. `null` without income or spending |
| `monthly_needs` | Average needs over the last 2 or 3 full periods, per 30.44 days |
| `emergency_months` | `savings_end / monthly_needs` |
| `free_low`, `free_low_day` | Lowest logged "Free to spend" and its day. `null` when nothing changed it |
| `alerts_exceeded` | Alerts about a limit that was passed (`alerts` rows with key `limit:*` and top level `exceeded`), by the day the alert began. `null` before the first alert ever |
| `score`, `json_score` | The progress score and its parts, below |

**Which bills are known:** loan payments, installments paid straight from the bank (from the day they were added), and budget items with a billing day (from the day the app first kept them). Credit card statements aren't.

## Progress score, 0 to 100

| Part | Weight | 100 | 0 |
|---|---|---|---|
| Bills on time | 25 | all on time | none |
| Spending within plan | 25 | at or under the plan | 1.5 times the plan |
| Savings | 20 | 20% of income or more | nothing added |
| Debt going down | 15 | loans went down | loans went up (50 = same) |
| Emergency fund | 15 | 3 months of needs | none |

`score = sum(value × weight) / sum(weights counted)`. A part that can't be measured is left out and named, with the reason. With fewer than two parts there is no score. It is compared only with the user's own earlier scores. The weights and the 20% and 3-month marks are choices of this app, not a standard.

## `month_plans`: the budget a period had

`kind`, `period`, `taken_on`, `planned`, `items_json` (`id, name, category, amount, billing_day, need`). The budget only knows today's plan, so this is the one table that **can't** be worked out again. It is updated on the first request of each day and when Reports opens, for the open month and cycle only. Changes made after the last visit of a period aren't in it.

## `coach_actions`: advice and what came of it

One row per suggestion per open period.

| Field | Meaning |
|---|---|
| `rule`, `subject` | Which advice, about what (a category, loan or subscription) |
| `kind`, `period` | The open period it was shown in |
| `text`, `figures_json` | What the user read, and the figures it came from |
| `metric`, `better`, `baseline` | The fact that tells if it helped (`category:X` = spending on X; `bills_late` = due minus on time), which way is better, and its value when first shown |
| `status` | `shown`, `accepted`, `dismissed`; `shown_at`, `decided_at` |
| `outcome`, `outcome_value`, `outcome_period` | That fact in the first closed period that began after it was shown: `better`, `same` (within 5%) or `worse` |

**How it is used.** Each rule gets a factor of `2 × (helped + 1) / (tried + 2)` from accepted and measured advice, times 0.6 for each dismissal since the last accepted one, kept between 0.3 and 1.8. It moves advice up or down the list. Urgent loan advice ignores it. An outcome shows what happened next, not that the advice caused it.

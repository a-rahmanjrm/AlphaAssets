# llm: bank message reader (branch `llm`)

**What:** a tiny model on the server reads every bank SMS. CIB rules still record figures at once; the model then adds tags. Any other bank: model reading, checked against the text, first of each shape confirmed with one tap, later ones automatic (also with the model offline). Merged with go-live (auth, banks, loans, spending).

## Files
- `llm_reader.py` (new): prompt, GBNF, HTTP client, `validate()`, shapes, bank names. No DB.
- `features/sms_reader.py` (new, first in MODULE_NAMES): migration, queue, shapes table, monthly charges.
- `app.py` BANK SMS: `_WorkspaceLock`, `_sms_read_now`, `_sms_find_account`, `_sms_use_event`, `_sms_take_reading`, `_sms_learn`, `_SmsReader` (thread), `_sms_shift_later_figure`, `_sms_find_subscription`, `_sms_subscriptions`, new routes.
- `bank_sms.py`: `is_security_code`, `cut` (1,000 chars), bounded patterns, 3-6 digit numbers, second refund format, `.93`. Renamed: `_base`→`empty_event`, `_stamp`→`make_stamp`, `_hyphen_stamp`→`dashed_stamp`.
- `db_manager._bank_message_dict`: adds `reader`. `features/spending.py`: GAP_DESCRIPTIONS has the new wording ("Matched the bank's available limit (SMS)").
- `templates/bank_sms.html`, `static/features/bank_sms.css`, `docs/bank-sms-events.md`, `deploy/llm/`, `tests/test_sms_reader.py`, `tests/fake_llama.py`.

## Schema (per workspace)
`bank_messages` + `sender, reader_state ('' queued done failed off), reader_json, reader_tries, reader_auto`; table `sms_shapes(bank, hash, shape_json, account_id)`; settings `sms_reader_enabled`, `sms_subscriptions_dismissed`.

## Routes
POST `/api/bank-sms/<id>/reading` (user says what it is), `/<id>/checked` (dismiss a flagged difference), `/api/bank-sms/reader` (`enabled`, `read_again`, `forget`), `/api/bank-sms/subscriptions` (`key`, `hide`|`amount`). `/<id>/apply` takes `holder_uid`, `holder_label`. Ingest takes `sender`; may answer `discarded`. GET list adds `reader`, `subscriptions`, `banks`.

## Settings for the service
`WFA_LLM_URL` (default http://127.0.0.1:8081, empty = none), `WFA_LLM_TIMEOUT` (480 s), `WFA_SMS_WORKER=0` turns the thread off (tests). One web process only: locks and thread are per process.

## Untested
Real model accuracy and speed on the real PC. No weights were available. `deploy/llm/llm_selftest.py` measures both there.

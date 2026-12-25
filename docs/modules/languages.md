# Arabic and Spanish

Added 2026-12-25. Code: `features/languages.py`, `static/i18n.js`, dictionaries `static/i18n/ar.js` and `es.js`; tests `test_languages.py`, `test_native_languages.py`.

**Everything is written in English in the code,** and said in the person's language at the end. The browser does it for the pages, before a text is painted (`static/i18n.js`, loaded by `base.html` only when the page isn't in English). The server does it for answers to the phone app, which asks with `X-Language: ar` or `es` (`in_their_language`, before the `ETag`). Both follow the same rules: change them together, `test_the_browser_says_the_same` compares them. The native app has its own texts in `res/values-ar` and `values-es`.

**A new or changed sentence** needs a line in both dictionaries: `"English with {} for a figure or a name": "translation with {1}, {2}"`. Where Arabic counts (2 days, 3 days, 11 days), the translation holds four forms, `"two~few~many~other"`, and the first figure picks one. Without a line the sentence stays English as a whole: half a sentence says less than none. Look at the page in both languages after adding one.

**What stays as it is:** digits 0 to 9 and `EGP 1,250.00`; names people typed; bank messages; what the app works with (`category`, `kind`, `status`). The categories and the marriage list are kept in English in the database and said when shown; a marriage name the phone sends back is turned into English again (`wedding_name`). `translate="no"` keeps an element out.

**Which answers are translated:** the keys in `READ`, every `…_label`, `READ_IF_WORDS` only when there is a space in it, and what is inside `READ_INSIDE` and `OWN_NAMES`. A new key with a sentence in it goes there.

**Religious texts, the privacy policy and the terms stay in English** until someone who knows them has checked a translation (`WHOLE`, `LEGAL`). Never add them to a dictionary before that.

**Which language a page has:** the person's choice (`users.language`, set on the Account page), else this browser's cookie, else what the browser asks for, else English. The phone app has a choice of its own, on the phone.

**Known gaps:** a name with a comma that a person typed can be translated in part on the web.

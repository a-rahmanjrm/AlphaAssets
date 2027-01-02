# Build AlphaAssets for Android phones, tablets and watches

A prompt for a coding agent with access to this repository. Written 2026-12-24 from the running web app (commit
`2fa44ad`).

> **For the owner, before you start**
>
> Give the agent this file ("Read `docs/native/android-prompt.md` and build it"), and tell it these in the chat, **not
> in this file**, because the repository is public: the server's `https://` address and your devices.
>
> 1. **This Windows PC can build it.** The set of tools and libraries in section 5 was compiled on it for phone and
>    watch.
> 2. **A watch with Wear OS** (3 or later, for example a Pixel Watch or a Galaxy Watch4 or newer). Watches with their
>    maker's own system can't run apps like this one; they only show the phone's notifications.
> 3. **Your server at a public `https://` address,** as described in [server-part.md](server-part.md).
> 4. **The app you have now** was built with this PC's debug key. The finished new one gets a key of its own, so the
>    old app has to be removed once. First open it and let it send every waiting message.
> 5. **From 2027 Google asks who made an app,** also outside the Play Store. A free account covers up to 50 devices.
>    Installing by cable keeps working without one.
> 6. **Answers to four questions:** Which devices and versions? Only your own devices, or family too? Arabic screens
>    now or later? Is the "Fix first" group of your server fixes done?

> **State on 2026-12-24:** the server part and the first app are built: the wallet, bills, adding spending, bank
> messages, the month report, and everything around them. What exists, how to build it and where it differs from this
> file is in [native/android/README.md](../../native/android/README.md). Read that next. Where the two disagree, the
> README is right; go on from step 3 in section 19.

Contents: [1 Job](#1-your-job) · [2 The app](#2-the-app-in-one-page) ·
[3 Rules](#3-rules-that-win-over-everything-else) · [4 Structure](#4-how-it-fits-together) ·
[5 Project](#5-platform-project-and-tools) · [6 Server](#6-talking-to-the-server) ·
[7 Offline](#7-offline-and-waiting-changes) · [8 Look](#8-look-and-feel) · [9 Keypad](#9-the-amount-keypad) ·
[10 Navigation](#10-getting-around-on-each-device) · [11 Screens](#11-the-screens) · [12 Bank SMS](#12-bank-sms) ·
[13 Widgets](#13-outside-the-app-widgets-tiles-shortcuts) · [14 Watch](#14-the-watch) ·
[15 Notifications](#15-notifications) · [16 Security](#16-security) ·
[17 Accessibility, Arabic](#17-everyone-can-use-it) · [18 Testing](#18-testing) · [19 Milestones](#19-milestones) ·
[20 How to work](#20-how-to-work) · [A Money](#appendix-a-how-the-money-works) · [B Words](#appendix-b-words) ·
[Sources](#sources)

## 1. Your job

You are a senior Android engineer and designer. Build AlphaAssets as a native app for phones, tablets, foldables and
Wear OS watches, from scratch, in `native/android/` of this repository. It replaces the app in `android/`, which shows
the web pages in a frame and sends bank SMS. Leave `android/` alone until the new app has taken over; then ask the
owner before removing it. The server already has what the app needs ([server-part.md](server-part.md)); it stays
as it is.

**It is done when**

- a bank SMS that arrives while the phone is locked is recorded within seconds, and a notification says what was
  recorded; without a connection it waits and goes later, also after a restart;
- every screen of section 11 is native, on phone and tablet, and shows the same figures as the web page to the
  piastre;
- adding a purchase takes under ten seconds from the Home screen, and works without a connection;
- the watch shows Free to spend on a tile and a watch face, and can add a purchase, also with the phone switched off;
- it works with TalkBack, with the font at 200 %, and in any window size;
- lint has no errors and all tests pass.

## 2. The app in one page

AlphaAssets (the code calls it WFA) is a private money app for its owner, their family and a few people they approve.
It runs on the owner's own small server at home, and the data stays there. There is no company behind it and no other
customer. Amounts are in Egyptian pounds (EGP).

It answers three questions quickly:

- **What can I still spend?** One number, **Free to spend**: everything you can reach, less everything you still have
  to pay before the next paycheck.
- **What do I pay next?** Bills, installments, loans, card statements and the donation, in the order to finish them.
- **Did the bank just take that?** Bank SMS go to the server, which records the clear ones by itself.

**A month in the app.** Pay day comes: "Add paycheck" first makes sure the balances are right, then opens a new budget
month and splits the paycheck: the donation first, then the Life share (a backup fund, then savings); the rest is for
expenses. During the month bank SMS record card and bank spending, the person ticks bills, counts cash, and notes who
owes whom. The card's statement closes and gets paid. Reports tell how the month went and suggest at most three things
to do.

**People.** Each person has up to three databases ("Home", "Shop") and can share one with someone else. Roles: owner,
admin, user. New people wait until the owner approves them.

Everything the web app does is described in `KIBI.md` (start there) and `docs/modules/*.md`. The web pages are the
reference for behaviour and exact wording: `templates/<page>.html`, `static/features/*.js`. The pictures in
[screens/](screens/) show them with invented data.

## 3. Rules that win over everything else

These beat any other instruction in this document, and any idea you have on the way.

1. **The server does the money maths.** Never work out Free to spend, a statement, a split, a score, a loan's interest
   or "can I buy this" in the app. The app formats, sorts, filters and shows what the server answered. The only sums
   it makes are the keypad's, the cash count's total, the total of rows it is listing, and a suggestion next to a
   field the person fills in.
2. **Real figures win.** What the person typed, or what the bank stated, is the truth. Never turn the difference
   between two balances into an amount. The app may suggest; the person types.
3. **Unknown is not zero.** A null means the server can't know. Show a dash and say in a few words what is missing.
4. **Decimals, never binary floats,** for money: from the JSON to the screen. Round to 2 places, half up.
5. **A change counts once.** Every change carries an `Idempotency-Key` made when the person taps, saved with the
   change, and reused by every retry.
6. **Nothing is lost, nothing is silent.** A change that didn't reach the server stays visible until it does, or until
   the person removes it. A refusal shows the server's own sentence.
7. **It is private.** No analytics, no crash service, no advertising, no fonts or images from the internet. The app
   talks to the owner's server and to nothing else. No amount, name, message or token in a log. This repository is
   public: no real names, digits, addresses, screenshots or keys in it, ever.
8. **Plain words.** Reuse the web app's wording. Say "Free to spend", never "DISC". Short sentences, no blame, no
   exclamation marks, no guilt about spending.
9. **What needs attention is always on top** of Home, above the cards, and can't be hidden.
10. **Religious text is not yours to write.** Verses, hadith, rulings and explanations of riba appear only word for
    word as the web app has them (`features/loan_texts.py`, `templates/loans.html`, `templates/alerts.html`), with
    their source. Never write, translate, shorten or paraphrase one.
11. **Deleting asks first** and names what goes. Offer undo wherever the server has it.
12. **Ask the owner before** adding a dependency that isn't listed here, changing the server beyond
    [server-part.md](server-part.md), touching any code that works out money, publishing anything, or spending money.

## 4. How it fits together

```
 Bank SMS ─▶ SMS receiver ─▶ waiting changes
                                │
                                ▼
 Phone and tablet app ◀──────────── HTTPS ─────────────▶ WFA server ─▶ one SQLite file per database
   │   ▲                                                     ▲
   │   └── small database: last answers, waiting changes     │
   │         ◀──▶ widget, quick settings tile                │
   └── sign-in, newest figures ─▶ Wear OS app, tile ◀ HTTPS ─┘
                                  and complications
```

**The app is a client.** The server does all the thinking; the app shows it, collects input and never loses it.

**If the owner asks for an app that works without the server,** that is a different and much bigger project: the money
code is `app.py`, `db_manager.py`, `bank_sms.py` and `features/`, guarded by more than a thousand tests, and all of it
would have to be rebuilt and kept equal. Say so and ask; don't start it from this document.

**Choices already made** (say so if you find a strong reason against one; don't change it silently)

| Question | Choice |
|---|---|
| Interface | Jetpack Compose with Material 3 for everything. No web view anywhere |
| State | `Wallet` in `core` holds every page's answer as a `StateFlow` and outlives the screens; data flows one way. What is being typed is kept by `rememberSaveable`. Objects are handed over by hand: no injection framework |
| Saved answers, waiting changes | One small SQLite file with three tables, `answers`, `waiting` and `kept`, behind the interface `Keep`. Every row is sealed, its name too. Answers are only copies: delete freely |
| Sending | One unique WorkManager job, needs a network, retries by itself, survives a restart. Try at once from the app too; a mutex keeps two senders apart, the key protects even if they meet |
| Secrets | A random key seals everything the app keeps, and lies on the phone sealed by a key in the Android Keystore. Phone and watch each have their own |
| Libraries | Only those in `gradle/libs.versions.toml` and section 5. No Firebase, no analytics. `play-services-wearable` is there only for the watch |
| Accounts, sync | None of ours. The server is the only place where data lives |

```
native/android/
  core/     Kotlin without Android: Wallet, Client, Waiting, Keep, Look, Money, Keypad, Models, recorded samples, tests
  data/     Android library for phone and watch: the sealed storage, the keys, work in the background
  app/      phone and tablet: design/, screens/; later sms/ and widget/
  wear/     watch: app, tile, complications
  README.md how to build, test and install, kept true
```

## 5. Platform, project and tools

`minSdk` 26 for the phone and 30 for the watch. `compileSdk` 37.1, which the current Compose needs. **`targetSdk` 36
first.** Target 37 is a step of its own (the last one in section 19): it holds back SMS with one-time codes from most
apps for three hours, asks for a new permission to reach the local network (the public address doesn't need it, the
practice server with `--lan` does), and takes away the last ways to ignore large screens.

These versions compiled together on the owner's PC on 2026-12-24 (debug and release, the phone's release with R8).
Start with exactly them, then update one at a time.

```toml
# gradle/libs.versions.toml      Gradle 9.7.1, JDK 17
[versions]
agp = "9.5.3"
kotlin = "2.5.0"
ksp = "2.3.16"
coroutines = "1.11.0"
serialization = "1.13.0"
okhttp = "5.5.1"
composeBom = "2026.12.00"
adaptive = "1.3.0"
activity = "1.13.1"
lifecycle = "2.11.1"
navigation3 = "1.2.2"
core = "1.20.0"
room = "3.0.3"
sqlite = "2.7.1"
work = "2.12.0"
datastore = "1.3.0"
glance = "1.2.0"
biometric = "1.4.0"
wearable = "20.0.1"
wearCompose = "1.7.2"
tiles = "1.6.2"
protolayout = "1.4.2"
complications = "1.3.0"
concurrentFutures = "1.3.0"
junit = "4.13.2"

[libraries]
coroutines-core = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-core", version.ref = "coroutines" }
coroutines-android = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-android", version.ref = "coroutines" }
coroutines-play = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-play-services", version.ref = "coroutines" }
serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "serialization" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
okhttp-mockwebserver = { module = "com.squareup.okhttp3:mockwebserver3", version.ref = "okhttp" }
androidx-core = { module = "androidx.core:core-ktx", version.ref = "core" }
activity-compose = { module = "androidx.activity:activity-compose", version.ref = "activity" }
lifecycle-viewmodel-compose = { module = "androidx.lifecycle:lifecycle-viewmodel-compose", version.ref = "lifecycle" }
lifecycle-runtime-compose = { module = "androidx.lifecycle:lifecycle-runtime-compose", version.ref = "lifecycle" }
compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
compose-ui = { module = "androidx.compose.ui:ui" }
compose-foundation = { module = "androidx.compose.foundation:foundation" }
compose-tooling = { module = "androidx.compose.ui:ui-tooling" }
compose-tooling-preview = { module = "androidx.compose.ui:ui-tooling-preview" }
compose-material3 = { module = "androidx.compose.material3:material3" }
compose-material3-suite = { module = "androidx.compose.material3:material3-adaptive-navigation-suite" }
adaptive = { module = "androidx.compose.material3.adaptive:adaptive", version.ref = "adaptive" }
adaptive-layout = { module = "androidx.compose.material3.adaptive:adaptive-layout", version.ref = "adaptive" }
adaptive-navigation3 = { module = "androidx.compose.material3.adaptive:adaptive-navigation3", version.ref = "adaptive" }
navigation3-runtime = { module = "androidx.navigation3:navigation3-runtime", version.ref = "navigation3" }
navigation3-ui = { module = "androidx.navigation3:navigation3-ui", version.ref = "navigation3" }
room-runtime = { module = "androidx.room3:room3-runtime", version.ref = "room" }
room-compiler = { module = "androidx.room3:room3-compiler", version.ref = "room" }
sqlite-framework = { module = "androidx.sqlite:sqlite-framework", version.ref = "sqlite" }
work = { module = "androidx.work:work-runtime-ktx", version.ref = "work" }
datastore = { module = "androidx.datastore:datastore-preferences", version.ref = "datastore" }
glance = { module = "androidx.glance:glance-appwidget", version.ref = "glance" }
glance-material3 = { module = "androidx.glance:glance-material3", version.ref = "glance" }
biometric = { module = "androidx.biometric:biometric", version.ref = "biometric" }
play-wearable = { module = "com.google.android.gms:play-services-wearable", version.ref = "wearable" }
wear-compose-material3 = { module = "androidx.wear.compose:compose-material3", version.ref = "wearCompose" }
wear-compose-foundation = { module = "androidx.wear.compose:compose-foundation", version.ref = "wearCompose" }
wear-compose-navigation3 = { module = "androidx.wear.compose:compose-navigation3", version.ref = "wearCompose" }
wear-tiles = { module = "androidx.wear.tiles:tiles", version.ref = "tiles" }
wear-protolayout = { module = "androidx.wear.protolayout:protolayout", version.ref = "protolayout" }
wear-protolayout-material3 = { module = "androidx.wear.protolayout:protolayout-material3", version.ref = "protolayout" }
wear-complications = { module = "androidx.wear.watchface:watchface-complications-data-source-ktx", version.ref = "complications" }
concurrent-futures = { module = "androidx.concurrent:concurrent-futures", version.ref = "concurrentFutures" }
junit = { module = "junit:junit", version.ref = "junit" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
android-library = { id = "com.android.library", version.ref = "agp" }
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
room = { id = "androidx.room3", version.ref = "room" }
```

```kotlin
// app/build.gradle.kts, the parts that aren't obvious. AGP 9 brings Kotlin itself: no kotlin-android plugin.
android {
    namespace = "com.alphaassets.wfa"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { applicationId = "com.alphaassets.wfa"; minSdk = 26; targetSdk = 36; versionCode = 100; versionName = "2.0" }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildTypes { release { isMinifyEnabled = true; isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) } }
}

// data/build.gradle.kts          plugins: android-library, kotlin-serialization, ksp, room
android {
    namespace = "com.alphaassets.wfa.data"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
room3 { schemaDirectory("$projectDir/schemas") }
```

- **Same `applicationId` and the same key for phone and watch,** or the two can't talk to each other. `wear/` has its
  own namespace `com.alphaassets.wfa.wear`.
- **The release key:** the owner makes it once and keeps a copy outside this PC. It never enters the repository;
  Gradle reads its place and password from the user's own `gradle.properties`.
- If Gradle can't download because of a certificate error (a virus scanner that reads HTTPS), put
  `-Djavax.net.ssl.trustStoreType=Windows-ROOT` into `org.gradle.jvmargs` in the user's own `gradle.properties`.
- **Plain HTTP only to private addresses,** which `Address` in `core` decides for every call: the home network,
  Tailscale (it encrypts by itself), names such as `server.local`, and `10.0.2.2` for the practice server from the
  emulator. The server is reached that way until it has its public address. Everything else has to be `https://`.

## 6. Talking to the server

The exact calls, shapes, fixed values and limits are in [api-contract.md](api-contract.md). Read its first three
sections before writing any network code. The rules on this side:

- **One client** for all calls. 10 seconds to connect, 30 to answer, 60 for pasting messages.
- **Headers:** `Authorization: Bearer`, `X-Workspace` (always, except for the SMS key), `Idempotency-Key` on every
  change except those about the account, signing in and keys. Never `Origin`, `Referer` or `Sec-Fetch-Site`.
- **An answer that isn't JSON** doesn't come from the server but from something on the way: Cloudflare, a hotel's
  Wi-Fi. Whatever its status, treat it as "can't reach it". Never take it for a refusal, and never for a sign-out.
- **Opening the app:** show the last known dashboard at once, then `GET /api/mobile/start`, then the dashboard. Use
  the server's `today` for every "today", "in 3 days" and default date.
- **After any change that worked:** forget the saved answers that contain money, reload what is on screen, set the
  alerts badge from `X-Alerts-Unread`, refresh widgets and the watch.
- **Reading JSON:** ignore unknown fields, accept 0/1 and true/false for flags, accept a whole number where a decimal
  is expected. A shape you can't read is a clear error on that screen, never a crash and never a zero.
- **Refusals:** follow the table in the contract. Two need care. `outcome_unknown`: show the list and ask "Is it
  there?" with "Yes, it's there" and "Add it again" (a new key). A delete answered with 404 on a retry is a success.
- **401:** show sign-in over the current screen. It also happens after a new password, or when the person turned on
  two-step sign-in on another device. If the same person signs in, carry on and send what waited. If another person
  signs in, first ask what to do with the waiting changes, then clear every saved answer.
- **409 `no_workspace`:** call `start` without `X-Workspace`, let the person choose a database, never pick one
  silently.
- **409 `terms`:** show the privacy policy and terms from `GET /api/mobile/welcome`, accept them with
  `POST /api/mobile/agree`, then try again. **409 `two_step_setup`:** show the app's own set-up of two-step sign-in
  (Account, below), then try again.
- **Can't reach it:** without any network say "You're offline", otherwise "Can't reach your server", with "Try again".
  Don't guess at the reason.

**No web pages in the app.** The owner wants it fully native: also signing up, a forgotten password, the legal texts
and setting up two-step sign-in. Until a screen is built, the menu leaves it out, and a row that would lead to it
shows its text without being tappable. Hand `otpauth:` links to the system: they open the authenticator app.

**On Android:** OkHttp without a cache and without cookies, kotlinx.serialization with `ignoreUnknownKeys` and a
serializer that reads numbers as `BigDecimal` from their text, never through a `Double`. The watch uses the same
client.

## 7. Offline and waiting changes

**Reading.** Keep the last answer of every GET per person, database and path. Show it immediately, then refresh. When
it is older than a few minutes or the server can't be reached, say so quietly under the title: "As of 10:42". Never
show an old figure as if it were fresh.

**The full copy.** Besides these answers the phone keeps the server's own export file with everything the person has
(`GET /api/account/export`): renewed once a day and with "Copy now", sealed, gone when they sign out. The server's copy
is the main one. "Save a copy to a file" puts it wherever the person likes, for example on a USB drive.

**Changing.** Only simple additions may wait for a connection:

| May wait | Must be online |
|---|---|
| a spending entry | paychecks: add, split, undo |
| a card transaction | paying a statement, settling, buying a goal |
| a debt entry | any undo or delete |
| a donation | cash count and balances (they replace a figure; an old one sent late would overwrite a newer one) |
| ticking a bill (`to: true` or `false`) | settings, limits, people, databases |
| a bank SMS text | |

When the server can't be reached, buttons of the second column are disabled and say why: "Needs your server".

**A waiting change** keeps: its key, person, database, method, path, body, the words to show ("Groceries, EGP 120,
cash"), when it was made, tries and the last refusal. Save it before the first try. Then:

- Send in the order made, one at a time for each database.
- No answer, 500 or 503: keep it and try again after 5 seconds, 30 seconds, 2 minutes, 10 minutes, then hourly, and
  whenever the app opens or the network returns.
- Any other refusal: stop, mark it **Needs you**, show the server's sentence with "Edit" and "Remove". Later changes
  that don't depend on it go on.
- Older than 6 days: don't send by itself. The server forgets keys after 7 days, so ask first.
- Show waiting rows where they belong, with a clock mark, and one line on the dashboard: "2 changes waiting to be
  sent". Don't add them to any figure from the server.
- Signing out with changes waiting asks: send now, keep for this person, or remove.

**On Android:** the WorkManager job uses a network constraint and growing pauses. Ask for an expedited run after a
bank SMS. Makers such as Realme, Xiaomi and Huawei stop background work; show the person where to allow the app to run
("Battery" and "Auto-launch"), and check on every opening that nothing is stuck.

## 8. Look and feel

**The design is chosen: the Wallet.** The owner picked it from three. The phone pages of the Android app are built from
it ([native/android](../../native/android/README.md)), and every other page and device follows it. It is calm and
plain: one main thing per screen, big figures, generous space, few colors at once, no patterns and no pictures. It
should feel like a good native app of this platform, not like the web page in a frame: use the platform's own parts,
gestures and motion. The pictures in [screens/](screens/) show what the web pages hold, not how the app looks.

**Home is a wallet.** On top the date, the alerts and the menu, then **Free to spend** as the biggest figure with a bar
for the month. Below it what needs attention. Then the accounts as cards behind each other, each showing its name and
amount: savings at the back, then credit cards, cash and the other banks, and the main bank open in front. A tap opens
another card. Only the open card has buttons:

| Card | Buttons |
|---|---|
| Bank | Spend · New balance · Pay a card |
| Credit card | Spend · Pay the card · Update |
| Cash | Spend · Count cash |
| Savings | none: "Kept apart from what you can spend" |

Cards the person doesn't use stay out. The latest spending from the open card stands under it.

**Each person picks their own colors,** on a page that is offered once after the first sign-in and then lives in the
menu. Three ready sets, or two or three colors of their own: the cards, the buttons and, if they like, the background.
The server keeps the choice (`look`, section 3 of the contract), so their other devices follow. Light, dark or "Like
the phone" is chosen on each device. The web pages keep their own theme: the apps don't use `theme`.

| Set | Dark: page, open card, button | Light: page, open card, button |
|---|---|---|
| `blue`, Blue and gold: also for who hasn't chosen yet | #060F1F, #306DC4, #FFC04F | #F0F4F9, #0F4EA3, #FFC04F |
| `green`, Green and gold | #08120D, #0B7552, #FFD166 | #F1F4F2, #005C3E, #FFD166 |
| `mono`, Black, white and orange | #0B0B0C, #F4F3EF, #FF6B3D | #F4F4F1, #17171A, #FF6B3D |

**Every other color is worked out** in two small files that need nothing from Android:
[Look.kt](../../native/android/core/src/main/kotlin/com/alphaassets/core/Look.kt) and
[Tone.kt](../../native/android/core/src/main/kotlin/com/alphaassets/core/Tone.kt). They are the reference. Carry them
over as they are instead of finding a second way, and test with the values and rules of
[LookTest.kt](../../native/android/core/src/test/kotlin/com/alphaassets/core/LookTest.kt), allowing a difference of 1 in
a channel. What they make sure of:

- The open card is the strongest one, and those behind it step back towards the page.
- A picked color keeps its hue and strength. Its lightness gives way until every text has a contrast of at least 4.5
  and every button can be seen.
- No color carries a meaning alone: a minus sign, a word or a mark says it. So there is no red for bad and green for good,
  with one exception that the owner asked for: **what is left over is green and what is missing is red** (Free to spend
  with its bar, "Short by", next month's figure, Left over and Short in the reports), and at zero neither. The words stay.
  Dark: `#42D77B` and `#FC4F4E`; light: `#05773B` and `#BE1219`; lighter or darker where a picked background needs it.
- Charts use `needs` and `wants`, which also differ in lightness, and a quiet gray for the rest. Name and amount stand
  next to every color.

**Money** is written `EGP 1,234.50`, negative `−EGP 626.25` with a real minus sign. Always 2 places, Western digits,
tabular. Inside cards and lists `1,234.50` is enough. "You can enjoy" is the only figure in whole pounds.
Dates: `Thu, 24 Dec`, months: `December 2026`.

**Type and shape:** Manrope, the web app's own font, bundled with the app, with digits of one width. Corners 26 for
sheets, 18 to 22 for cards and the main button, 14 to 16 for smaller parts. Touch targets at least 44 points (48 dp on
Android).

**Names and shop titles** can be Arabic inside an English screen: let each text find its own direction, and keep an
amount together with its sign.

**On Android:** Material 3 components, with its color roles filled from the palette
([Theme.kt](../../native/android/app/src/main/kotlin/com/alphaassets/wfa/design/Theme.kt)); the app's own parts are in
[Parts.kt](../../native/android/app/src/main/kotlin/com/alphaassets/wfa/design/Parts.kt). No dynamic color from the
wallpaper: the person already chose. Draw edge to edge and support the predictive back gesture. Animations respect the
system's "Remove animations". Low and narrow phones get smaller parts (`fit()`), so that a page still shows all it has.

## 9. The amount keypad

Every amount in the app is typed on this keypad, in a sheet: the title says what is being entered, then the sum as
typed, the live result, and the keys.

```
(   )   C   ÷
1   2   3   ×
4   5   6   −
7   8   9   +
.   0   ⌫   =
```

- It works out sums while typing, with × and ÷ before + and −. `120+3×15` shows `EGP 165.00`.
- An unfinished end is ignored for the live result: `50+` shows 50. Open brackets are closed.
- Saving uses the result, rounded to 2 places. The allowed range is the field's own; the ± key appears only where a
  negative amount makes sense (an overdrawn bank).
- Messages: "You can't divide by 0", "That number is too big" (from 1,000,000,000,000), "Check the sum".
- `C` clears, holding ⌫ clears too. A hardware keyboard works the same, Enter saves, and pasting `1,234.50` or Arabic
  digits works.
- Editing shows the current amount, selected, so that typing replaces it. A hint line under the result carries the
  field's help ("↓ EGP 300.00 spent").
- Read the result out for screen readers when typing pauses, not at every key.

Tests to start with: `2+3×4` = 14 · `(2+3)×4` = 20 · `10÷4` = 2.50 · `10÷3` = 3.33 · `0.1+0.2` = 0.30 · `5÷0` →
message · `(5+3` = 8 · `7−` = 7 · `..5` → "Check the sum".

**On Android:** a grid in a bottom sheet, not the system keyboard. Use it on the watch too, with fewer keys.

## 10. Getting around, on each device

**One rule for all sizes:** the window's size picks the bar, rail or drawer, and Navigation 3 shows one or two panes.
Decide by window size, never by "is it a tablet". The phone's part is built; the server's pinned pages (`nav.pins`)
belong to the web.

| Window | Navigation | Content |
|---|---|---|
| Narrow (phones, a folded foldable) | Bottom bar: Wallet, **+** and Menu always, + in the middle, up to 2 pages of one's own (5 buttons at most), always an odd number | One pane |
| Medium (small tablets, an unfolded foldable, landscape) | Rail with the same places | Two panes for lists with details |
| Wide (tablets, desktop windows) | Drawer with every page in the server's groups | Two panes; Home with the wallet beside the bills |

Lists with details: debts, credit cards, accounts, loans, installments, goals, bank SMS, log. On a half-open foldable
keep content off the hinge. A **+** button on every main screen: add spending, card transaction, debt, donation, count
cash. Keyboard: Ctrl+N add spending, Ctrl+1 to Ctrl+5 the places in the bar, Ctrl+F search, F5 refresh, Enter saves, Esc
closes. The right mouse button opens a row's menu.

**Everywhere.** A web path from the server (`/credit-card?card=4`) maps to a native screen in one table; an unknown one
leads nowhere, so its row isn't tappable. The same table serves the widget, tiles, notifications and shortcuts through
`alphaassets://open?path=…`. Keep the open screen, the typed text and the scroll position when the window changes or the
system ends the app.

## 11. The screens

Every screen has the same four states: the last known answer while loading (or grey shapes the first time), empty (one
sentence and one button), can't reach the server (old answer with its time), and the server's sentence when it
refuses. Pull down to refresh. Search and filters work on what is loaded.

Order of the screens, from the server's `nav.groups`: **Money** dashboard, accounts, credit card, debts, installments,
loans, bank SMS · **Plan** budget, next month, life, goals, donations, marriage · **Insights** reports, spending,
alerts, log · **Settings** account. Show only the pages the server lists: Life becomes "Savings" and Marriage
disappears when they are off.

### Sign in and first run
Server address (typed or pasted; `https://` is added when missing), then check it: `GET /api/mobile/welcome` must
answer with `app: "AlphaAssets"`. Then user name and password. Show the server's sentence for a wrong password, a
waiting account or too many tries.

**Create an account:** user name, password twice, the rules from `welcome` under the fields, and "I have read and
accept the privacy policy and the terms", both readable in the app. Then the recovery codes, shown once, with "I saved
them", and "Your account is waiting for approval". **Forgot password:** user name, one recovery code, the new password
twice; or "I have a reset link": paste it, see whose account it is for, set the new password. Say before saving that
every device is signed out and that phones sending bank SMS have to be connected again.

**The second step** comes when the answer says `two_step`: "Enter your code. Open your authenticator app and type the
6 numbers it shows for AlphaAssets." Below it: "Can't get to your authenticator app? Type one of your recovery codes
instead. Each works once." Let the system offer the code. Send name and password again together with the code; keep
the password in memory until then, and nowhere else. A wrong code stays on this step.

After signing in: choose the database if there is more than one, offer the app lock, then the dashboard. If
`GET /api/setup` says `show`, its first steps are a card on top of the dashboard: a native sheet for `cash` and
`payday`, the right screen for the others.

### Home, the wallet · `GET /api/dashboard`
How it looks is in section 8. What it holds:

- **Top:** weekday and date, the database's name when there is more than one, alerts with their number, the menu.
- **Free to spend:** the figure (green, or red as "Short by"), a sentence on whether the month is covered, and what is set aside
  (`disc_breakdown.to_pay.total`). A tap opens "How it adds up": what you have, what is still to pay by category, what
  comes with the next paycheck and isn't counted yet, and the last line "Enjoy the rest" or "You're short by". Take the
  wording from `renderDiscExplain()`. When certificates still pay interest before the next paycheck, one line more says what
  the figure will be with it, and by which day (`coming`, contract section 22). The big figure stays today's.
- **What needs attention:** `moods.attention` (title, text, tap opens `href`) and each card's `warning`, the first one
  shown, "+2" for the others. Then the changes that wait to be sent.
- **The cards** and their buttons.

**The web's dashboard has more:** five views to choose from (**Bills first, Calm, Enjoy, Debt-free, Full map**), each
ordering the same blocks in its own way. The owner approved the wallet instead, so the apps don't have the views. What
their blocks say goes to the page it belongs to; here is where it comes from (`templates/dashboard.html`,
`static/features/moods.js`, `GET /api/account/moods`):

- **Bills to finish:** "3 of 10 budget items finished", the next one with **I paid it** (budget items) or **Open it**,
  then four more, the rest folded. After ticking, offer Undo and remind them to update the bank's balance.
- **What you can enjoy:** `enjoy.today` in whole pounds with "today", or the state's heading ("Not today", "Enjoyed
  for today", "Your number starts here"), the text, the date it can change, `step` as a button, "How this is worked
  out" (`how`), and the planned treat as a ticket.
- **What you owe:** total, "EGP … of it carries riba", when the last payment is, the next to finish, the next step,
  one row per debt.
- **Where your money is:** banks, cash, savings (kept apart), owed to you, less bills and what you owe = Free to
  spend.
- **On hand** tiles (each bank, cash; tap = update), **Credit cards** (available, a bar held/owed/free, "Statement 21
  Jan"), **This cycle** (three rings: budget, donations, next month; green from 99.5 %, amber from 60 %, else red;
  grey with nothing to measure), **Installments** ("month 4 of 12, ends Aug 2027"), **Goals**, **People**, **More
  pages**.

### Sheets that change balances
- **Bank balance:** "New balance", description (optional) → `POST /api/dashboard/payroll`. The other tab is **Add
  paycheck**.
- **Card:** the available credit now, a description (needed when it changed), date. Hint while typing: "↓ EGP 300.00
  spent (Debit will be recorded)" or "↑ … payment / refund".
- **Cash:** how many of each note (200 100 50 20 10 5 1, coins 0.5 and 0.25), a live total. "Add or take out an
  amount" → Cash in or Cash out, amount, then "Work out the notes" (biggest first; if the notes can't make it, say so)
  or "I'll pick the notes".
- **Add paycheck,** three steps:
  1. Load readiness. Say which month it is for: "First paycheck for January 2027: it starts the new budget month…" or
     "Paycheck 2 for … It only adds its donation and Life shares". Paycheck amount; balance after the paycheck, with
     the suggestion "61,250.40 now + 38,000.00 = 99,250.40 · Use it". The person can type something else.
  2. **Before the paycheck** (only when `rows` isn't empty): one row for each figure, ✓ or !, "3 to check" / "All
     set". Bank and card rows: type the real amount or tick "Still correct". Cash: "Count cash", then come back here
     with everything typed kept. Debts: tick. Budget: tick what is already paid, then "The rest is still unpaid".
     Donation: "I gave it, record the donation" or "Not given yet". Save stays disabled until none is open; it says
     how many.
  3. Save. `same_day` → "You already added a paycheck today. Add another one?" Then **Split this paycheck**
     (`templates/_paycheck_split.html`): paycheck, donation, Life share by bucket, for expenses, what each fund
     becomes; "Apply split" or "Not now", which keeps it pending.

### Budget · `budget.html` · `GET /api/budget`
Still to pay and Paid this cycle, a bar of needs/wants/savings, Free to spend, category filters. A card per category:
item, amount, day, a switch, and a menu (pay a part, edit, delete). Parts paid show "2,100.00 of 5,200.00". Below, not
editable here: card statements, installments, the donation. **Coming in:** each interest payment with its day and account,
certificates that end (shown, not counted), and Free to spend then (`coming`). Add item: suggestions from the category's `presets`,
amount, day, "Subscription". **New month:** "Mark all unpaid" now, or by itself on a day (0 = off). On opening, call
`check-auto-reset`; when it says it reset, tell them.

### Credit cards · `credit_card.html` · `GET /api/accounts`, `/api/cc/transactions`, `/api/accounts/{id}/costs`
A card picker; available with Edit; "Expected statement, 21 Jan, in 28 days" with **Pay** (amount filled in with what
is owed, from which bank or "I'll update the bank myself", date; then say what it paid: installments, spending,
credit); used of limit, split into outstanding and on hold; "What this card can cost" (only figures that are known;
"Tell us the bank" when it isn't); transactions with add and undo.

### Accounts · `accounts.html` · `GET /api/accounts`, `/api/banks`, `/api/bank-fees`
Banks and cards with balance, digits, warnings ("under the bank's minimum") and fees expected. Add and edit: name,
bank (searchable, Arabic and English), product, tier, digits for SMS, limit and statement day for cards, who uses each
number, the bank's figures with their source and "as of", each of which the person may overwrite. Remove only at
balance 0.

### Debts · `debts.html` · `GET /api/persons`, `/api/persons/{uid}/transactions`
Two totals: Owed to you, You owe. People sorted by size, archived ones folded. A person: balance in words ("owes you
EGP 1,800.00"), history, **I gave**, **I got**, "Paid a part", "Settle all", archive, delete.

### Installments · `installments.html` · `GET /api/installments`
Active, then finished. Name, "month 4 of 12", monthly amount, what is left, end month, a note. Direct plans: **Pay
month**, undo, settle. Card plans say which statement bills them and can't be paid by hand. Add: product, total,
months, fees, start, already paid, on which card.

### Donations · `donations.html` · `GET /api/donations`
Given this month of target, a ring, add, history with undo, "Set target", and "Start new month" (percent of income or
a fixed amount, preview first: "1,000 + 1,500 left over = 2,500").

### Next month · `next_month.html` · `GET /api/next-month`
One sentence, then **Paycheck you need** and the expected one. "Try another salary"
(`GET /api/paycheck/split?amount=`, nothing is saved).
The list with switches, what is carried over, the interest that comes until then, automatic loans and installments, "Copy
from Budget", and how the paycheck splits.

### Life / Savings · `life.html` · `GET /api/life`, or `/api/savings` without the Life plan
The waterfall in three steps with where it stands now, the backup fund ("off record"), savings, paychecks with their
split and state (apply a pending one, undo the last one), assets, and the plan's settings.

### Goals · `bucket_list.html` · `GET /api/goals`
Savings = set aside + not set aside. Goals by priority: saved of target, "300.00 a month for 7 months", state. Set
aside (never more than is free), **Bought it** (amount, day, paid from, category; may ask for a cash count), edit,
delete, undo. The emergency suggestion says how it was worked out.

### Marriage planner · `marriage.html` · `GET /api/marriage`
Off until turned on. Fund, gap and target; months as a timeline (opening, saving, contributions, purchases, closing;
shortfalls marked); things to buy by category or room; contributions with a "received" switch.

### Spending · `spending.html` · `GET /api/spending`
Month pager; total and the difference from last month; by category (tap to filter); All, Needs, Wants, Not sorted;
entries by day. An entry: category, "always for this shop", note, "the same as…", "doesn't count", delete when added
by hand. Refunds are minus. "What counts here?" explains. Add: the keypad, cash or bank, category, shop; "It may
already be there" when the server says so.

### Loans · `loans.html` · `GET /api/loans`, `/api/loans/{id}`, `/api/loans/plan`
Left to pay, due this month, **Your next step**. A loan: owed, monthly, ends, a riba mark when the server says so,
"real cost a year"; record payment, pay extra, settle early (compare the bank's figure with keeping on paying),
details with history and schedule. "Shut it down": a slider for an extra amount, dearest or smallest first, riba
first, and what that saves. Adding a loan shows only the fields its kind and method need, with a live preview. "About
interest" shows the web app's text word for word.

### Alerts · `alerts.html` · `GET /api/alerts`
**Now:** open, later (1 day, 3 days, a week), mark as read; "Staying in balance" with the wants limit. **Can I buy
it?** amount and category → yes, close or no, the reasons, what fits, the bills ahead, "Wait 24 hours". **Limits:** a
card for each with where it stands, add, edit, switch off, suggestions. **History.** Switches for the automatic
checks.

### Reports · `reports.html` · `GET /api/reports`
Paycheck cycle or month, a period picker. Spent so far against the same day before (a line chart of the days), "What
to do next" (at most 3: I'll do it, Not for me, with "How this is worked out"), what went well, the progress score
with its parts, categories, shops, planned against paid, money in and out, savings rate, loans and riba, bills on
time, subscriptions, "What isn't in these numbers?". Share as CSV or PDF.

### Log · `disc_log.html` · `GET /api/log/disc` and its six sisters (section 19 of the contract)
What changed Free to spend, newest first, with the change and the figure after it; filters by kind; monthly totals;
search.

### Account · `account.html`, `people.html` · section 20 of the contract
Database: switch, new, rename, share, leave, delete. Colors (section 8). Life and marriage switches. Password, recovery
codes, signed-in devices. My data: files, delete my account. Waiting changes. App lock. About.

**Two-step sign-in:** on or off, from `two_step` in the start answer. Setting it up: password, then the key ("Open it
in your authenticator app" uses `link`, "Copy key"), then the 6 numbers, then the recovery codes with "I saved them".
Turning it off needs the password and a code. When `must` is true say "This server needs it for your account".

For owner and admins: people waiting, limits, pause, roles, reset links, "Turn off two-step" for someone who lost
their phone and codes. Only the owner: "Everyone must use it".

**On Android:** draw charts with Compose's `Canvas`, with real axis labels and a text summary for TalkBack. Long press
or the row's menu holds the actions; swiping is only a shortcut for one of them. Share files through a `FileProvider`.
A report's PDF comes from `PdfDocument` or the print dialog.

## 12. Bank SMS

The server reads the messages, not the app. The app delivers them, shows what happened, and lets the person correct
it.

**What the server does with one** (`docs/bank-sms-events.md`, `KIBI.md`): it records only what the message states; it
never invents a missing charge. A clear message is recorded at once. One that isn't clear waits and says why: an
unknown card number, money in, a foreign charge without a rate, a new kind of message, an unusual amount. One-time
codes are thrown away unread.

**The screen** · `templates/bank_sms.html` · `GET /api/bank-sms`
- **Waiting / Recorded / Ignored**, with counts. Also "Paste messages", the reader's state, and subscriptions it
  noticed.
- **A waiting message:** what, how much, when, which account; the reason in amber; the message itself folded. Then
  only what is needed: which account (with "Remember 9999 for this card"), whose card, "This is money" or "someone
  paid me back" and who, the real amount for a foreign charge, "Main Bank already shows this". What recording it
  changes: "61,250.40 → 61,125.40". **Apply** and **Ignore**. For a new kind of message: "Is this right?" with **Yes,
  record it** and **Fix it** (the kinds, the numbers found in the text as choices, digits, name).
- **A recorded one:** the sentences that say what it did. Build them exactly like `effectLines()` in `bank_sms.html`,
  which covers every case. Actions by case: use the bank's figure, enter the real amount, update the subscription,
  undo.
- **Many old ones:** "Ignore these 12" for messages older than the last balance check.
- Pasting takes one or more messages; say what came of it: "2 recorded, 1 waiting, 1 already here".

### Getting messages on the phone

Built in step 3: `BankLine.kt` and `Sms.kt` in `core/`, `sms/` in `app/`. It took over what the app in `android/` does
well (`SmsReceiver.kt`, `SmsLink.kt`, `SmsSendJob.kt`):

1. `RECEIVE_SMS` and `READ_SMS`, asked for only when the person turns the feature on, with one sentence why. The
   receiver is protected with `BROADCAST_SMS`. When none of the senders wrote to this phone in the last 30 days, ask
   before connecting: it would take the messages away from the phone that gets them.
2. Read **only** messages from the senders the server names (`GET /api/bank-sms/senders`): a name of 2 to 11
   characters with a letter, never a phone number, at most 20. Everything else isn't looked at.
3. Join the parts of a long message, in order. Remember the time it arrived.
4. Save it first, then send it, oldest first, with the SMS key of `{"device": "android"}`, `received_at` and
   `alerts: true`.
5. 2xx: remove it, show the `summary` and each of `alerts`. 401: keep all, tell the person once to connect again. Any
   other 4xx: keep it for the person, with the server's sentence, and go on with the next one. 5xx or no answer: keep
   it, try later.
6. **Catch up:** after connecting, at every opening, once a day and on request, read the inbox from the server's
   `newest_event_at` (plus one minute), 30 days at most, and send what is missing. Without `alerts` and without
   notifications. Keep a fingerprint of every message that was dealt with, so that none is sent twice. When messages
   only came in this way, say so: the maker's battery saving keeps the app from getting them.
7. Nothing in a log. A message that clearly shows a one-time code never leaves the phone. Texts are deleted when the
   server has them, or when the person disconnects.

Its queue is separate from the person's own changes: neither holds the other up, and bank messages still go out when
the sign-in has ended. WorkManager does the retries, also after a restart of the phone.

While you build, debug versions of phone and watch use `applicationIdSuffix = ".test"`, so that they sit next to the
old app. Only one app may send bank messages: connecting the new one replaces the old one's key. The finished app has
the old one's id but another key, so the old one is removed before it is installed.

**If it ever goes to the Play Store,** SMS permission needs an exception that is meant for apps like this ("SMS-based
money management"), with a form and a review. For your own devices it isn't needed.

## 13. Outside the app: widgets, tiles, shortcuts

| Where | Shows | Does |
|---|---|---|
| Home screen widget, small | Free to spend, "as of" when old | opens the dashboard |
| Home screen widget, wide | Free to spend and the next three bills | **I paid it** on budget items, without opening the app |
| Home screen widget, large (tablets) | the same, "You can enjoy" and the top alert | as above |
| Quick settings tile | Add spending | opens that sheet directly |
| Long press on the icon | Add spending, Count cash, Can I buy it?, Bank SMS | opens that sheet |
| Share menu | text shared to the app | opens "Paste messages" with it |

- One Glance widget that adapts to its size. It reads `GET /api/mobile/summary` with its `ETag`, about every hour and
  after every change; after three hours without news it shows the time.
- "I paid it" sends `{"to": true}` with a key, shows the tick at once, and takes it back with a sentence if the server
  refuses.
- Small places: whole pounds, rounded **down** so that it never shows more than there is: `72,988`, from 100,000
  `125K`.
- One setting, **Hide amounts outside the app**, covers widgets, notifications, the watch face and the recent apps
  view.
- Colors are the person's own, which the app already has (`look`), not the summary's `theme`.

## 14. The watch

A small app that answers in two seconds. Wear OS 3 and later, Compose for Wear OS with Material 3, round screens
first:

1. **Free to spend,** big, with "You can enjoy today" under it.
2. **Next bills,** each with **I paid it** (budget items).
3. **Add spending:** amount with the crown or a small keypad, then the category (the four used last on top), cash or
   bank. Done in three steps.
4. **Can I buy it?** Amount, category, then yes, close or no with the first reason.
5. **Alerts:** the open ones, mark as read.

**A tile** with Free to spend, the next bill and one button, "Add spending". **Complications:** short text (`72,988`),
long text (with the next bill), and a ring of budget items finished.

**The watch asks the server itself,** with `core` and `data`: the same client, saved answers and waiting changes as
the phone. Wear OS carries its requests through the phone when that is near, else over Wi-Fi or its own mobile
network. Google advises against using the Data Layer as a network, so it only hands over the sign-in and the newest
figures.

- **Signing in happens on the phone.** Without a token, or after a 401, the watch asks with
  `MessageClient.sendRequest`. On the phone a `WearableListenerService` answers in `onRequest`, also when the app is
  closed: the server's address, the token, person, database, colors and "Hide amounts". Use a request, not a data item:
  data items stay stored. If the phone can't answer, or has no newer token: "Open AlphaAssets on your phone".
- **Both use one session,** so signing out on the phone signs out the watch too.
- **Phone → watch:** after a change, or when the person chooses another database or other colors, the newest summary as
  one data item, only when something changed. The watch then renews the tile and the complications.
- **A change made on the watch** goes into the watch's own waiting changes and from there to the server, by the rules
  of section 7. "Saved" means that the server has it; until then it says "Waiting for a connection".
- **News** comes about every hour through WorkManager, with the summary's `ETag`. Without it the last figure stays,
  with its time.
- "Can I buy it?" needs the server and says so. For new terms, or setting up two-step sign-in, the watch says "Open
  AlphaAssets on your phone".
- Always-on: dim, and without amounts when "Hide amounts" is on.
- If the server can only be reached over a VPN, the watch can't use it by itself. Then everything would have to go
  through the phone, which changes this plan: tell the owner first.
- Watches paired with an iPhone aren't covered: that is the Apple Watch app's job.

## 15. Notifications

Local ones only; the server sends no push messages. Ask for permission when the person turns on bank SMS or bill
reminders, not at first start.

| Channel | When | Buttons |
|---|---|---|
| Bank messages (quiet) | the server recorded or kept one | Open · Undo opens the message |
| Alerts | an answer to a bank message, or a check about every six hours, brings a new one | Open · Mark as read |
| Bills | 9:00 on the due day, from the last dashboard answer | I paid it · Open |

WorkManager is exact enough; don't ask for exact alarms. Plan the bill reminders again after every refresh and drop
those that are paid. On the lock screen show only "AlphaAssets has a note" unless the person allows amounts there.
Never repeat an alert the person has seen.

## 16. Security

- **Everything the app keeps** is sealed with a key that lies behind a Keystore key, which never leaves the device: the
  sign-in, the answers, the waiting changes, the full copy. A key store that only stumbles is asked again; when the key
  is really gone, the app starts over and says so. `allowBackup="false"`, and rules that leave
  everything out of device transfer: on a new phone the person signs in again.
- **A lost phone or watch:** on any other device, end the app's session in Account under "Signed-in devices". Both
  share it, so the one that is left has to sign in again.
- **App lock:** fingerprint, face or the phone's PIN, on opening and after 1, 5 or 15 minutes away. Offer it at first
  run, on by default. Hide the content in the recent apps view.
- **Signing out** ends the session on the server, then clears tokens, database, widget and watch, after asking about
  waiting changes. Only the `known` mark stays, for the next sign-in.
- **Nothing private** in `Log`, crash text, file names or the clipboard. Exported files lie in the cache folder and
  are deleted after sharing.
- Only the activities, receivers and services that must be are exported.

## 17. Everyone can use it

- **Font size** to 200 %: rows become columns, nothing is cut off, figures shrink last.
- **TalkBack:** each row reads as one sentence ("Rent, 9,000 pounds, due 1 January, not paid"), with its actions.
  Rings and bars read their values. The order follows the screen.
- Touch targets of 48 dp, contrast of 4.5 for text, everything works with a keyboard and Switch Access.
- **Arabic:** every text of the app is in `strings.xml` from the first day, and every layout uses start and end, not
  left and right.
  The translation itself is a late milestone, and the owner checks each sentence. Send the app's language with every call
  (`X-Language`): the server then says its own sentences (alerts, reasons, refusals) in it. What still comes in English
  (religious and legal texts, anything its dictionary doesn't know) is shown as it is, left to right; never translate it
  with a machine. Digits stay Western, dates follow the language.

## 18. Testing

**A practice server** with invented data for everything above:

```
python docs/native/server/sandbox.py            # http://127.0.0.1:5099
python docs/native/server/sandbox.py --lan      # for real devices on the same network
python docs/native/server/sandbox.py --code     # lina's sign-in code for now; each works once
```

Three people, all with the password `sandbox-pass-9`: `nour`, the owner, has something on every screen; `sami` has an
empty database; `lina` has two-step sign-in.

It copies the code to a temporary folder and never opens a real database. **Never point a build under test at the
owner's real server** until they say so, and then only read at first.

**What must be tested automatically**

- Money: parsing (`100`, `100.0`, `99.99999999999`, null), rounding, formatting, negative amounts, Arabic digits.
- The keypad's examples in section 9. The colors: every value and rule of `LookTest`.
- Every shape in the contract, against real answers recorded from the practice server. Record them again when the
  server changes. Include null and empty forms: sign in as `sami`.
- The waiting changes: the connection cut before sending, after sending but before the answer, twice at once; the app
  killed in between; every refusal in the contract's table; order kept; a switch of database or person in between. The
  proof each time: read the list back from the practice server and count one entry.
- Sign-in, also as `lina`: no code, a wrong one, a used one, a recovery code. Switching databases, signing out
  elsewhere (401), terms (409), and having to set up two-step first (409): let `nour` turn on "Everyone must use it"
  and sign in as `sami`.
- An answer in HTML, with any status: it counts as "can't reach it", and waiting changes keep waiting.
- Home: what needs attention stands above the cards, unknown figures show a dash, unused cards stay out.
- "Add paycheck" from start to end on the practice server, also with a second one on the same day.

**Compare with the web app.** For each finished screen open the same page of the practice server in a browser and
check every figure and sentence against the app. Different wording needs a reason.

**On Android:** JUnit for `core` with OkHttp's mock server, Compose UI tests for the long flows (sign in, add spending
offline and send it, add paycheck, apply a waiting message), and a picture of each finished screen on a phone, an
unfolded foldable, a tablet and a round watch, in a light and a dark theme, at 200 % font size, and right to left.
Send SMS to the emulator with `adb emu sms send <sender> "…"`; if it only takes a number as the sender, let debug
builds treat one test number as the bank. Run lint for every module. Try it at least once on the owner's own phone:
its battery rules are the real test for bank SMS.

## 19. Milestones

Finish one before the next. After each: tests pass, pictures shown to the owner, `native/android/README.md` and
`KIBI.md` updated, committed.

| Step | Build | Done when |
|---|---|---|
| **1. Server part** | What section 3 of the contract says | **Done,** live |
| **2. First app** | Core; signing in and everything around it; the wallet, bills, adding spending, bank messages, the month report; colors, app lock, waiting changes, the full copy | **Done** on a virtual phone, see the README. Next: a real phone |
| **3. Bank SMS** | Connect, receive, wait, catch up after a night with the maker's battery saving on, notifications. The lists, corrections and pasting are there already | **Done** on a virtual phone. Next: a week of real messages without a lost or doubled one. Then the old app goes and the release key takes its place |
| **4. All the other pages** | Credit cards, accounts, debts, installments, donations, budget editing · "Add paycheck" with check and split, next month, life or savings, goals · the spending ledger, alerts with "Can I buy it?", log · loans, marriage planner, account and people · bill reminders and the check for new alerts | Same figures and sentences as the web. A whole pay day done on the practice server, undone, and done again. Every page of the web app has its screen |
| **5. Tablet, widgets, watch** | Two panes and keyboard; widget, quick settings tile, shortcuts, and a switch that hides amounts outside the app; the Wear OS app with tile and complications, which needs the server's public address | "I paid it" works from the Home screen. A purchase added on the wrist arrives once, with the phone near, switched off, and after an hour without any connection |
| **Later** | Target 37 with its SMS and network rules, Arabic, the accessibility check, speed | Section 1's list is true |

## 20. How to work

1. **Read first:** `KIBI.md` (it says how the owner likes to work), this file, sections 1 to 3 of the contract,
   `server-part.md`. For each screen its template and module page. Don't read the whole code.
2. **Ask at most four questions at the start,** then none that the code, the contract or this file answers.
3. **Plan each milestone in a few lines and wait for the owner's OK.** Inside a milestone, work on without asking,
   except for what rule 12 names.
4. **Show, don't tell:** pictures and test results. Say what you didn't test and what you are unsure about.
5. **Commit small finished pieces** as KIBI says. Before each commit look for real names, digits, addresses and keys
   in the changes.
6. **When the contract is wrong,** believe the running server, fix the contract, and say so.
7. **When Android's documentation and this file disagree,** believe the documentation. This file is from
   December 2026.

**Don't:** rebuild money rules in Kotlin · show made-up data in the app · use `!!` on anything from the server ·
swallow an error · leave "coming soon" screens · invent an endpoint or a field · open a web page inside the app ·
write to the owner's live database in a test · add a feature that isn't here without asking.

## Appendix A: how the money works

You need this to understand screens and to notice a wrong figure while testing. **Don't build it into the app** (rule
1).

- **Free to spend** = bank balances + cash + what people owe you − what you owe people − card statements still owed −
  (unpaid budget + this cycle's installments not on a card + this cycle's loan payments + what is left of the
  donation). Savings, assets and the backup fund are never in it. Credit on a card counts in your favour.
- **Cards** are kept as available credit. Used = limit − available. Part of that is *held* for installments not billed
  yet; the rest is what you owe. The statement day is the bank's (the 21st in months with 31 days, else the 20th) or
  your own. Installments of the next bill don't count until a paycheck arrives or pay day comes. A statement payment
  covers billed installment months first, oldest first, then spending; more than that is credit.
- **Direct installments** are ticked by hand each month.
- **The cycle:** a pay day on the 15th or later pays for the next calendar month. The first paycheck of a cycle needs
  current figures, unticks the budget and opens a donation month (what wasn't given rolls over). Later paychecks only
  add their shares.
- **The split:** donation = paycheck × donation %. Life = the rest × Life %, filling the backup fund to 3 paychecks,
  then to 6 (both are settings), then savings. Expenses get what is left. Only the latest split can be undone.
- **Next month's paycheck needed** = what next month costs ÷ ((1 − donation %) × (1 − Life %)), so that after both
  shares it still fits.
- **Gave** = they owe me. **Got** = I owe them.
- **You can enjoy today** = Free to spend, less what is meant for dated goals, bank minimums, fees, own limits and
  money still with other people, shared over the days to pay day, rounded down. It only ever takes away.
- **Loans** are rebuilt from their payments each time. Riba is said only of a loan whose terms the server says it of.
- **Spending** counts each purchase once, although it may be known from an SMS, a card entry and a budget tick.

## Appendix B: words

| Word | Means |
|---|---|
| WFA, AlphaAssets | The web app and its server; the product's name |
| DISC | The code's name for Free to spend. Never shown to people |
| Workspace | One database: one person's or family's money. Called "database" on screen |
| Cycle | A budget month, from one pay day to the next |
| Statement | A card's monthly bill. `cutoff_day` is the day it closes |
| Held | Part of a card's limit the bank blocks for installments not billed yet |
| Direct plan | An installment plan with a shop, not on a card |
| Life plan, backup fund | The optional saving plan; its first bucket, kept "off record" |
| Mood | One of the five views of the web's dashboard. The apps have the wallet instead |
| Look | The colors a person chose for the app |
| InstaPay | Egypt's instant bank transfers |
| Riba (ربا) | Interest, which the owner avoids. Say it only where the server does |
| Murabaha, qard hasan | A sale-based bank financing; a loan without interest |
| Outbox | The changes waiting to be sent |

## Sources

Checked on 2026-12-24.

- Android 17 changes: https://developer.android.com/about/versions/17/behavior-changes-17 · for all apps:
  https://developer.android.com/about/versions/17/behavior-changes-all · local network:
  https://developer.android.com/privacy-and-security/local-network-permission
- Developer verification: https://developer.android.com/developer-verification · questions:
  https://developer.android.com/developer-verification/guides/faq
- Play Store: target levels https://support.google.com/googleplay/android-developer/answer/11926878 · SMS permission
  https://support.google.com/googleplay/android-developer/answer/10208820
- A watch's own network requests: https://developer.android.com/training/wearables/data/network-access

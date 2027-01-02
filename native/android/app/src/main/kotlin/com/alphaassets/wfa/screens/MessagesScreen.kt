package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Added
import com.alphaassets.core.BankMessages
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Days
import com.alphaassets.core.Fix
import com.alphaassets.core.Line
import com.alphaassets.core.Message
import com.alphaassets.core.Money
import com.alphaassets.core.Reply
import com.alphaassets.core.Say
import com.alphaassets.core.Waiting
import com.alphaassets.core.start
import com.alphaassets.core.body
import com.alphaassets.core.effects
import com.alphaassets.core.held
import com.alphaassets.core.oldestFirst
import com.alphaassets.wfa.R
import com.alphaassets.wfa.WalletApp
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.AsWritten
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.CardShades
import com.alphaassets.wfa.design.Chip
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Heading
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.tiny
import java.math.BigDecimal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val BANK_SMS = "/api/bank-sms"
private enum class Show { ALL, WAITING, IGNORED }

/** How many messages wait for the person, for the badge in the bar. */
@Composable
fun messagesWaiting(): Int {
    val messages = known<BankMessages>(BANK_SMS).value
    return messages?.pending?.size ?: known<Dashboard>("/api/dashboard").value?.overview?.bankSmsWaiting ?: 0
}

/** While a bank message waits for the person nobody knows the balance, so no page shows one, nor anything worked out from it. Either answer of the server is enough: what is hidden a moment too long does no harm. */
@Composable
fun balanceHidden(): Boolean = messagesWaiting() > 0 || (known<Dashboard>("/api/dashboard").value?.let { maxOf(it.toConfirm, it.overview.bankSmsWaiting) } ?: 0) > 0

/** Says so, and leads to what has to be confirmed. */
@Composable
fun HiddenNote(modifier: Modifier = Modifier) {
    val go = LocalGo.current
    val count = messagesWaiting().coerceAtLeast(1)
    Panel(modifier.fillMaxWidth(), onClick = { go(Place.Confirm()) }) {
        Words(stringResource(R.string.balance_is_hidden), 16, 800, line = 22)
        Words(pluralStringResource(R.plurals.confirm_to_see, count, count), 14, 500, shades.sub, line = 20)
    }
}

/** The bank's messages as a conversation: what the bank wrote on one side, what the app did or needs to know on the other. */
@Composable
fun MessagesScreen() {
    val wallet = LocalWallet.current
    val page = remember { wallet.page<BankMessages>(BANK_SMS) }
    val shown = watch(page)
    val dashboard = known<Dashboard>("/api/dashboard").value
    val go = LocalGo.current
    val unsent = stuckTexts()
    val app = LocalContext.current.applicationContext as WalletApp
    LaunchedEffect(shown.at) { app.notes.seen() }                 // whoever reads them here needs no notification of them
    var show by rememberSaveable { mutableStateOf(Show.ALL) }
    var pasting by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(0) }
    var older by rememberSaveable { mutableStateOf(false) }
    val all = shown.value
    val list = remember(all, show) {
        when { all == null -> emptyList(); show == Show.ALL -> all.pending + all.applied; show == Show.WAITING -> all.pending; else -> all.ignored }.oldestFirst()
    }
    val rows = remember(list) { buildList { var day = ""; for (m in list) { if (m.stamp.take(10) != day) { day = m.stamp.take(10); add(day) }; add(m) } } }
    val place = rememberLazyListState()
    var settled by rememberSaveable { mutableStateOf("") }
    val door = LocalDoor.current
    LaunchedEffect(show, rows.isEmpty()) {
        if (rows.isEmpty() || settled == show.name || door.newest) return@LaunchedEffect
        settled = show.name
        val first = rows.indexOfFirst { it is Message && it.status == "pending" }
        place.scrollToItem(if (first >= 0) (first - 1).coerceAtLeast(0) + HEAD else rows.lastIndex + HEAD)
    }
    // From a notification: to the message that the server took last. It may come with the next answer.
    LaunchedEffect(door.newest) { if (door.newest) { show = Show.ALL; settled = Show.ALL.name; delay(5000); door.newest = false } }
    LaunchedEffect(rows, door.newest) {
        val last = rows.filterIsInstance<Message>().maxByOrNull { it.id }
        if (door.newest && last != null) place.scrollToItem(rows.indexOf(last) + HEAD)
    }
    LaunchedEffect(all?.reader?.state) { while (all?.reader?.state in setOf("reading", "checking")) { delay(8000); page.refresh() } }
    // Each account in the color it has in the wallet.
    val held = dashboard?.held("", "").orEmpty().filter { it.id != null }.asReversed()
    @Composable fun look(account: Int?): CardShades = held.indexOfFirst { it.id == account }.let { if (it <= 0) shades.front else shades.back(it, held.size.coerceAtLeast(2)) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 6.dp).heightIn(52.dp), verticalAlignment = Alignment.CenterVertically) {
            Heading(stringResource(R.string.bank_messages), 26, Modifier.weight(1f), tight = -3f)
            if (phoneLine() != PhoneLine.NONE) IconButton(Icons.phone, stringResource(R.string.phone_messages), { go(Place.Phone) })
            IconButton(Icons.paste, stringResource(R.string.paste_messages), { pasting = true })
        }
        if (all != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
            Chip(stringResource(R.string.all), show == Show.ALL, { show = Show.ALL })
            Chip(if (all.pending.isEmpty()) stringResource(R.string.waiting) else stringResource(R.string.waiting_n, all.pending.size), show == Show.WAITING, { show = Show.WAITING })
            Chip(stringResource(R.string.ignored), show == Show.IGNORED, { show = Show.IGNORED })
        }
        // Above the conversation, which opens at the first message that needs the person.
        if (all != null && !tiny) PhoneMessagesOffer(Modifier.padding(horizontal = 16.dp))
        Pull(listOf(BANK_SMS)) { LazyColumn(Modifier.fillMaxSize(), place, PaddingValues(start = 16.dp, end = 16.dp, bottom = barRoom()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("head") {
                Column {
                    if (all == null) Nothing(shown)
                    else {
                        if (tiny) PhoneMessagesOffer()
                        Reader(all)
                        val old = all.pending.count { it.older }
                        if (old > 1 && show != Show.IGNORED) Panel(Modifier.fillMaxWidth()) {
                            Words(stringResource(R.string.older_text, old), 15, 500, shades.sub, line = 21)
                            Gap(10)
                            QuietButton(stringResource(R.string.ignore_these, old), { older = true }, fill = shades.up)
                        }
                        if (rows.isEmpty()) Words(stringResource(when (show) { Show.ALL -> R.string.no_messages; Show.WAITING -> R.string.none_waiting; Show.IGNORED -> R.string.none_ignored }), 16, 500, shades.sub, Modifier.padding(4.dp, 18.dp), line = 23)
                    }
                }
            }
            items(rows, key = { if (it is Message) it.id else it }) { row ->
                if (row is String) Words(Days.read(row)?.let { dayName(it) }.orEmpty(), 13, 700, shades.sub, Modifier.fillMaxWidth().padding(vertical = 8.dp), align = TextAlign.Center)
                else if (row is Message) Column(Modifier.animateItem(), Arrangement.spacedBy(8.dp)) {
                    Bubble(row.rawText, Days.clock(row.stamp))
                    when (row.status) {
                        "pending" -> Question(row) { go(Place.Confirm(row.id)) }
                        "applied" -> Done(row, look(row.accountId), all!!) { open = row.id }
                        else -> Ignored(row)
                    }
                }
            }
            // What this phone got and the server doesn't have yet.
            if (show == Show.ALL) items(unsent, key = { it.key }) { text ->
                Column(Modifier.animateItem(), Arrangement.spacedBy(8.dp)) {
                    Bubble(text.detail, moment(text.made))
                    Reply(shades.panel, asks = false, onClick = { go(Place.Unsent) }) { Words(stringResource(R.string.not_sent_text), 14, 600, shades.sub, line = 19) }
                }
            }
        } }
    }
    if (pasting) Paste({ show = Show.ALL; go(Place.Confirm()) }) { pasting = false }
    all?.applied?.find { it.id == open }?.let { WhatItDid(it, all) { open = 0 } }
    if (older && all != null) IgnoreOlder(all.pending.count { it.older }) { older = false }
}

/** The list's first item is its head. */
private const val HEAD = 1

@Composable
private fun Reader(all: BankMessages) {
    val some = pluralStringResource(R.plurals.messages, all.reader.queued, all.reader.queued)
    val text = when {
        all.reader.state == "reading" -> stringResource(R.string.reader_reading, some)
        all.reader.state == "offline" && all.reader.queued > 0 -> stringResource(R.string.reader_offline, some)
        else -> return
    }
    Words(text, 14, 600, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
}

/** What the bank wrote. */
@Composable
private fun Bubble(text: String, clock: String) = Column(Modifier.widthIn(max = 316.dp).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 5.dp)).background(shades.up).padding(14.dp, 11.dp)) {
    AsWritten(text)
    Words(clock, 12, 600, shades.sub, Modifier.padding(top = 3.dp), line = 16)
}

/** What the app answers: on the other side, in [fill], or with an outline when it needs something. */
@Composable
private fun Reply(fill: androidx.compose.ui.graphics.Color, asks: Boolean, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxWidth(), Alignment.CenterEnd) {
    val shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 5.dp, bottomStart = 18.dp)
    Column(Modifier.widthIn(max = 324.dp).fillMaxWidth(.88f).clip(shape).background(fill).then(if (asks) Modifier.border(2.dp, shades.mark, shape) else Modifier)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(14.dp, 12.dp), content = content)
}

internal fun Message.signed(): String {
    val pounds = inPounds
    val text = if (pounds != null) (if (unit.isEmpty() || unit == Money.main) Money.amount(pounds) else money(pounds)) else amount?.let { Money.of(currency, it) } ?: return ""
    return (if (estimated) "≈ " else "") + when (direction) { "out" -> "${Money.MINUS}$text"; "in" -> "+$text"; else -> text }
}

/** A message that waits: what it is, and the way to its question, which has a page of its own. */
@Composable
private fun Question(m: Message, onAnswer: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    Reply(shades.panel, asks = true) {
        Beside({ Words(m.signed(), 15, 800, line = 21, lines = 1) }, Modifier.fillMaxWidth()) { Words(m.title.ifEmpty { m.kindLabel }, 15, 800, line = 21) }
        val why = m.odd
        Words(why.ifEmpty { stringResource(if (m.transfer) (if (m.direction == "in") R.string.what_is_this_money else R.string.what_was_it_for) else R.string.is_it_right) }, 14, 500, shades.sub, line = 19)
        Refusal(doing, Modifier.padding(top = 8.dp))
        Gap(10)
        Abreast {
            QuietButton(stringResource(R.string.answer), onAnswer, fill = shades.accent, ink = shades.onAccent, high = 46.dp, enabled = !doing.busy)
            QuietButton(stringResource(R.string.ignore), { doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/ignore") }) {
                voice.say(res.getString(R.string.ignored), res.getString(R.string.undo)) { doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/restore") }) }
            } }, fill = shades.up, high = 46.dp, enabled = !doing.busy)
        }
    }
}

@Composable
internal fun Fact(name: String, value: String) = Beside({ Words(value, 14, 700, line = 19, align = TextAlign.End) }, Modifier.fillMaxWidth().padding(vertical = 2.dp).semantics(mergeDescendants = true) { }) { Words(name, 14, 500, shades.sub, line = 19) }

internal fun kindName(m: Message): Int = if ("cash" in m.tags && m.kind == "debit_card") R.string.kind_cash else kind(m.kind)
internal fun kind(name: String): Int = when (name) {
    "card_charge" -> R.string.kind_card_charge; "debit_card" -> R.string.kind_debit_card; "account_debit" -> R.string.kind_account_debit; "account_credit" -> R.string.kind_account_credit
    "instapay_out" -> R.string.kind_instapay_out; "instapay_in" -> R.string.kind_instapay_in; "card_payment" -> R.string.kind_card_payment; "card_refund" -> R.string.kind_card_refund
    "debit_card_refund" -> R.string.kind_debit_refund; else -> R.string.kind_notice
}

/** "24 Dec 00:15" */
internal fun stamp(text: String): String = listOfNotNull(Days.read(text)?.let(days::short), Days.clock(text).ifEmpty { null }).joinToString(" ")

/** A recorded message: what it was, and where that leaves the account. */
@Composable
private fun Done(m: Message, look: CardShades, all: BankMessages, onOpen: () -> Unit) {
    val lines = remember(m, all.accounts) { m.effects(all.accounts) }
    val hide = all.pending.isNotEmpty()
    Reply(look.bg, asks = false, onClick = onOpen) {
        Beside({ Words(m.signed(), 15, 800, look.ink, line = 21, lines = 1) }, Modifier.fillMaxWidth()) { Words(m.title.ifEmpty { m.kindLabel }, 15, 800, look.ink, line = 21) }
        val r = m.result
        Words(when {
            r.after != null && !hide -> stringResource(R.string.recorded_is, m.accountName, m.money(r.after!!))
            m.left != null -> stringResource(R.string.recorded_left, m.accountName, m.money(m.left!!))
            m.accountName.isNotEmpty() -> stringResource(R.string.recorded_on, m.accountName)
            else -> stringResource(R.string.recorded_dot)
        }, 14, 600, look.sub, line = 19)
        if (lines.any { it.asks }) Words(stringResource(R.string.has_a_question), 14, 700, look.ink, Modifier.padding(top = 4.dp), line = 19)
    }
}

/** Everything a recorded message did, with what can still be corrected. */
@Composable
private fun WhatItDid(m: Message, all: BankMessages, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val go = LocalGo.current
    val doing = rememberDoing()
    var typing by rememberSaveable { mutableStateOf(false) }
    var undoing by rememberSaveable { mutableStateOf(false) }
    var matching by rememberSaveable { mutableStateOf(false) }
    val (saved, undone) = stringResource(R.string.saved) to stringResource(R.string.undone)
    fun fix(path: String, body: kotlinx.serialization.json.JsonObject = body()) = doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/$path", body) }) { voice.say(saved); onClose() }
    if (typing) {
        val sum = rememberSum(m.result.amount, Accepts(min = BigDecimal("0.01")))
        return AmountSheet(stringResource(R.string.what_did_bank_take), stringResource(R.string.include_fee, m.title, m.amount?.let { Money.of(m.currency, it) }.orEmpty()), sum, stringResource(R.string.save), doing, { typing = false }) { fix("real-amount", body("amount" to it)) }
    }
    if (undoing) return Sheet({ undoing = false }, stringResource(R.string.undo_title, m.title), stringResource(R.string.undo_text)) {
        Refusal(doing); Gap(8)
        MainButton(stringResource(R.string.undo), { doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/undo") }) { voice.say(undone); onClose() } }, busy = doing.busy)
        Gap(8)
        QuietButton(stringResource(R.string.keep_it), { undoing = false }, Modifier.fillMaxWidth())
    }
    if (matching) return Sheet({ matching = false }, stringResource(R.string.use_bank_figure), stringResource(R.string.use_bank_figure_text, m.accountName, m.check?.bankSays?.let(m::money).orEmpty())) {
        Refusal(doing); Gap(8)
        MainButton(stringResource(R.string.use_bank_figure), { fix("match-bank") }, busy = doing.busy)
        Gap(8)
        QuietButton(stringResource(R.string.not_now), { matching = false }, Modifier.fillMaxWidth())
    }
    Sheet(onClose, m.title.ifEmpty { m.kindLabel }, listOf(m.kindLabel, m.accountName, stamp(m.stamp)).filter { it.isNotEmpty() }.joinToString(", ")) {
        Words(m.signed(), 30, 800, tight = -3f, line = 38)
        Gap(12)
        for (line in m.effects(all.accounts, hide = all.pending.isNotEmpty())) {
            Panel(Modifier.fillMaxWidth()) {
                Words(sentence(line), 15, 500, line = 21)
                val button = when (line.fix) { Fix.REAL_AMOUNT -> R.string.enter_real_amount; Fix.USE_BANK_FIGURE -> R.string.use_bank_figure; Fix.UPDATE_BILL -> R.string.update_bill; Fix.IT_IS_RIGHT -> R.string.it_is_right; Fix.PAID_THIS_BILL -> R.string.yes_it_did; Fix.NOT_THIS_BILL -> R.string.not_this_bill; null -> if (line.say == Say.CASH_OUT) R.string.count_cash else null }
                if (button != null) {
                    Gap(8)
                    QuietButton(stringResource(button, line.words.firstOrNull().orEmpty()), {
                        when (line.fix) { Fix.REAL_AMOUNT -> typing = true; Fix.USE_BANK_FIGURE -> matching = true; Fix.UPDATE_BILL -> fix("update-subscription"); Fix.IT_IS_RIGHT -> fix("checked"); Fix.PAID_THIS_BILL -> fix("subscription", body("yes" to true)); Fix.NOT_THIS_BILL -> fix("subscription", body("yes" to false)); null -> { onClose(); go(Place.Count) } }
                    }, fill = shades.up, enabled = !doing.busy)
                }
                if (line.other == Fix.NOT_THIS_BILL) { Gap(8); QuietButton(stringResource(R.string.not_this_bill, line.words.first()), { fix("subscription", body("yes" to false)) }, fill = shades.up, enabled = !doing.busy) }
            }
            Gap(8)
        }
        Refusal(doing)
        Gap(6)
        QuietButton(stringResource(R.string.undo), { undoing = true }, Modifier.fillMaxWidth())
    }
}

@Composable
private fun sentence(line: Line): String {
    val words = line.words.map { word -> if (line.say == Say.LIMIT_HAD_IT_SINCE) Days.read(word)?.let(days::short) ?: word else word.ifEmpty { stringResource(R.string.the_bank) } }
    return stringResource(when (line.say) {
        Say.PAIRED -> R.string.say_paired; Say.LINKED -> R.string.say_linked; Say.AVAILABLE_MOVED -> R.string.say_available_moved; Say.REAL_AMOUNT_USED -> R.string.say_real_amount; Say.ESTIMATE -> R.string.say_estimate
        Say.COUNTED_ONCE -> R.string.say_counted_once; Say.LIMIT_HAD_IT -> R.string.say_limit_had_it; Say.LIMIT_HAD_IT_SINCE -> R.string.say_limit_had_it_since; Say.LATER_ONE_COUNTS -> R.string.say_later_one
        Say.SET_WITH_FEE -> R.string.say_set_with_fee; Say.MATCHED_BANK -> R.string.say_matched; Say.FOREIGN_OPEN -> R.string.say_foreign_open; Say.BANK_DIFFERS -> R.string.say_bank_differs
        Say.BANK_DIFFERS_WAITING -> R.string.say_bank_differs_waiting; Say.BANK_MOVED, Say.MOVED -> R.string.say_moved; Say.BANK_BY_PAIR -> R.string.say_by_pair; Say.BANK_BY_TRANSFER -> R.string.say_by_transfer
        Say.STAYED -> R.string.say_stayed; Say.SET_TO_BANK -> R.string.say_set_to_bank; Say.SELF_TRANSFER -> R.string.say_own_accounts; Say.HAD_IT -> R.string.bank_includes; Say.HIDDEN -> R.string.name_hidden; Say.FEE -> R.string.say_fee;
        Say.PAID_YOU -> R.string.say_paid_you; Say.YOU_PAID -> R.string.say_you_paid; Say.YOU_OWE -> R.string.say_you_owe_more; Say.OWES_YOU -> R.string.say_owes_more; Say.DEBT_WAS_THERE -> R.string.say_debt_there; Say.PAID_BACK -> R.string.say_paid_back
        Say.IN_DEBTS -> R.string.say_in_debts; Say.OWED_NOTHING -> R.string.say_owed_nothing; Say.HOLDER_WAS_THERE -> R.string.say_holder_there; Say.HOLDER_ADDED -> R.string.say_holder_added
        Say.HOLDER_TAKEN -> R.string.say_holder_taken; Say.BILL_PAID -> R.string.say_bill_paid; Say.BILL_WAS_PAID -> R.string.say_bill_was_paid; Say.BILL_UPDATED -> R.string.say_bill_updated
        Say.BILL_DAY_DIFFERS -> R.string.say_bill_day; Say.BILL_DIFFERS -> R.string.say_bill_differs; Say.BILL_DOUBT -> R.string.say_bill_doubt; Say.BILL_MAYBE -> R.string.say_bill_maybe; Say.CASH_OUT -> R.string.say_cash_out; Say.READER_DIFFERS -> R.string.say_reader_differs; Say.INTEREST -> R.string.say_interest
    }, *words.toTypedArray())
}

@Composable
private fun Ignored(m: Message) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val moved = stringResource(R.string.moved_to_waiting)
    Reply(shades.panel, asks = false) {
        Words(stringResource(R.string.ignored_kind, m.kindLabel), 14, 600, shades.sub, line = 19)
        Refusal(doing)
        Gap(8)
        QuietButton(stringResource(R.string.move_to_waiting), { doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/restore") }) { voice.say(moved) } }, fill = shades.up, enabled = !doing.busy)
    }
}

@Composable
internal fun IgnoreOlder(count: Int, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    Sheet(onClose, stringResource(R.string.ignore_older_title, count), stringResource(R.string.ignore_older_text)) {
        Refusal(doing)
        MainButton(stringResource(R.string.ignore), { doing.go({ wallet.change("POST", "$BANK_SMS/ignore-older") }) { onClose() } }, busy = doing.busy)
        Gap(8)
        QuietButton(stringResource(R.string.keep_them), onClose, Modifier.fillMaxWidth())
    }
}

/** One or more messages copied from the phone's own list. Without a connection they wait. */
@Composable
private fun Paste(onWaiting: () -> Unit, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val doing = rememberDoing()
    val text = rememberTextFieldState()
    fun send() {
        val typed = text.text.toString().trim()
        doing.go({ wallet.add(Waiting.MESSAGE, "POST", "$BANK_SMS/paste", body("text" to typed, "auto" to true), res.getString(R.string.pasted_message), typed.take(80)) }) { added ->
            if (added is Added.NeedsYou) { wallet.remove(added.change); doing.problem = added.change.refusal; return@go }
            voice.say(if (added is Added.Sent) came(added.reply, res) else res.getString(R.string.saved_on_phone))
            if (added is Added.Sent && (added.reply.json.amount("waiting")?.signum() ?: 0) > 0) onWaiting()
            onClose()
        }
    }
    Sheet(onClose, stringResource(R.string.paste_messages), stringResource(R.string.paste_text)) {
        Field(text, stringResource(R.string.the_message), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false), lines = 4, limit = 60_000)
        Gap(8)
        QuietButton(stringResource(R.string.paste), { scope.launch { clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.let { pasted -> text.edit { append(if (length > 0) "\n\n" else ""); append(pasted) } } } }, Modifier.fillMaxWidth(), Icons.paste)
        Gap(12)
        Refusal(doing)
        Gap(8)
        MainButton(stringResource(R.string.add), ::send, enabled = text.text.isNotBlank(), busy = doing.busy)
    }
}

/** "2 recorded, 1 waiting, 1 already here" */
private fun came(reply: Reply, res: android.content.res.Resources): String {
    fun count(name: String) = reply.json.amount(name)?.toInt() ?: 0
    val parts = listOf("applied" to R.string.n_recorded, "waiting" to R.string.n_waiting, "ignored" to R.string.n_ignored, "duplicates" to R.string.n_already).mapNotNull { (name, text) -> count(name).takeIf { it > 0 }?.let { res.getString(text, it) } } +
        listOfNotNull(count("codes").takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.codes_not_kept, it, it) })
    return parts.joinToString(", ").ifEmpty { res.getString(R.string.nothing_added) }
}

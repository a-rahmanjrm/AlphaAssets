package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Added
import com.alphaassets.core.Ask
import com.alphaassets.core.BankMessages
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Days
import com.alphaassets.core.Fix
import com.alphaassets.core.Given
import com.alphaassets.core.Line
import com.alphaassets.core.Message
import com.alphaassets.core.Money
import com.alphaassets.core.Reply
import com.alphaassets.core.Say
import com.alphaassets.core.Waiting
import com.alphaassets.core.applyBody
import com.alphaassets.core.ask
import com.alphaassets.core.Moves
import com.alphaassets.core.Settles
import com.alphaassets.core.Who
import com.alphaassets.core.moves
import com.alphaassets.core.settles
import com.alphaassets.core.start
import com.alphaassets.core.body
import com.alphaassets.core.effects
import com.alphaassets.core.held
import com.alphaassets.core.oldestFirst
import com.alphaassets.wfa.R
import com.alphaassets.wfa.WalletApp
import com.alphaassets.wfa.design.Abreast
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
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.tiny
import java.math.BigDecimal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private const val PATH = "/api/bank-sms"
private enum class Show { ALL, WAITING, IGNORED }

/** How many messages wait for the person, for the badge in the bar. */
@Composable
fun messagesWaiting(): Int {
    val messages = known<BankMessages>(PATH).value
    return messages?.pending?.size ?: known<Dashboard>("/api/dashboard").value?.overview?.bankSmsWaiting ?: 0
}

/** While a bank message waits for the person nobody knows the balance, so no page shows one, nor anything worked out from it. Either answer of the server is enough: what is hidden a moment too long does no harm. */
@Composable
fun balanceHidden(): Boolean = messagesWaiting() > 0 || (known<Dashboard>("/api/dashboard").value?.let { maxOf(it.toConfirm, it.overview.bankSmsWaiting) } ?: 0) > 0

/** Says so, and opens the messages. */
@Composable
fun HiddenNote(modifier: Modifier = Modifier) {
    val go = LocalGo.current
    val count = messagesWaiting().coerceAtLeast(1)
    Panel(modifier.fillMaxWidth(), onClick = { go(Place.Main(Tab.MESSAGES)) }) {
        Words(stringResource(R.string.balance_is_hidden), 16, 800, line = 22)
        Words(pluralStringResource(R.plurals.confirm_to_see, count, count), 14, 500, shades.sub, line = 20)
    }
}

/** The bank's messages as a conversation: what the bank wrote on one side, what the app did or needs to know on the other. */
@Composable
fun MessagesScreen() {
    val wallet = LocalWallet.current
    val page = remember { wallet.page<BankMessages>(PATH) }
    val shown = watch(page)
    val dashboard = known<Dashboard>("/api/dashboard").value
    val go = LocalGo.current
    val unsent = stuckTexts()
    val app = LocalContext.current.applicationContext as WalletApp
    LaunchedEffect(shown.at) { app.notes.seen() }                 // whoever reads them here needs no notification of them
    var show by rememberSaveable { mutableStateOf(Show.ALL) }
    var pasting by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(0) }
    var reading by rememberSaveable { mutableStateOf(0) }
    var older by rememberSaveable { mutableStateOf(false) }
    val given = rememberSaveable(saver = mapSaver({ it.mapKeys { (id, _) -> "$id" }.mapValues { (_, g) -> Json.encodeToString(g) } },
        { kept -> mutableStateMapOf<Int, Given>().apply { kept.forEach { (id, g) -> put(id.toInt(), Json.decodeFromString(g as String)) } } })) { mutableStateMapOf<Int, Given>() }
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
    /** What was just pasted and needs an answer comes into view. */
    var jump by remember { mutableStateOf(false) }
    LaunchedEffect(rows, jump) {
        val at = rows.indexOfLast { it is Message && it.status == "pending" }
        if (jump && at >= 0) { delay(250); place.animateScrollToItem(at + HEAD); jump = false }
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
        Pull(listOf(PATH)) { LazyColumn(Modifier.fillMaxSize(), place, PaddingValues(start = 16.dp, end = 16.dp, bottom = barRoom()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        "pending" -> Question(row, given[row.id] ?: row.start(), all!!, { given[row.id] = it }) { reading = row.id }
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
    if (pasting) Paste({ show = Show.ALL; jump = true }) { pasting = false }
    all?.applied?.find { it.id == open }?.let { WhatItDid(it, all) { open = 0 } }
    all?.pending?.find { it.id == reading }?.let { Read(it) { reading = 0 } }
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
    Words(text, 14, 500, line = 20)
    Words(clock, 12, 600, shades.sub, Modifier.padding(top = 3.dp), line = 16)
}

/** What the app answers: on the other side, in [fill], or with an outline when it needs something. */
@Composable
private fun Reply(fill: androidx.compose.ui.graphics.Color, asks: Boolean, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxWidth(), Alignment.CenterEnd) {
    val shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 5.dp, bottomStart = 18.dp)
    Column(Modifier.widthIn(max = 324.dp).fillMaxWidth(.88f).clip(shape).background(fill).then(if (asks) Modifier.border(2.dp, shades.mark, shape) else Modifier)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(14.dp, 12.dp), content = content)
}

private fun Message.signed(): String {
    val pounds = inPounds
    val text = if (pounds != null) (if (unit.isEmpty() || unit == Money.main) Money.amount(pounds) else money(pounds)) else amount?.let { Money.of(currency, it) } ?: return ""
    return (if (estimated) "≈ " else "") + when (direction) { "out" -> "${Money.MINUS}$text"; "in" -> "+$text"; else -> text }
}

/** The one thing to ask, with the likely answers on buttons. The last answer records the message. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Question(m: Message, given: Given, all: BankMessages, onGiven: (Given) -> Unit, onRead: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    var typing by rememberSaveable { mutableStateOf(false) }
    val card = m.accountKind == "card"

    fun record(with: Given) = doing.go({ wallet.change("POST", "$PATH/${m.id}/apply", m.applyBody(with), slow = true) }) { answer ->
        val more = answer.json.amount("also_applied")?.toInt() ?: 0
        if (more > 0) voice.say(res.getString(R.string.recorded_more, more))          // the conversation itself says that this one is recorded
    }
    fun answer(with: Given) { onGiven(with); if (!m.transfer && m.ask(with, all.persons) == Ask.RECORD) record(with) }      // a transfer also shows what it does first
    fun ignore() = doing.go({ wallet.change("POST", "$PATH/${m.id}/ignore") }) {
        voice.say(res.getString(R.string.ignored), res.getString(R.string.undo)) { doing.go({ wallet.change("POST", "$PATH/${m.id}/restore") }) }
    }

    val ask = m.ask(given, all.persons)
    val incoming = m.direction == "in"
    val who = all.persons.find { it.uid == given.uid }
    Reply(shades.panel, asks = true) {
        val (title, sub) = when (ask) {
            Ask.WHICH_ACCOUNT -> (if (m.digits.isEmpty()) stringResource(if (card) R.string.which_card_is_it else R.string.which_account_is_it) else stringResource(if (card) R.string.which_card_ends else R.string.which_account_ends, m.digits)) to stringResource(R.string.pick_once)
            Ask.WHOSE_CARD -> stringResource(R.string.whose_card) to stringResource(R.string.whose_card_text)
            Ask.HOW_MUCH -> stringResource(R.string.how_much_in, m.unit.ifEmpty { Money.main }) to (m.fx?.total?.let { stringResource(R.string.our_estimate, m.money(it)) } ?: stringResource(R.string.no_rate, m.currency))
            Ask.ABOUT_DEBT -> stringResource(if (incoming) R.string.is_money_about_debt else R.string.did_you_send_for_debt) to m.reason
            Ask.WITH_WHOM -> stringResource(if (incoming) R.string.who_sent_it else R.string.who_got_it) to (if (all.persons.isEmpty()) stringResource(R.string.add_person_first) else "")
            Ask.THE_REST -> stringResource(R.string.what_is_the_rest) to who?.let { stringResource(if (incoming) R.string.they_owe_so_more else R.string.you_owe_so_more, it.fullName, Money.egp(it.balance.abs()), Money.egp(m.settles(it).amount)) }.orEmpty()
            Ask.IS_IT_RIGHT -> stringResource(R.string.is_it_right) to m.reason
            Ask.WHAT_IS_IT -> stringResource(R.string.what_does_it_say) to m.reason
            Ask.RECORD -> if (m.transfer) stringResource(R.string.confirm_this) to because(m, given, who) else stringResource(R.string.record_this) to m.reason
        }
        Words(title, 16, 800, line = 22, tight = -1f, modifier = Modifier.semantics { heading() })
        if (sub.isNotEmpty()) Words(sub, 14, 500, shades.sub, line = 19)
        if (ask != Ask.WHICH_ACCOUNT && ask != Ask.WHAT_IS_IT && m.title.isNotEmpty() && (ask != Ask.IS_IT_RIGHT || m.name.isNotEmpty())) Beside({ Words(m.signed(), 15, 700, line = 21, lines = 1) }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Words(m.title, 15, 700, line = 21) }
        Gap(10)
        when (ask) {
            Ask.WHICH_ACCOUNT -> Options(all.accounts.filter { it.kind == m.accountKind }.map { it.name to { answer(given.copy(account = it.id)) } }, stringResource(if (card) R.string.no_card_yet else R.string.no_account_yet), doing.busy)
            Ask.WHOSE_CARD -> Options(listOf(stringResource(R.string.me) to { answer(given.copy(holder = "")) }) + all.persons.map { it.fullName to { answer(given.copy(holder = it.uid)) } }, "", doing.busy)
            Ask.ABOUT_DEBT -> Options(listOf(stringResource(R.string.about_a_debt) to { answer(given.copy(about = Message.DEBT)) }, stringResource(R.string.not_about_debt) to { answer(given.copy(about = Message.NO_DEBT)) },
                stringResource(R.string.my_own_accounts) to { answer(given.copy(about = Message.OWN)) }), "", doing.busy)
            Ask.WITH_WHOM -> {
                val order = m.suggest?.people.orEmpty()
                Options(all.persons.filterNot { it.isArchived }.sortedBy { p -> order.indexOf(p.uid).let { if (it < 0) order.size else it } }.map { p -> p.fullName to { answer(given.copy(uid = p.uid)) } }, "", doing.busy)
            }
            Ask.THE_REST -> who?.let { p ->
                val more = Money.egp(m.settles(p).amount)
                Options(listOf(stringResource(if (incoming) R.string.i_owe_them_now else R.string.they_owe_me_now, p.fullName, more) to { answer(given.copy(rest = Message.DEBT)) },
                    stringResource(if (incoming) R.string.mine_to_keep else R.string.gave_no_debt) to { answer(given.copy(rest = Message.NO_DEBT)) }), "", doing.busy, wide = true)
            }
            Ask.HOW_MUCH -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                QuietButton(stringResource(R.string.type_amount), { typing = true }, Modifier.weight(1f), fill = shades.accent, ink = shades.onAccent, high = 46.dp)
            }
            Ask.IS_IT_RIGHT -> {
                Fact(stringResource(R.string.what), stringResource(kindName(m)))
                m.amount?.let { Fact(stringResource(R.string.amount), Money.of(m.currency, it)) }
                Fact(stringResource(R.string.number), if (m.digits.isEmpty()) stringResource(R.string.not_stated) else "•• ${m.digits}")
                (m.cardAvailable ?: m.bankBalance).let { Fact(stringResource(if (card) R.string.limit_left else R.string.balance_after), it?.let(m::money) ?: stringResource(R.string.not_stated)) }
                if (m.accountId == null) { Gap(8); Choices(stringResource(if (card) R.string.your_card else R.string.your_account), all.accounts.filter { it.kind == m.accountKind }.map { it.id to it.name }, given.account, fill = shades.up) { onGiven(given.copy(account = it)) } }
                Effects(m, given, onGiven)
            }
            Ask.RECORD -> {
                if (m.transfer) Words(if (given.about == Message.DEBT && who != null) settled(m, who, given) else stringResource(if (given.about == Message.OWN) R.string.say_own_accounts else R.string.say_no_debt), 15, 700, line = 21)
                if (m.fee.signum() > 0) Words(stringResource(R.string.fee_is, m.money(m.fee)), 14, 500, shades.sub, Modifier.padding(vertical = 2.dp), line = 19)
                Effects(m, given, onGiven)
            }
            Ask.WHAT_IS_IT -> Unit
        }
        Refusal(doing, Modifier.padding(top = 8.dp))
        Gap(8)
        Abreast {
            if (ask == Ask.RECORD || ask == Ask.IS_IT_RIGHT) {
                val both = m.kind == "card_payment" && m.pair?.status == "pending"
                QuietButton(stringResource(if (both) R.string.record_both else if (ask == Ask.IS_IT_RIGHT) R.string.yes_record else if (m.transfer) R.string.confirm else R.string.record), { record(given) }, fill = shades.accent, ink = shades.onAccent, high = 46.dp,
                    enabled = !doing.busy && (m.accountId != null || given.account != null))
            }
            if (ask == Ask.WHAT_IS_IT && m.choices.isNotEmpty()) QuietButton(stringResource(R.string.record_it), onRead, fill = shades.accent, ink = shades.onAccent, high = 46.dp, enabled = !doing.busy)
            QuietButton(stringResource(R.string.ignore), ::ignore, fill = shades.up, high = 46.dp, enabled = !doing.busy)
        }
        // An answer can be changed until it is confirmed, the app's own suggestion too.
        if (m.transfer && given.about != null && ask in setOf(Ask.RECORD, Ask.WITH_WHOM, Ask.THE_REST)) { Gap(8); QuietButton(stringResource(R.string.something_else), { onGiven(given.copy(about = null, uid = null, rest = null)) }, Modifier.fillMaxWidth(), fill = shades.up, high = 46.dp, enabled = !doing.busy) }
        if (ask != Ask.WHAT_IS_IT && ask != Ask.WHICH_ACCOUNT && m.choices.isNotEmpty() && m.checkReading) { Gap(8); QuietButton(stringResource(R.string.not_right), onRead, Modifier.fillMaxWidth(), fill = shades.up, high = 46.dp) }
    }
    if (typing) {
        val sum = rememberSum(m.fx?.total, Accepts(min = BigDecimal("0.01")))
        AmountSheet(stringResource(R.string.how_much_in, m.unit.ifEmpty { Money.main }), listOfNotNull(m.title.ifEmpty { null }, m.amount?.let { Money.of(m.currency, it) }).joinToString(", "), sum, stringResource(R.string.record), doing, { typing = false }) { amount -> typing = false; answer(given.copy(amount = amount)) }
    }
}

/** Why the app thinks so, while its own suggestion is what stands there. */
@Composable
private fun because(m: Message, given: Given, who: Who?): String {
    val s = m.suggest ?: return ""
    if (given.about != s.about || given.about == Message.DEBT && given.uid != s.uid) return ""
    return when (s.why) {
        "reference" -> stringResource(R.string.why_reference)
        "name" -> who?.let { stringResource(R.string.why_name, it.fullName) }
        "name_before" -> stringResource(R.string.why_name_before)
        "amount_before" -> stringResource(R.string.why_amount_before)
        "exact" -> who?.let { stringResource(if (m.direction == "in") R.string.why_exact_in else R.string.why_exact_out, it.fullName) }
        "settled" -> stringResource(R.string.why_settled)
        else -> null
    }.orEmpty()
}

/** What confirming it does to the debt. */
@Composable
private fun settled(m: Message, who: Who, given: Given): String {
    val (how, amount) = m.settles(who)
    val (incoming, sum) = (m.direction == "in") to Money.egp(amount)
    return when (how) {
        Settles.How.TYPED -> stringResource(R.string.settles_typed, who.fullName)
        Settles.How.NEW -> stringResource(if (incoming) R.string.settles_new_in else R.string.settles_new_out, who.fullName, sum)
        Settles.How.ALL -> stringResource(R.string.settles_all, who.fullName)
        Settles.How.PART -> stringResource(if (incoming) R.string.settles_part_in else R.string.settles_part_out, who.fullName, sum)
        Settles.How.MORE -> stringResource(R.string.settles_all, who.fullName) + " " + stringResource(if (given.rest == Message.DEBT) (if (incoming) R.string.i_owe_them_now else R.string.they_owe_me_now) else if (incoming) R.string.rest_is_mine else R.string.rest_is_given, who.fullName, sum) + "."
    }
}

/** The answers, two in a row, or one where the text is large or [wide]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(all: List<kotlin.Pair<String, () -> Unit>>, none: String, busy: Boolean, wide: Boolean = false) {
    if (all.isEmpty()) { Words(none, 14, 500, shades.sub, line = 20); return }
    val two = !wide && LocalDensity.current.fontScale < 1.4f
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (two) 2 else 1) {
        all.forEachIndexed { i, (name, pick) -> val look = shades.back((i % 5) + 1, 5); QuietButton(name, pick, Modifier.weight(1f), fill = look.bg, ink = look.ink, high = 46.dp, enabled = !busy) }
        if (two && all.size % 2 == 1 && all.size > 1) Box(Modifier.weight(1f))
    }
}

@Composable
private fun Fact(name: String, value: String) = Beside({ Words(value, 14, 700, line = 19, align = TextAlign.End) }, Modifier.fillMaxWidth().padding(vertical = 2.dp).semantics(mergeDescendants = true) { }) { Words(name, 14, 500, shades.sub, line = 19) }

private fun kindName(m: Message): Int = if ("cash" in m.tags && m.kind == "debit_card") R.string.kind_cash else kind(m.kind)
private fun kind(name: String): Int = when (name) {
    "card_charge" -> R.string.kind_card_charge; "debit_card" -> R.string.kind_debit_card; "account_debit" -> R.string.kind_account_debit; "account_credit" -> R.string.kind_account_credit
    "instapay_out" -> R.string.kind_instapay_out; "instapay_in" -> R.string.kind_instapay_in; "card_payment" -> R.string.kind_card_payment; "card_refund" -> R.string.kind_card_refund
    "debit_card_refund" -> R.string.kind_debit_refund; else -> R.string.kind_notice
}

/** What recording it would change, and "it already shows this". */
@Composable
private fun Effects(m: Message, given: Given, onGiven: (Given) -> Unit) {
    val payment = m.kind == "card_payment"
    m.pair?.let { Words(stringResource(R.string.pairs_with, it.kindLabel.lowercase(), stamp(it.eventAt)), 14, 500, shades.sub, line = 19) }
    m.holder?.let { Words(stringResource(if (it.charge) R.string.goes_on_debts else R.string.comes_off_debts, it.name, it.label), 14, 500, shades.sub, line = 19) }
    m.cardPreview?.let { preview ->
        val had = given.already ?: preview.included
        val amount = m.inPounds?.let(m::money) ?: stringResource(R.string.amount_in, m.unit.ifEmpty { Money.main })
        Words(if (had) stringResource(R.string.limit_includes, m.accountName) else stringResource(if (m.kind == "card_charge") R.string.limit_down else R.string.limit_up, m.accountName, amount), 14, 500, line = 19)
        Already(m.accountName, had) { onGiven(given.copy(already = it)) }
    }
    m.bankPreview?.let { preview ->
        val had = (if (payment) given.bankAlready else given.already) ?: preview.included
        val name = preview.bankName.ifEmpty { m.accountName }
        // The balance itself stays hidden while anything waits, so this only says what would change.
        val sum = m.inPounds?.let { m.money(it + m.fee) } ?: stringResource(R.string.amount_in, m.unit.ifEmpty { Money.main })
        Words(when (m.moves(had)) {
            Moves.HAD_IT -> stringResource(R.string.bank_includes, name)
            Moves.SET_TO_BANK -> stringResource(R.string.bank_set, name)
            Moves.UP -> stringResource(R.string.bank_up, name, sum)
            Moves.DOWN -> stringResource(R.string.bank_down, name, sum)
        }, 14, 500, line = 19)
        Already(name, had) { onGiven(if (payment) given.copy(bankAlready = it) else given.copy(already = it)) }
    }
}

@Composable
private fun Already(name: String, on: Boolean, onChange: (Boolean) -> Unit) = ToggleRow(stringResource(R.string.already_shows, name), on, onChange, 14)

/** "24 Dec 00:15" */
private fun stamp(text: String): String = listOfNotNull(Days.read(text)?.let(days::short), Days.clock(text).ifEmpty { null }).joinToString(" ")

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
    fun fix(path: String, body: kotlinx.serialization.json.JsonObject = body()) = doing.go({ wallet.change("POST", "$PATH/${m.id}/$path", body) }) { voice.say(saved); onClose() }
    if (typing) {
        val sum = rememberSum(m.result.amount, Accepts(min = BigDecimal("0.01")))
        return AmountSheet(stringResource(R.string.what_did_bank_take), stringResource(R.string.include_fee, m.title, m.amount?.let { Money.of(m.currency, it) }.orEmpty()), sum, stringResource(R.string.save), doing, { typing = false }) { fix("real-amount", body("amount" to it)) }
    }
    if (undoing) return Sheet({ undoing = false }, stringResource(R.string.undo_title, m.title), stringResource(R.string.undo_text)) {
        Refusal(doing); Gap(8)
        MainButton(stringResource(R.string.undo), { doing.go({ wallet.change("POST", "$PATH/${m.id}/undo") }) { voice.say(undone); onClose() } }, busy = doing.busy)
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
        Say.STAYED -> R.string.say_stayed; Say.SET_TO_BANK -> R.string.say_set_to_bank; Say.SELF_TRANSFER -> R.string.say_own_accounts; Say.HAD_IT -> R.string.bank_includes; Say.HIDDEN -> R.string.name_hidden; Say.FEE -> R.string.say_fee; Say.NO_DEBT -> R.string.say_no_debt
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
        QuietButton(stringResource(R.string.move_to_waiting), { doing.go({ wallet.change("POST", "$PATH/${m.id}/restore") }) { voice.say(moved) } }, fill = shades.up, enabled = !doing.busy)
    }
}

@Composable
private fun IgnoreOlder(count: Int, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    Sheet(onClose, stringResource(R.string.ignore_older_title, count), stringResource(R.string.ignore_older_text)) {
        Refusal(doing)
        MainButton(stringResource(R.string.ignore), { doing.go({ wallet.change("POST", "$PATH/ignore-older") }) { onClose() } }, busy = doing.busy)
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
        doing.go({ wallet.add(Waiting.MESSAGE, "POST", "$PATH/paste", body("text" to typed, "auto" to true), res.getString(R.string.pasted_message), typed.take(80)) }) { added ->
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

/** The person says what a message is: the kind, and which of its numbers is what. */
@Composable
private fun Read(m: Message, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    var what by rememberSaveable { mutableStateOf(if (m.kind == "unknown") "" else m.kind) }
    var amount by rememberSaveable { mutableStateOf((m.choices.find { it.value != null && m.amount != null && it.value!!.compareTo(m.amount!!) == 0 } ?: m.choices.firstOrNull { !it.balance } ?: m.choices.firstOrNull())?.text.orEmpty()) }
    var digits by rememberSaveable { mutableStateOf(m.digitChoices.find { m.digits.isNotEmpty() && it.endsWith(m.digits) } ?: m.digitChoices.firstOrNull().orEmpty()) }
    val name = rememberTextFieldState(if (m.kind == "unknown") "" else m.name)
    Sheet(onClose, stringResource(R.string.what_does_it_say)) {
        Panel(Modifier.fillMaxWidth()) { Words(m.rawText, 14, 500, line = 20) }
        Gap(14)
        Choices(stringResource(R.string.what_happened), com.alphaassets.core.MESSAGE_KINDS.map { it to stringResource(kind(it)) }, what) { what = it }
        if (what.isNotEmpty() && what != "notice") {
            val balance = stringResource(R.string.looks_like_balance)
            Choices(stringResource(R.string.amount_that_moved), m.choices.map { it.text to if (it.balance) "${it.text} $balance" else it.text }, amount) { amount = it }
            Choices(stringResource(R.string.card_or_account), m.digitChoices.map { it to it } + ("" to stringResource(R.string.not_in_message)), digits) { digits = it }
            Field(name, stringResource(if (what in setOf("card_charge", "card_refund", "debit_card", "debit_card_refund")) R.string.shop_optional else R.string.person_optional), limit = 60)
            Words(stringResource(R.string.next_time), 14, 500, shades.sub, Modifier.padding(4.dp, 8.dp), line = 20)
        }
        Refusal(doing)
        Gap(8)
        MainButton(stringResource(R.string.go_on), { doing.go({ wallet.change("POST", "$PATH/${m.id}/reading", body("kind" to what, "amount" to amount, "digits" to digits, "name" to name.text.toString())) }) { onClose() } }, enabled = what.isNotEmpty(), busy = doing.busy)
    }
}

package com.alphaassets.wfa.screens

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Ask
import com.alphaassets.core.BankMessages
import com.alphaassets.core.Given
import com.alphaassets.core.Message
import com.alphaassets.core.Money
import com.alphaassets.core.Moves
import com.alphaassets.core.Settles
import com.alphaassets.core.Who
import com.alphaassets.core.applyBody
import com.alphaassets.core.ask
import com.alphaassets.core.body
import com.alphaassets.core.moves
import com.alphaassets.core.questions
import com.alphaassets.core.settles
import com.alphaassets.core.start
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.AsWritten
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.serialization.json.Json

/**
 * What waits for the person, one question at a time, and nothing else on the screen. The app opens here by itself while anything waits: no
 * balance is known until then. [first]: the message it starts with, 0 for the oldest. "Ask me later" goes on to the next one, and nothing is shown meanwhile.
 */
@Composable
fun ConfirmPage(first: Int, whose: String, onBack: () -> Unit) {
    val page = LocalWallet.current.run { remember { page<BankMessages>(BANK_SMS) } }
    val shown = watch(page)
    val all = shown.value
    var later by rememberSaveable { mutableStateOf(listOf<Int>()) }
    /** Every question of this visit, for "2 of 3". */
    var seen by rememberSaveable { mutableStateOf(listOf<Int>()) }
    val open = remember(all) { all?.questions() }
    val left = open?.filter { it.id !in later }?.sortedBy { it.id != first }
    LaunchedEffect(open) { open?.let { now -> seen = (seen + now.map { it.id }).distinct(); Asked.now(whose, now) } }
    LaunchedEffect(left?.isEmpty(), shown.loading) { if (left?.isEmpty() == true) onBack() }
    val m = left?.firstOrNull()
    if (all == null || m == null) return Page(stringResource(R.string.please_confirm), onBack) { if (all == null) Nothing(shown) }
    key(m.id) { One(m, all, (seen.size - left.size + 1).coerceAtLeast(1), seen.size, left.size == 1, left.count { it.older }, { later = later + m.id }, onBack) }
}

/** When the person was asked last, and up to which message: as long as the app runs. */
internal object Asked {
    private var whose = ""
    private var last = 0
    private var at = 0L
    /** These questions are on the screen. */
    fun now(who: String, open: List<Message>) { if (who != whose) { whose = who; last = 0 }; last = maxOf(last, open.maxOfOrNull { it.id } ?: 0); at = SystemClock.elapsedRealtime() }
    /** Whether to open them unasked: something new came, or the last time was an hour ago. */
    fun again(who: String, open: List<Message>): Boolean = open.isNotEmpty() && (who != whose || open.any { it.id > last } || SystemClock.elapsedRealtime() - at > 3_600_000)
}

private val givenSaver = Saver<MutableState<Given>, String>({ Json.encodeToString(it.value) }, { mutableStateOf(Json.decodeFromString(it)) })

@Composable
private fun One(m: Message, all: BankMessages, at: Int, of: Int, last: Boolean, older: Int, onLater: () -> Unit, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    var given by rememberSaveable(saver = givenSaver) { mutableStateOf(m.start()) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var ignoring by rememberSaveable { mutableStateOf(false) }
    val odd = m.kind == "unknown" || m.checkReading
    var words by rememberSaveable { mutableStateOf(odd) }
    val ask = m.ask(given, all.persons)
    val card = m.accountKind == "card"
    val ready = (ask == Ask.RECORD || ask == Ask.IS_IT_RIGHT) && (m.accountId != null || given.account != null)
    fun record() = doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/apply", m.applyBody(given), slow = true) }) { answer ->
        val more = answer.json.amount("also_applied")?.toInt() ?: 0
        voice.say(if (more > 0) res.getString(R.string.recorded_more, more) else res.getString(R.string.recorded_dot))
    }
    fun ignore() = doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/ignore") }) { voice.say(res.getString(R.string.ignored)) }

    Page(stringResource(R.string.please_confirm), onBack, end = { if (of > 1) Words(stringResource(R.string.count_of, at, of), 15, 700, shades.sub, Modifier.padding(end = 10.dp), lines = 1) }, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        Gap(8)
        val both = m.kind == "card_payment" && m.pair?.status == "pending"
        if (ask == Ask.WHAT_IS_IT) MainButton(stringResource(R.string.say_what_it_is), { reading = true }, enabled = m.choices.isNotEmpty(), busy = doing.busy)
        else MainButton(stringResource(if (both) R.string.confirm_both else if (last) R.string.confirm else R.string.confirm_go_on), ::record, enabled = ready, busy = doing.busy)
        TextLine(stringResource(R.string.ask_me_later), onLater, enabled = !doing.busy)
        Gap(4)
    }) {
        if (of in 2..12) Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).clearAndSetSemantics { }, Arrangement.spacedBy(5.dp)) {
            repeat(of) { Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(if (it < at) shades.accent else shades.up)) }
        }
        if (older > 1) Panel(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Words(stringResource(R.string.older_text, older), 14, 500, shades.sub, line = 20)
            Gap(8)
            QuietButton(stringResource(R.string.ignore_these, older), { ignoring = true }, fill = shades.up)
        }
        Panel(Modifier.fillMaxWidth()) {
            Words(listOf(m.kindLabel.takeIf { it != m.title }.orEmpty(), stamp(m.stamp)).filter { it.isNotEmpty() }.joinToString(", "), 14, 500, shades.sub, line = 20)
            Words(m.signed().ifEmpty { m.title.ifEmpty { m.kindLabel } }, fit(28, 34), 800, tight = -3f, line = fit(36, 43), modifier = Modifier.semantics { heading() })
            if (m.title.isNotEmpty() && m.amount != null) Words(m.title, 16, 700, line = 22)
            val from = listOf(m.accountName, if (m.digits.isEmpty()) "" else "•• ${m.digits}").filter { it.isNotEmpty() }.joinToString(" ")
            if (from.isNotEmpty()) Words(from, 14, 500, shades.sub, line = 20)
            Row(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { words = !words }.heightIn(40.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Words(stringResource(R.string.what_the_bank_wrote), 14, 700, shades.word, line = 19)
                Sign(if (words) Icons.up else Icons.down, 16, shades.word)
            }
            if (words) AsWritten(m.rawText, Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp))
        }
        // For an unknown number the reason is the question itself.
        if (m.odd.isNotEmpty() && (m.accountId != null || !m.movesMoney || m.checkReading)) Words(m.odd, 15, 500, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp), line = 21)
        Gap(6)
        // What has to be known first stands first. Answers stay in sight, so that each can still be changed.
        if (m.checkReading) Panel(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Fact(stringResource(R.string.what), stringResource(kindName(m)))
            m.amount?.let { Fact(stringResource(R.string.amount), Money.of(m.currency, it)) }
            Fact(stringResource(R.string.number), if (m.digits.isEmpty()) stringResource(R.string.not_stated) else "•• ${m.digits}")
            (m.cardAvailable ?: m.bankBalance).let { Fact(stringResource(if (card) R.string.limit_left else R.string.balance_after), it?.let(m::money) ?: stringResource(R.string.not_stated)) }
        }
        if (m.movesMoney && m.accountId == null) {
            Title(if (m.digits.isEmpty()) stringResource(if (card) R.string.which_card_is_it else R.string.which_account_is_it) else stringResource(if (card) R.string.which_card_ends else R.string.which_account_ends, m.digits))
            val fits = all.accounts.filter { it.kind == m.accountKind }
            Gap(4)
            if (fits.isEmpty()) Words(stringResource(if (card) R.string.no_card_yet else R.string.no_account_yet), 15, 500, shades.sub)
            for (one in fits) Pick(one.name, "", given.account == one.id) { given = given.copy(account = one.id) }
            if (m.askWhose) {
                Title(stringResource(R.string.whose_card))
                Words(stringResource(R.string.whose_card_text), 14, 500, shades.sub, Modifier.padding(start = 4.dp, bottom = 6.dp), line = 20)
                Pick(stringResource(R.string.me), "", given.holder == "") { given = given.copy(holder = "") }
                Some(all.persons.filterNot { it.isArchived }, { it.uid == given.holder }) { Pick(it.fullName, "", it.uid == given.holder) { given = given.copy(holder = it.uid) } }
            }
        }
        if (m.foreign && m.movesMoney) {
            val total = given.amount
            Title(stringResource(R.string.how_much_in, m.unit.ifEmpty { Money.main })); Gap(4)
            Item(total?.let(m::money) ?: stringResource(R.string.type_amount), if (total == null) stringResource(R.string.no_rate, m.currency) else if (total.compareTo(m.fx?.total ?: BigDecimal.ZERO) == 0) stringResource(R.string.our_estimate_short) else "", onClick = { typing = true }) { Sign(Icons.edit, 20, shades.word) }
        }
        if (m.transfer) WhatFor(m, given, all.persons) { given = it }
        if (m.fee.signum() > 0) Words(stringResource(R.string.fee_is, m.money(m.fee)), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), line = 20)
        if (m.movesMoney) Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) { Effects(m, given) { given = it } }
        Words(stringResource(R.string.stay_hidden), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 8.dp), line = 20)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            if (ask != Ask.WHAT_IS_IT && m.choices.isNotEmpty()) TextLine(stringResource(R.string.read_wrong), { reading = true }, Modifier.weight(1f), !doing.busy, shades.sub)
            TextLine(stringResource(R.string.ignore_message), ::ignore, Modifier.weight(1f), !doing.busy, shades.sub)
        }
        Gap(12)
    }
    if (reading) Read(m) { reading = false }
    if (ignoring) IgnoreOlder(older) { ignoring = false }
    if (typing) {
        val sum = rememberSum(given.amount ?: m.fx?.total, Accepts(min = BigDecimal("0.01")))
        AmountSheet(stringResource(R.string.how_much_in, m.unit.ifEmpty { Money.main }), listOfNotNull(m.title.ifEmpty { null }, m.amount?.let { Money.of(m.currency, it) }).joinToString(", "), sum, stringResource(R.string.use_it), doing, { typing = false }) { typing = false; given = given.copy(amount = it) }
    }
}

/** What an InstaPay transfer was for. What an answer asks for next stands right under it. */
@Composable
private fun ColumnScope.WhatFor(m: Message, given: Given, people: List<Who>, onGiven: (Given) -> Unit) {
    val s = m.suggest ?: Message.Suggestion()
    val incoming = m.direction == "in"
    val open = people.filterNot { it.isArchived }.sortedBy { p -> s.people.indexOf(p.uid).let { if (it < 0) s.people.size else it } }
    val who = people.find { it.uid == given.uid }
    Title(stringResource(if (incoming) R.string.what_is_this_money else R.string.what_was_it_for))
    val why = because(m, given, who)
    if (why.isNotEmpty()) Words(why, 14, 500, shades.sub, Modifier.padding(start = 4.dp, top = 2.dp), line = 20)
    Gap(6)
    @Composable fun way(about: String, name: Int, sub: String, can: Boolean = true, more: @Composable ColumnScope.() -> Unit = {}) {
        Pick(stringResource(name), sub, given.about == about, can) { if (given.about != about) onGiven(given.copy(about = about, uid = s.uid.takeIf { about == Message.DEBT && s.about == about }, bill = s.bill.takeIf { about == Message.BILL }, rest = null, words = null)) }
        AnimatedVisibility(given.about == about, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { Column(Modifier.fillMaxWidth().padding(start = 18.dp, bottom = 10.dp), content = more) }
    }
    way(Message.DEBT, R.string.a_debt, stringResource(if (open.isEmpty()) R.string.add_person_first else if (incoming) R.string.a_debt_in else R.string.a_debt_out), open.isNotEmpty()) {
        Small(stringResource(if (incoming) R.string.who_sent_it else R.string.who_got_it))
        Some(open, { it.uid == given.uid }) { p ->
            val sum = Money.egp(p.balance.abs())
            Pick(p.fullName, when (p.balance.signum()) { 0 -> stringResource(R.string.nothing_open); 1 -> stringResource(R.string.owes_you_small, sum); else -> stringResource(R.string.you_owe_small, sum) }, p.uid == given.uid) { onGiven(given.copy(uid = p.uid, rest = null)) }
        }
        if (who != null) {
            val asks = m.settles(who).how == Settles.How.MORE
            val more = Money.egp(m.settles(who).amount)
            if (!asks) Words(settled(m, who, given), 15, 700, modifier = Modifier.padding(4.dp), line = 21)
            else {
                Small(stringResource(R.string.what_is_the_rest))
                Words(stringResource(if (incoming) R.string.they_owe_so_more else R.string.you_owe_so_more, who.fullName, Money.egp(who.balance.abs()), more), 14, 500, shades.sub, Modifier.padding(start = 4.dp, bottom = 6.dp), line = 20)
                Pick(stringResource(if (incoming) R.string.i_owe_them_now else R.string.they_owe_me_now, who.fullName, more), "", given.rest == Message.DEBT) { onGiven(given.copy(rest = Message.DEBT)) }
                Pick(stringResource(if (incoming) R.string.mine_to_keep else R.string.gave_no_debt), "", given.rest == Message.NO_DEBT) { onGiven(given.copy(rest = Message.NO_DEBT)) }
            }
        }
    }
    if (!incoming) way(Message.BILL, R.string.a_bill, stringResource(if (s.bills.isEmpty()) R.string.no_open_bill else R.string.choose_which), s.bills.isNotEmpty()) {
        val sent = m.inPounds ?: BigDecimal.ZERO
        // The likely one first, then whatever costs about as much.
        val order = remember(s.bills) { s.bills.sortedWith(compareBy({ it.id != s.bill }, { (it.left - sent).abs() })) }
        Some(order, { it.id == given.bill }) { Pick(it.name, Money.egp(it.left), it.id == given.bill) { onGiven(given.copy(bill = it.id)) } }
        s.bills.find { it.id == given.bill }?.let { Words(if (it.left.compareTo(sent) == 0 || m.foreign) stringResource(R.string.bill_is_paid, it.name) else stringResource(R.string.bill_is_paid_of, it.name, Money.egp(it.left)), 15, 700, modifier = Modifier.padding(4.dp), line = 21) }
    }
    way(Message.OWN, R.string.my_own_accounts, stringResource(R.string.only_moves))
    way(Message.NO_DEBT, R.string.something_else, stringResource(R.string.few_words)) {
        val text = rememberTextFieldState(given.words.orEmpty())
        val now by rememberUpdatedState(given)
        LaunchedEffect(text) { snapshotFlow { text.text.toString() }.collect { if (now.about == Message.NO_DEBT && it != now.words.orEmpty()) onGiven(now.copy(words = it)) } }
        Field(text, stringResource(R.string.what_it_was), limit = 60)
    }
}

/** An answer to pick: the whole row, with what it means under it. */
@Composable
private fun Pick(title: String, sub: String, on: Boolean, can: Boolean = true, onPick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.padding(bottom = 8.dp).fillMaxWidth().clip(shape).background(shades.panel).border(2.dp, if (on) shades.mark else Color.Transparent, shape).selectable(on, can, Role.RadioButton, onClick = onPick).heightIn(56.dp).padding(14.dp, 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).border(2.dp, if (on) shades.mark else if (can) shades.sub else shades.line, CircleShape), Alignment.Center) { if (on) Box(Modifier.size(12.dp).clip(CircleShape).background(shades.mark)) }
        Column(Modifier.weight(1f)) {
            Words(title, 16, 700, if (can) Color.Unspecified else shades.sub, line = 22)
            if (sub.isNotEmpty()) Words(sub, 14, 500, shades.sub, line = 20)
        }
    }
}

/** The first few of a long list, the picked one always among them, and a button for the rest. */
@Composable
private fun <T> Some(all: List<T>, picked: (T) -> Boolean, row: @Composable (T) -> Unit) {
    var every by rememberSaveable { mutableStateOf(all.size <= 5 || all.drop(4).any(picked)) }
    for (one in if (every) all else all.take(4)) row(one)
    if (!every) QuietButton(stringResource(R.string.show_all), { every = true }, Modifier.fillMaxWidth().padding(bottom = 8.dp), fill = shades.up)
}

@Composable
private fun Small(text: String) = Words(text, 15, 700, shades.sub, Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp).semantics { heading() }, line = 21)

/** A button that is only words. */
@Composable
private fun TextLine(text: String, onClick: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, ink: Color = shades.word) =
    Box(modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(48.dp).padding(8.dp, 6.dp), Alignment.Center) { Words(text, 15, 700, ink, line = 21, align = TextAlign.Center) }

/** Why the app thinks so, while its own suggestion is what stands there. */
@Composable
private fun because(m: Message, given: Given, who: Who?): String {
    val s = m.suggest ?: return ""
    if (given.about != (if (s.bill != null) Message.BILL else s.about) || given.about == Message.DEBT && given.uid != s.uid || given.bill != s.bill) return ""
    return when (s.why) {
        "reference" -> stringResource(R.string.why_reference)
        "name" -> who?.let { stringResource(R.string.why_name, it.fullName) }
        "name_before" -> stringResource(R.string.why_name_before)
        "amount_before" -> stringResource(R.string.why_amount_before)
        "exact" -> who?.let { stringResource(if (m.direction == "in") R.string.why_exact_in else R.string.why_exact_out, it.fullName) }
        "settled" -> stringResource(R.string.why_settled)
        "bill" -> s.bills.find { it.id == s.bill }?.let { stringResource(R.string.why_bill, it.name) }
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
        Panel(Modifier.fillMaxWidth()) { AsWritten(m.rawText, Modifier.fillMaxWidth()) }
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
        MainButton(stringResource(R.string.go_on), { doing.go({ wallet.change("POST", "$BANK_SMS/${m.id}/reading", body("kind" to what, "amount" to amount, "digits" to digits, "name" to name.text.toString())) }) { onClose() } }, enabled = what.isNotEmpty(), busy = doing.busy)
    }
}

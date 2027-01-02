package com.alphaassets.wfa.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Converted
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Held
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Sum
import com.alphaassets.core.body
import com.alphaassets.core.recount
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Chip
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Keys
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Typed
import com.alphaassets.wfa.design.UpTo
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.crowded
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.room
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.tiny
import com.alphaassets.wfa.design.type
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One amount, typed on the app's keypad. [line] says what it would do. [needsServer]: a figure that replaces another one can't wait for a connection. [small] keys leave room for [extras]; [head] comes before the amount. [unit]: see [Typed]. */
@Composable
fun AmountSheet(title: String, sub: String, sum: MutableState<Sum>, button: String, doing: Doing, onClose: () -> Unit, line: String = "", needsServer: Boolean = true, enabled: Boolean = true, small: Boolean = false, unit: String = "",
                head: @Composable ColumnScope.() -> Unit = {}, extras: @Composable ColumnScope.() -> Unit = {}, onSave: (BigDecimal) -> Unit) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    val ready = sum.value.ready()
    val can = ready != null && enabled && (online || !needsServer)
    fun save() { if (can && !doing.busy) onSave(ready) }
    val tight = far
    val typed = @Composable { UpTo(if (tight) 1.2f else 9f) { Typed(sum.value, if (tiny) 36 else fit(42, 48), if (tiny) 20 else fit(22, 24), Modifier.fillMaxWidth(), unit = unit, beside = tiny) } }
    Sheet(onClose, title, sub, foot = {
        Refusal(doing)
        if (doing.problem != null) Gap(10)
        if (tight) typed()
        Keys(sum, high = if (tiny) 44.dp else if (small) 48.dp else fit(48, 54).dp, onEnter = { save() })
        Gap(if (tiny) 8 else 10)
        if (needsServer && !online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(button, ::save, enabled = can, busy = doing.busy)
    }) {
        head()
        if (!tight) typed()
        Words(if (sum.value.fresh && line.isEmpty()) stringResource(R.string.type_to_replace) else line, 14, 600, shades.sub, Modifier.heightIn(20.dp), line = 20)
        Gap(if (tiny) 8 else 12)
        extras()
    }
}

/** The sheet is longer than the screen. So the amount stands right above the keys, where it stays in sight while it is typed. */
val far: Boolean @Composable get() = crowded || room() < 450.dp

/** One number of a form. [unit]: what it counts, when it isn't money. With [doing] it is saved right away: the server may say no, so the sheet stays until [onDone] closes it. */
@Composable
fun AskNumber(title: String, start: BigDecimal?, onClose: () -> Unit, accepts: Accepts = Accepts(min = BigDecimal.ZERO), unit: String = "", doing: Doing? = null, sub: String = "", onDone: (BigDecimal) -> Unit) {
    val sum = rememberSum(start, accepts)
    val (value, most) = sum.value.value to accepts.max
    val line = if (value != null && most != null && value > most) stringResource(R.string.no_more_than, if (unit.isEmpty()) Money.egp(most) else "${Money.plain(most)}\u00A0$unit") else ""
    AmountSheet(title, sub, sum, stringResource(if (doing == null) R.string.done else R.string.save), doing ?: rememberDoing(), onClose, line, needsServer = doing != null, unit = unit) { onDone(it); if (doing == null) onClose() }
}

/** An amount in another currency, and what it comes to: the server knows the rates, so it needs a connection. [card]: with the fee of that card. [last]: what was asked before. */
@Composable
fun AskForeign(title: String, sub: String, card: Int?, currencies: List<String>, last: Converted?, onClose: () -> Unit, onDone: (Converted) -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    val sum = rememberSum(last?.amount, Accepts(min = BigDecimal("0.01")))
    var picked by rememberSaveable { mutableStateOf(last?.currency.orEmpty()) }
    val currency = picked.ifEmpty { currencies.find { it == "USD" } ?: currencies.firstOrNull().orEmpty() }          // the list may still be on its way
    AmountSheet(title, sub, sum, stringResource(R.string.done), doing, onClose, enabled = currency.isNotEmpty(), unit = currency, small = true, extras = {
        if (currencies.isEmpty()) Words(stringResource(R.string.no_rates), 15, 600, modifier = Modifier.padding(bottom = 12.dp), line = 21) else Choices("", currencies.map { it to it }, currency, row = true) { picked = it }
    }) { amount -> doing.go({ wallet.ask("${Paths.RATES}/convert?amount=${amount.toPlainString()}&currency=$currency${card?.let { "&card_id=$it" }.orEmpty()}").read<Converted>() }) { onDone(it); onClose() } }
}

/** A few words to go with something. The keyboard opens by itself. [button]: what it does next, when the words were all that was missing. [empty]: nothing is an answer too. With [doing] they are saved right away: the sheet stays until [onDone] closes it, so that they aren't lost when the server says no. [label]: what they are, when they aren't a note. */
@Composable
fun NoteSheet(title: String, start: String, onClose: () -> Unit, limit: Int = 300, sub: String = "", button: String? = null, empty: Boolean = button == null, lines: Int = 1, doing: Doing? = null, label: String = stringResource(R.string.note),
              keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = if (lines == 1) ImeAction.Done else ImeAction.Default), onDone: (String) -> Unit) = Sheet(onClose, title, sub) {
    val text = rememberTextFieldState(start)
    val focus = remember { FocusRequester() }
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { focus.requestFocus() }
    val can = (empty || text.text.isNotBlank()) && (online || doing == null)
    fun done() { if (can && doing?.busy != true) { onDone(text.text.toString().trim()); if (doing == null) onClose() } }
    Field(text, label, Modifier.focusRequester(focus), keyboard, if (lines == 1) ({ done() }) else null, lines = lines, limit = limit)
    Gap(12)
    if (doing != null) Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (doing != null && !online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    MainButton(button ?: stringResource(R.string.done), ::done, enabled = can, busy = doing?.busy == true)
}

/** Which day. Days that haven't come yet can only be picked where they make sense: [later]. [past]: how many years back there may be a reason to go. [onNone]: no day is an answer too. [from]: no day before this one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DaySheet(day: LocalDate?, onClose: () -> Unit, later: Boolean = false, past: Int = 10, from: LocalDate? = null, onNone: (() -> Unit)? = null, onPick: (LocalDate) -> Unit) {
    val today = LocalWallet.current.today()
    fun LocalDate.stamp() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val state = rememberDatePickerState(day?.stamp(), (day ?: today).stamp(), yearRange = today.year - past..today.year + (if (later) 5 else 0), selectableDates = object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long) = (later || utcTimeMillis <= today.stamp()) && (from == null || utcTimeMillis >= from.stamp())
        override fun isSelectableYear(year: Int) = later || year <= today.year
    })
    fun pick(picked: LocalDate) { onPick(picked); onClose() }
    LaunchedEffect(state.selectedDateMillis) { state.selectedDateMillis?.let { val picked = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate(); if (picked != day) pick(picked) } }
    Sheet(onClose, stringResource(R.string.which_day)) {
        if (onNone != null) QuietButton(stringResource(R.string.no_day), { onNone(); onClose() }, Modifier.fillMaxWidth())
        else Abreast {
            QuietButton(stringResource(R.string.today), { pick(today) })
            QuietButton(stringResource(R.string.yesterday), { pick(today.minusDays(1)) })
        }
        DatePicker(state, Modifier.calendar(), title = null, headline = null, showModeToggle = false, colors = DatePickerDefaults.colors(containerColor = shades.bg, todayContentColor = shades.word, todayDateBorderColor = shades.word))
    }
}

/** Which month, from [from] to [to]. [none]: what it is called when there is none, where that is an answer too. With [doing] it is saved right away, and the sheet stays until [onPick] closes it. */
@Composable
fun MonthSheet(title: String, month: YearMonth?, from: YearMonth, to: YearMonth, onClose: () -> Unit, none: String = "", doing: Doing? = null, onPick: (YearMonth?) -> Unit) = Sheet(onClose, title) {
    var year by rememberSaveable { mutableIntStateOf((month ?: from).year.coerceIn(from.year, to.year)) }
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    val can = doing == null || online && !doing.busy
    fun pick(picked: YearMonth?) { if (picked == month) onClose() else { onPick(picked); if (doing == null) onClose() } }
    if (doing != null) Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (doing != null && !online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    if (none.isNotEmpty()) { QuietButton(none, { pick(null) }, Modifier.fillMaxWidth(), if (month == null) Icons.check else null, enabled = can); Gap(6) }
    Pager("$year", year > from.year, year < to.year, { year-- }, { year++ }, year = true)
    Gap(4)
    val columns = if (LocalDensity.current.fontScale > 1.6f) 2 else 3
    (1..12).chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            row.forEach { number ->
                val one = YearMonth.of(year, number)
                val on = one == month
                Box(Modifier.weight(1f).heightIn(48.dp).clip(RoundedCornerShape(14.dp)).background(if (on) shades.accent else shades.panel).selectable(on, can && one in from..to, Role.RadioButton) { pick(one) }, Alignment.Center) {
                    Words(days.months[number - 1], 16, 700, if (on) shades.onAccent else if (one in from..to) shades.ink else shades.quiet, line = 22)
                }
            }
        }
    }
}

/** The calendar is made for 360 dp. It takes the sheet's edges too, and is drawn smaller where even that isn't enough, so that no day is cut off. */
private fun Modifier.calendar() = layout { it, limits ->
    val most = limits.maxWidth + 40.dp.roundToPx()
    val wide = maxOf(360.dp.roundToPx(), limits.maxWidth)
    val put = it.measure(limits.copy(minWidth = wide, maxWidth = wide))
    val part = minOf(1f, most.toFloat() / wide)
    layout(limits.maxWidth, (put.height * part).roundToInt()) {
        put.placeWithLayer((limits.maxWidth - wide) / 2, 0) { scaleX = part; scaleY = part; transformOrigin = TransformOrigin(.5f, 0f) }
    }
}

/** Today, Yesterday, 12 Dec, on a button. */
@Composable
fun dayName(day: LocalDate): String {
    val today = LocalWallet.current.today()
    return when (day) { today -> stringResource(R.string.today); today.minusDays(1) -> stringResource(R.string.yesterday); else -> days.weekday(day) }
}

/** A few choices next to each other, one of them picked. [row]: on one line that scrolls sideways, where a keypad needs the room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choices(title: String, all: List<Pair<T, String>>, picked: T?, row: Boolean = false, fill: Color = shades.panel, onPick: (T) -> Unit) {
    if (title.isNotEmpty()) Words(title, 14, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 6.dp))
    if (row) Strip(all, picked, fill, onPick = onPick)
    else FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) { all.forEach { (what, name) -> Chip(name, what == picked, { onPick(what) }, fill) } }
    Gap(12)
}

/** Choices on one line that moves sideways. The picked one is always in view. */
@Composable
fun <T> Strip(all: List<Pair<T, String>>, picked: T?, fill: Color = shades.panel, scroll: ScrollState = rememberScrollState(), onPick: (T) -> Unit) {
    var spot by remember { mutableStateOf<IntRange?>(null) }
    LaunchedEffect(spot, scroll.viewportSize) {
        val (place, wide) = (spot ?: return@LaunchedEffect) to scroll.viewportSize
        if (wide > 0) if (place.first < scroll.value) scroll.animateScrollTo(place.first) else if (place.last > scroll.value + wide) scroll.animateScrollTo(place.last - wide)
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll), Arrangement.spacedBy(8.dp)) {
        all.forEach { (what, name) -> Box(if (what == picked) Modifier.onPlaced { val from = it.positionInParent().x.toInt(); spot = from..from + it.size.width } else Modifier) { Chip(name, what == picked, { onPick(what) }, fill) } }
    }
}

/** The bank's balance, as the bank shows it now. */
@Composable
fun NewBalance(bank: Held, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val sum = rememberSum(bank.amount.takeUnless { bank.hidden }, Accepts(negative = true))
    val unit = bank.currency.ifEmpty { Money.main }
    var note by rememberSaveable { mutableStateOf("") }
    var noting by remember { mutableStateOf(false) }
    val change = sum.value.value?.subtract(bank.amount).takeUnless { bank.hidden }
    val line = when {
        change == null -> ""
        change.signum() == 0 -> if (sum.value.fresh) "" else stringResource(R.string.no_change)
        change.signum() < 0 -> stringResource(R.string.less_than_now, Money.of(unit, change.abs()))
        else -> stringResource(R.string.more_than_now, Money.of(unit, change))
    }
    val saved = stringResource(R.string.balance_saved, bank.name)
    val go = LocalGo.current
    AmountSheet(stringResource(R.string.new_balance_of, bank.name), "", sum, stringResource(R.string.save), doing, onClose, line, unit = bank.currency, extras = {
        Abreast {
            QuietButton(note.ifEmpty { stringResource(R.string.add_note) }, { noting = true }, icon = Icons.edit, high = 46.dp)
            if (bank.place == Held.Place.BANK && bank.currency.isEmpty()) QuietButton(stringResource(R.string.its_my_paycheck), { onClose(); go(Place.Paycheck(bank.id)) }, icon = Icons.paycheck, high = 46.dp)
        }
        Gap(12)
    }) { amount -> doing.go({ wallet.change("POST", "/api/dashboard/payroll", body("account_id" to bank.id, "amount" to amount, "description" to note)) }) { voice.say(saved); onClose() } }
    if (noting) NoteSheet(stringResource(R.string.add_note), note, { noting = false }) { note = it }
}

/** What a credit card has left now. The difference is recorded as something spent or paid, so it needs a word about what it was. */
@Composable
fun UpdateCard(card: Held, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val sum = rememberSum(card.amount, Accepts(min = BigDecimal.ZERO))
    var note by rememberSaveable { mutableStateOf("") }
    var noting by remember { mutableStateOf(false) }
    val change = sum.value.value?.subtract(card.amount)
    val line = when {
        change == null -> ""
        change.signum() == 0 -> if (sum.value.fresh) "" else stringResource(R.string.no_change)
        change.signum() < 0 -> stringResource(R.string.card_spent, Money.egp(change.abs()))
        else -> stringResource(R.string.card_paid, Money.egp(change))
    }
    val saved = stringResource(R.string.card_saved, card.name)
    var asked by remember { mutableStateOf(false) }          // Save was pressed and only the words were missing
    fun save(amount: BigDecimal, what: String) = doing.go({ wallet.change("POST", "/api/dashboard/cc-balance", body("card_id" to card.id, "balance" to amount, "description" to what, "date" to wallet.today())) }) { voice.say(saved); onClose() }
    AmountSheet(stringResource(R.string.left_on_card, card.name), stringResource(R.string.left_on_card_text), sum, stringResource(R.string.save), doing, onClose, line, extras = {
        QuietButton(note.ifEmpty { stringResource(R.string.what_was_it) }, { noting = true }, Modifier.fillMaxWidth(), Icons.edit, high = 46.dp); Gap(12)
    }) { amount ->
        if (change != null && change.signum() != 0 && note.isEmpty()) { asked = true; noting = true } else save(amount, note)
    }
    if (noting) NoteSheet(stringResource(R.string.what_was_it), note, { noting = false; asked = false }, sub = stringResource(R.string.what_was_it_text), button = if (asked) stringResource(R.string.save) else null) {
        note = it
        if (asked) sum.value.ready()?.let { amount -> save(amount, it) }
    }
}

/** Paying a card's statement, wholly or in part. [first]: the card, when it was the card that was pressed. [bank]: the bank, when it was the bank. */
@Composable
fun PayCard(d: Dashboard, first: Int?, onClose: () -> Unit, bank: Int? = null) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val cards = d.cards.filterNot { it.unused }
    val banks = d.banks.filterNot { it.unused || it.foreign }
    val hide = balanceHidden()
    var id by rememberSaveable { mutableStateOf(first ?: cards.singleOrNull()?.id ?: cards.maxByOrNull { it.statementDue.total }?.id) }
    var bankId by rememberSaveable { mutableStateOf(bank ?: banks.singleOrNull()?.id) }          // from a card and with several banks nothing is picked: whose money moves is not for the app to guess
    var myself by rememberSaveable { mutableStateOf(false) }
    var day by rememberSaveable { mutableStateOf(wallet.today()) }
    var dating by remember { mutableStateOf(false) }
    val card = cards.find { it.id == id } ?: return
    val due = card.statementDue.total
    val sum = key(card.id) { rememberSum(due.takeIf { it.signum() > 0 }, Accepts(min = BigDecimal("0.01"))) }
    val amount = sum.value.value
    val payer = banks.find { it.id == bankId }.takeIf { !myself }
    val line = if (amount == null || amount.signum() <= 0) "" else listOfNotNull(
        when { due.signum() <= 0 -> null; amount < due -> stringResource(R.string.leaves_to_pay, Money.egp(due - amount)); else -> stringResource(R.string.pays_all) },
        if (payer != null) stringResource(R.string.after_payment, payer.name, Money.egp(payer.balance - amount)).takeUnless { hide } else if (!myself) stringResource(R.string.pick_payer) else null,
        stringResource(R.string.stays_as_credit, Money.egp(amount - due)).takeIf { amount > due }).joinToString("\n")
    val choose = first == null && cards.size > 1            // the cards then stand right under the title, which names the chosen one
    AmountSheet(stringResource(R.string.pay_card, card.name), if (choose) "" else stringResource(R.string.pay_card_text), sum, stringResource(R.string.pay), doing, onClose, line, enabled = payer != null || myself, small = true, head = {
        if (choose) Choices("", cards.map { it.id to it.name }, card.id, row = true) { id = it }
    }, extras = {
        Choices(stringResource(R.string.paid_from), banks.map { it.id to it.name } + (-1 to stringResource(R.string.bank_myself)), if (myself) -1 else bankId, row = true) { if (it == -1) myself = true else { myself = false; bankId = it } }
        QuietButton(dayName(day), { dating = true }, Modifier.fillMaxWidth(), Icons.clock, high = 46.dp); Gap(12)
    }) { paid ->
        doing.go({ wallet.change("POST", "/api/cc/pay-statement", body("card_id" to card.id, "amount" to paid, "bank_id" to payer?.id, "date" to day)) }) { answer ->
            // The server's "statement_left" also counts installments that only the next statement bills.
            val (owed, next) = answer.json.amount("still_owed") to answer.json.amount("statement_left")
            voice.say(from.getString(R.string.paid_amount, Money.egp(paid)) + " " + when {
                owed != null && owed.signum() > 0 -> from.getString(R.string.owed_now, Money.egp(owed))
                next != null && next.signum() > 0 -> from.getString(R.string.next_has, Money.egp(next))
                else -> from.getString(R.string.statement_paid)
            })
            onClose()
        }
    }
    if (dating) DaySheet(day, { dating = false }) { day = it }
}

fun JsonObject.word(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.amount(name: String): BigDecimal? = word(name).toBigDecimalOrNull()

/** The first bank: a name, then what it holds now. */
@Composable
fun AddBank(id: Int?, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val name = rememberTextFieldState()
    var named by rememberSaveable { mutableStateOf(false) }
    val sum = rememberSum(accepts = Accepts(negative = true))
    if (!named) return Sheet(onClose, stringResource(R.string.your_bank), stringResource(R.string.bank_name_text)) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        fun next() { if (name.text.isNotBlank()) named = true }
        Field(name, stringResource(R.string.name), Modifier.focusRequester(focus), KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next), { next() }, limit = 40, hint = stringResource(R.string.bank_name_hint))
        Gap(14)
        MainButton(stringResource(R.string.go_on), ::next, enabled = name.text.isNotBlank())
    }
    val called = name.text.toString().trim()
    val saved = stringResource(R.string.balance_saved, called)
    AmountSheet(stringResource(R.string.balance_now), stringResource(R.string.new_balance_of, called), sum, stringResource(R.string.save), doing, onClose) { amount ->
        doing.go({
            if (id == null) wallet.change("POST", "/api/accounts", body("kind" to "bank", "name" to called, "balance" to amount))
            else { wallet.change("PUT", "/api/accounts/$id", body("name" to called)); wallet.change("POST", "/api/dashboard/payroll", body("account_id" to id, "amount" to amount, "description" to "")) }
        }) { voice.say(saved); onClose() }
    }
}

/** The whole wallet of cash, note by note. */
@Composable
fun CountCash(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val before = known<JsonObject>("/api/dashboard/cash")
    val notes = notes().map(Money::plain)
    val counts = notes.map { note -> key(note) { rememberTextFieldState() } }
    // What the phone kept may be from before the last count, so nothing is saved until the server has said what is there now.
    val opened = rememberSaveable { System.currentTimeMillis() }
    val fresh = before.at >= opened
    var filled by rememberSaveable { mutableStateOf(emptyMap<String, Int>()) }
    LaunchedEffect(before.at, notes) {
        val last = before.value ?: return@LaunchedEffect
        val says = notes.associateWith { last.amount(it)?.toInt()?.coerceAtLeast(0) ?: 0 }
        val next = recount(notes.indices.associate { notes[it] to counts[it].number() }, filled, says)
        notes.forEachIndexed { i, note -> if (counts[i].number() != next[note]) counts[i].put(next[note] ?: 0) }
        filled = says
    }
    val total = notes.indices.sumOf { notes[it].toBigDecimal() * counts[it].number().toBigDecimal() }
    val saved = stringResource(R.string.cash_saved)
    Page(stringResource(R.string.count_cash), onBack, Modifier.imePadding(), end = { Words(Money.egp(total), 18, 800, modifier = Modifier.padding(end = 10.dp), tight = -1f) }) {
        Words(stringResource(R.string.count_cash_text), 15, 500, shades.sub, Modifier.padding(bottom = 10.dp), line = 21)
        notes.forEachIndexed { i, note -> NoteRow(note, counts[i]); Gap(8) }
        Gap(6)
        Refusal(doing)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(vertical = 6.dp))
        Gap(6)
        MainButton(stringResource(R.string.save_amount, Money.egp(total)), {
            doing.go({ wallet.change("POST", "/api/dashboard/cash", body("denominations" to notes.indices.associate { notes[it] to counts[it].number() })) }) { voice.say(saved); onBack() }
        }, enabled = online && fresh, busy = doing.busy)
        Gap(24)
    }
}

private fun TextFieldState.number(): Int = Money.western(text.toString()).filter(Char::isDigit).take(5).toIntOrNull() ?: 0
private fun TextFieldState.put(count: Int) = edit { replace(0, length, if (count > 0) "$count" else "") }

@Composable
private fun NoteRow(note: String, count: TextFieldState) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(shades.panel).heightIn(56.dp).padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
    val name = noteName(note.toBigDecimal())
    Column(Modifier.weight(1f)) {
        Words(name, 16, 700, line = 22)
        val worth = note.toBigDecimal() * count.number().toBigDecimal()
        if (worth.signum() > 0) Words(Money.amount(worth), 13, 500, shades.sub, line = 18)
    }
    IconButton(Icons.minus, stringResource(R.string.one_less, name), { count.put((count.number() - 1).coerceAtLeast(0)) }, enabled = count.number() > 0)
    Count(count, stringResource(R.string.how_many, name))
    IconButton(Icons.plus, stringResource(R.string.one_more, name), { count.put(count.number() + 1) })
}

@Composable
private fun Count(count: TextFieldState, says: String) = BasicTextField(count, Modifier.width(66.dp).clip(RoundedCornerShape(12.dp)).background(shades.up).heightIn(44.dp).padding(8.dp, 9.dp).semantics { contentDescription = says },
    inputTransformation = { if (length > 5 || asCharSequence().any { !it.isDigit() }) revertAllChanges() }, textStyle = type(18, 700, 26).copy(color = shades.ink, textAlign = TextAlign.Center),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(shades.accent),
    decorator = { inner -> Box(contentAlignment = Alignment.Center) { if (count.text.isEmpty()) Words("0", 18, 700, shades.quiet, line = 26); inner() } })

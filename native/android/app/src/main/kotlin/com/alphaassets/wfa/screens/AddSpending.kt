package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Added
import com.alphaassets.core.Category
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Failure
import com.alphaassets.core.Held
import com.alphaassets.core.Money
import com.alphaassets.core.Spending
import com.alphaassets.core.Sum
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.core.held
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Busy
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Keys
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Typed
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.narrow
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.tiny
import java.math.BigDecimal
import kotlin.math.absoluteValue

/** What was bought, and with which card. */
@Composable
fun AddSpending(from: String, onClose: () -> Unit) {
    val shown = known<Dashboard>("/api/dashboard")
    // The cards are read from the phone first, a blink. Starting with fewer of them could leave the entry on the wrong one.
    if (shown.value == null && shown.failure == null) Busy(Modifier.background(shades.bg)) else Entry(shown.value, from, onClose)
}

/** The card a purchase is paid from is swiped to, not chosen from a list. */
@Composable
private fun Entry(dashboard: Dashboard?, from: String, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    val spending = known<Spending>("/api/spending").value
    val (cash, saved) = stringResource(R.string.cash) to stringResource(R.string.savings)
    val cards = remember(dashboard, cash) {
        dashboard?.held(cash, saved)?.filter { it.place != Held.Place.SAVINGS }?.asReversed() ?: listOf(Held(Held.Place.CASH, null, cash, BigDecimal.ZERO))
    }
    /** Kept by its name, not by its place in the row: after the app was closed in between, the row may have changed. */
    var chosen by rememberSaveable { mutableStateOf(from.ifEmpty { wallet.settings.value.lastPaidFrom }) }
    val size by rememberUpdatedState(cards.size)
    val pager = remember { PagerState(cards.indexOfFirst { it.key == chosen }.coerceAtLeast(0)) { size } }
    LaunchedEffect(pager.settledPage, cards) { cards.getOrNull(pager.settledPage)?.let { chosen = it.key } }
    val sum = rememberSum(accepts = Accepts(min = BigDecimal("0.01")))
    var category by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable { mutableStateOf(wallet.today()) }
    var lower by rememberSaveable(chosen) { mutableStateOf<Boolean?>(null) }
    var asked by rememberSaveable { mutableStateOf("") }
    var same by remember { mutableStateOf<Waiting?>(null) }
    val card = cards[pager.currentPage.coerceAtMost(cards.lastIndex)]
    val bank = spending?.banks?.find { it.id == card.id }.takeIf { card.place == Held.Place.BANK }
    /** A bank that sends messages takes its money off by itself; the others only when the person leaves this on. */
    val takeOff = card.place == Held.Place.BANK && (lower ?: (bank?.sms == false))

    fun finish(added: Added) {
        when (added) {
            is Added.NeedsYou -> { same = added.change; return }
            is Added.Waits -> voice.say(res.getString(R.string.saved_on_phone))
            is Added.Sent -> if (card.place == Held.Place.CASH) voice.say(res.getString(R.string.saved_recount), res.getString(R.string.count_cash)) { go(Place.Count) } else voice.say(res.getString(R.string.saved))
        }
        onClose()
    }
    fun save() {
        val amount = sum.value.ready() ?: return
        doing.go({
            wallet.set { it.copy(lastPaidFrom = card.key) }
            val title = res.getString(R.string.entry_title, note.ifEmpty { category }.ifEmpty { res.getString(R.string.spending) }, Money.egp(amount))
            if (card.place == Held.Place.CARD) {
                val words = note.ifEmpty { category }.ifEmpty { res.getString(R.string.card_purchase) }
                wallet.add(Waiting.SPENDING, "POST", "/api/cc/transaction", body("card_id" to card.id, "amount" to amount, "type" to "Debit", "description" to words, "date" to day), title, card.name, category)
            } else {
                val fromCash = card.place == Held.Place.CASH
                wallet.add(Waiting.SPENDING, "POST", "/api/spending", body("source" to if (fromCash) "cash" else "bank", "account_id" to card.id, "amount" to amount, "day" to day, "category" to category,
                    "merchant" to note.take(80), "note" to if (note.length > 80) note else "", "take_off" to takeOff), title, card.name)
            }
        }, ::finish)
    }

    val window = LocalWindowInfo.current.containerSize
    val (wide, high) = with(LocalDensity.current) { window.width.toDp() to window.height.toDp() }
    val flat = wide > 600.dp && high < 600.dp                    // a phone on its side: the keypad moves next to the card
    val top: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState())) {
            HorizontalPager(pager, Modifier.fillMaxWidth(), PaddingValues(horizontal = 28.dp), pageSpacing = 10.dp, key = { cards[it].key }) { page ->
                val away = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                Face(cards[page], sum.value, away, if (cards[page].key == card.key) takeOff else null) { lower = it }
            }
            Gap(fit(8, 12))
            Categories(spending?.categories.orEmpty(), category) { category = if (category == it) "" else it }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
                QuietButton(dayName(day), { asked = "day" }, Modifier.weight(1f), Icons.clock, high = 46.dp)
                QuietButton(note.ifEmpty { stringResource(R.string.add_note) }, { asked = "note" }, Modifier.weight(1f), Icons.edit, high = 46.dp)
            }
            Gap(fit(8, 12))
        }
    }
    val bottom: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.padding(horizontal = 20.dp)) {
            Problem(doing.problem)
            if (doing.problem != null) Gap(10)
            Keys(sum, onEnter = ::save)
            Gap(fit(8, 12))
            MainButton(stringResource(R.string.save), ::save, enabled = sum.value.ready() != null, busy = doing.busy)
            Gap(fit(4, 8))
        }
    }
    Column(Modifier.fillMaxSize().background(shades.bg).windowInsetsPadding(WindowInsets.safeDrawing), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(fit(50, 56).dp).padding(start = 8.dp, end = 20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            IconButton(Icons.close, stringResource(R.string.close), onClose)
            Words(stringResource(R.string.add_spending), 19, 800, modifier = Modifier.semantics { heading() }, tight = -1f)
            if (cards.size > 1 && !narrow && LocalDensity.current.fontScale < 1.2f) OneLine(stringResource(R.string.swipe_to_change), 14, 12, 600, shades.sub, Modifier.weight(1f), TextAlign.End)
        }
        if (flat) Row(Modifier.fillMaxSize()) { top(Modifier.weight(1f)); bottom(Modifier.weight(1f).verticalScroll(rememberScrollState())) }
        else Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) { top(Modifier.weight(1f)); bottom(Modifier) }
    }
    when (asked) {
        "day" -> DaySheet(day, { asked = "" }) { day = it }
        "note" -> NoteSheet(stringResource(R.string.add_note), note, { asked = "" }, sub = stringResource(R.string.note_text)) { note = it }
    }
    same?.let { change -> Settle(change, { same = null }) { doing.problem = it } }
}

/** The server saved nothing yet: the entry may be there already, or it refused. */
@Composable
private fun Settle(change: Waiting, onClosed: () -> Unit, onRefused: (String) -> Unit) {
    val wallet = LocalWallet.current
    val back = LocalBack.current
    val voice = LocalVoice.current
    val saved = stringResource(R.string.saved)
    val doing = rememberDoing()
    val found = change.same
    if (found == null && !change.unsure) {                          // a plain no: what was typed is still there to be corrected
        LaunchedEffect(change.key) { try { wallet.remove(change) } catch (_: Failure) { /* then it stays among the unsent changes */ }; onRefused(change.refusal); onClosed() }
        return
    }
    fun none() = doing.go({ wallet.remove(change) }) { onClosed(); back() }
    Sheet(::none, stringResource(if (found != null) R.string.another_one else R.string.was_it_saved), if (found != null) already(found) else change.refusal) {
        MainButton(stringResource(if (found != null) R.string.add_it_too else R.string.add_it_again), { doing.go({ wallet.retry(change, anyway = found != null) }) { voice.say(saved); onClosed(); back() } }, busy = doing.busy)
        Gap(8)
        QuietButton(stringResource(R.string.it_is_the_same), ::none, Modifier.fillMaxWidth())
    }
}

/** "SAMPLE CAFE for EGP 120.00 on Wed, 23 Dec is already here." */
@Composable
fun already(same: com.alphaassets.core.Same): String =
    stringResource(R.string.already_here, same.label.ifEmpty { stringResource(R.string.a_charge) }, same.amount?.let(Money::egp) ?: "–", same.day?.let(days::weekday) ?: "–")

/** One card to pay with, and the amount on it. [away]: 0 for the one in the middle, 1 for its neighbors. */
@Composable
private fun Face(card: Held, sum: Sum, away: Float, takeOff: Boolean?, onTakeOff: (Boolean) -> Unit) {
    val (front, back) = shades.front to shades.back(1, 5)
    val ink = lerp(front.ink, back.ink, away)
    val sub = lerp(front.sub, back.sub, away)
    val amount = sum.value
    val line = when {
        card.place == Held.Place.CASH -> stringResource(R.string.has_by_count, Money.amount(card.amount))
        card.place == Held.Place.CARD -> if (amount == null) stringResource(R.string.has_left, Money.amount(card.amount)) else stringResource(R.string.has_left_leaves, Money.amount(card.amount), Money.amount(card.amount - amount))
        takeOff == true && amount != null -> stringResource(R.string.has_leaves, Money.amount(card.amount), Money.amount(card.amount - amount))
        else -> stringResource(R.string.has, Money.amount(card.amount))
    }
    Column(Modifier.fillMaxWidth().heightIn(if (tiny) 0.dp else fit(150, 176).dp).graphicsLayer { scaleY = 1f - .136f * away }.clip(RoundedCornerShape(20.dp)).background(lerp(front.bg, back.bg, away)).padding(start = 20.dp, end = 12.dp, top = fit(9, 12).dp, bottom = 2.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Words(card.name, 18, 800, ink, Modifier.weight(1f).semantics { heading() }, lines = 1, tight = -1f)
            Sign(when (card.place) { Held.Place.BANK -> Icons.bank; Held.Place.CARD -> Icons.wallet; else -> Icons.cash }, 26, sub)
        }
        Spacer(Modifier.weight(1f))
        // On a tiny phone the card leaves the tops of the categories in sight, so that they are found.
        Typed(sum, if (tiny) 34 else fit(46, 66), if (tiny) 18 else fit(23, 32), ink = ink, sub = sub)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().heightIn(48.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            Words(line, 14, 600, sub, Modifier.weight(1f).padding(vertical = 6.dp), line = 19)
            if (takeOff != null && card.place == Held.Place.BANK) Words(stringResource(R.string.take_off), 14, 700, ink, Modifier.clearAndSetSemantics { }, line = 19)
            if (takeOff != null && card.place == Held.Place.BANK) Toggle(takeOff, onTakeOff, stringResource(R.string.take_it_off, card.name), track = front.act, edge = front.sub, knob = front.sub)
        }
    }
}

@Composable
private fun Categories(all: List<Category>, picked: String, onPick: (String) -> Unit) {
    if (all.isEmpty()) return
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items(all, key = { it.name }) { category ->
            val on = category.name == picked
            Column(Modifier.widthIn(72.dp, 108.dp).clip(RoundedCornerShape(20.dp)).selectable(on, role = Role.RadioButton) { onPick(category.name) }.padding(vertical = 2.dp).semantics(mergeDescendants = true) { contentDescription = category.name },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(56.dp, fit(46, 56).dp).clip(RoundedCornerShape(fit(17, 20).dp)).background(if (on) shades.accent else shades.panel), Alignment.Center) { Sign(Icons.category(category.name), 26, if (on) shades.onAccent else shades.word) }
                // The app's own names are pairs, "Transport & Fuel": the first half is enough next to its picture.
                Words(if (Icons.knows(category.name)) category.name.substringBefore(" & ") else category.name, 13, if (on) 800 else 600, if (on) shades.ink else shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), lines = 1, line = 18)
            }
        }
    }
    Gap(fit(4, 8))
}

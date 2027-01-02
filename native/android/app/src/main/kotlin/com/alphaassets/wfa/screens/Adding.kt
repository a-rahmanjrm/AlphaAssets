package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Added
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.Reply
import com.alphaassets.core.Same
import com.alphaassets.core.Sum
import com.alphaassets.core.Waiting
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Keys
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Typed
import com.alphaassets.wfa.design.UpTo
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.crowded
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.low
import com.alphaassets.wfa.design.narrow
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.room
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.tiny
import java.math.BigDecimal
import java.time.LocalDate

/** What every addition has. It survives turning the phone and the system closing the app. */
class Entry(val sum: MutableState<Sum>, val day: MutableState<LocalDate>, val note: MutableState<String>)

@Composable
fun rememberEntry(): Entry {
    val today = LocalWallet.current.today()
    return Entry(rememberSum(accepts = Accepts(min = BigDecimal("0.01"))), rememberSaveable { mutableStateOf(today) }, rememberSaveable { mutableStateOf("") })
}

/**
 * The page every addition is made on: its card with the amount on it, what goes with it, the app's keypad and Save. What is saved
 * waits on the phone until the server has it, so [add] never needs a connection. [said]: the words for the answer that came at once.
 * [extra]: something else that can be done with this one, in the list behind the title. [why]: it isn't saved without words, and this is what it asks for. The words then have the wide button. [more]: one more short button next to the day.
 */
@Composable
fun Adding(title: String, place: Place, entry: Entry, onClose: () -> Unit, can: Boolean = true, hint: String = "", limit: Int = 200, extra: Option? = null, why: String = "", more: Option? = null, said: (Reply) -> Unit, add: suspend (BigDecimal) -> Added, top: @Composable ColumnScope.() -> Unit) {
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    var asked by rememberSaveable { mutableStateOf("") }
    var same by remember { mutableStateOf<Waiting?>(null) }
    var day by entry.day
    var note by entry.note
    val amount = entry.sum.value.ready()
    fun save() {
        if (amount == null || !can) return
        if (why.isNotEmpty() && note.isBlank()) { asked = "why"; return }
        doing.go({ add(amount) }) { added ->
            when (added) {
                is Added.NeedsYou -> { same = added.change; return@go }
                is Added.Waits -> voice.say(res.getString(R.string.saved_on_phone))
                is Added.Sent -> said(added.reply)
            }
            onClose()
        }
    }

    val window = LocalWindowInfo.current.containerSize
    val (wide, high) = with(LocalDensity.current) { window.width.toDp() to window.height.toDp() }
    val flat = wide > 600.dp && high < 600.dp                    // a phone on its side: the keypad moves next to the card
    /** How high what is above the keypad is. The keys share what it leaves, so that all of it stays in sight. */
    var need by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    val button = if (low) 48 else fit(52, 58)
    val keys = if (flat || need == 0.dp) fit(48, 58).dp else ((room() - need - (fit(50, 56) + fit(8, 12) + button + fit(4, 8) + 4 * fit(6, 8) + 1).dp) / 5).coerceIn(44.dp, fit(48, 58).dp)
    val above: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.onSizeChanged { need = with(density) { it.height.toDp() } }) {
                top()
                val flatter = if (low) 44.dp else 46.dp
                val beside = why.isEmpty() || !narrow && LocalDensity.current.fontScale < 1.25f
                if (!beside) { WhatFor(note, true, flatter, Modifier.fillMaxWidth().padding(horizontal = 20.dp)) { asked = "note" }; Gap(8) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
                    if (why.isNotEmpty() && beside) WhatFor(note, more == null, flatter, Modifier.weight(1f)) { asked = "note" }
                    val each = if (why.isEmpty() || !beside) Modifier.weight(1f) else Modifier
                    QuietButton(dayName(day), { asked = "day" }, each, Icons.clock.takeIf { why.isEmpty() }, high = flatter)
                    if (more != null) QuietButton(more.name, more.go, each, high = flatter)
                    if (why.isEmpty()) QuietButton(note.ifEmpty { stringResource(R.string.add_note) }, { asked = "note" }, each, Icons.edit, high = flatter)
                }
                Gap(if (low) 6 else fit(8, 12))
            }
        }
    }
    val below: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.padding(horizontal = 20.dp)) {
            Refusal(doing)
            if (doing.problem != null) Gap(10)
            Keys(entry.sum, high = keys, onEnter = { save() })              // not ::save: two of those are equal, so a key would go on doing what the first one knew
            Gap(fit(8, 12))
            MainButton(stringResource(R.string.save), ::save, enabled = amount != null && can, busy = doing.busy, high = button.dp)
            Gap(fit(4, 8))
        }
    }
    Column(Modifier.fillMaxSize().background(shades.bg).windowInsetsPadding(WindowInsets.safeDrawing), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(fit(50, 56).dp).padding(start = 8.dp, end = 20.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            IconButton(Icons.close, stringResource(R.string.close), onClose)
            val other = stringResource(R.string.add_something_else)
            Row(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = other, role = Role.Button) { asked = "what" }.heightIn(48.dp).padding(horizontal = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                val name = Modifier.weight(1f, fill = false).semantics { heading() }
                if (crowded) OneLine(title, 19, 9, 800, Color.Unspecified, name, TextAlign.Start, -1f) else Words(title, 19, 800, modifier = name, tight = -1f, lines = 2)
                Sign(Icons.down, 16, shades.sub)
            }
            if (hint.isNotEmpty() && !narrow && LocalDensity.current.fontScale < 1.2f) OneLine(hint, 14, 11, 600, shades.sub, Modifier.weight(1f), TextAlign.End)
        }
        if (flat) Row(Modifier.fillMaxSize()) { above(Modifier.weight(1f)); below(Modifier.weight(1f).verticalScroll(rememberScrollState())) }
        else Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) { above(Modifier.weight(1f)); below(Modifier) }
    }
    when (asked) {
        "day" -> DaySheet(day, { asked = "" }) { day = it }
        "note" -> NoteSheet(why.ifEmpty { stringResource(R.string.add_note) }, note, { asked = "" }, limit, stringResource(if (why.isEmpty()) R.string.note_text else R.string.what_for_text)) { note = it }
        "why" -> NoteSheet(why, note, { asked = "" }, limit, stringResource(R.string.what_for_text), stringResource(R.string.save)) { note = it; save() }      // Save was pressed: with the words it goes on
        "what" -> SomethingElse(place, extra) { asked = "" }
    }
    same?.let { change -> Settle(change, { same = null }) { doing.problem = it } }
}

/** The words that have to go with something: what is asked for, and then what was written. [both]: there is room for the two next to each other. */
@Composable
private fun WhatFor(note: String, both: Boolean, high: Dp, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.heightIn(high).clip(RoundedCornerShape(14.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onClick).padding(12.dp, 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Sign(Icons.note, 18, shades.sub)
    if (note.isEmpty() || both) Words(stringResource(R.string.what_for), 15, if (note.isEmpty()) 700 else 500, if (note.isEmpty()) Color.Unspecified else shades.sub, lines = 1)
    if (note.isNotEmpty()) Words(note, 15, 700, modifier = Modifier.weight(1f), lines = 1)
}

/** Everything that is added with the +. Spending comes first, because it is what is added most. [extra]: something this page can do besides. */
@Composable
private fun SomethingElse(now: Place, extra: Option?, onClose: () -> Unit) {
    val go = LocalGo.current
    val back = LocalBack.current
    val all = listOf(Triple(Icons.spending, R.string.spending, Place.Add()), Triple(Icons.debts, R.string.money_with_someone, Place.AddDebt()), Triple(Icons.donation, R.string.donation, Place.AddDonation),
        Triple(Icons.paycheck, R.string.one_paycheck, Place.Paycheck()), Triple(Icons.cash, R.string.cash_received, Place.CashIn), Triple(Icons.cash, R.string.count_cash, Place.Count))
    Sheet(onClose, stringResource(R.string.add_something_else)) {
        if (extra != null) { Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) { MenuRow(extra.icon, extra.name, onClick = { onClose(); extra.go() }) }; Gap(10) }
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            for ((icon, name, place) in all) {
                val here = place::class == now::class
                MenuRow(icon, stringResource(name), onClick = { onClose(); if (!here) { back(); go(place) } }) { if (here) Sign(Icons.check, 20, shades.word) }
            }
        }
    }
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
fun already(same: Same): String = stringResource(R.string.already_here, same.label.ifEmpty { stringResource(R.string.a_charge) }, same.amount?.let(Money::egp) ?: "–", same.day?.let(days::weekday) ?: "–")

/** The card something is written on: what it is, and the amount. [bottom] says what it changes. */
@Composable
fun AddCard(name: String, icon: ImageVector, sum: Sum, modifier: Modifier = Modifier, fill: Color = shades.front.bg, ink: Color = shades.front.ink, sub: Color = shades.front.sub, bottom: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().heightIn(if (tiny) 0.dp else fit(150, 176).dp).clip(RoundedCornerShape(20.dp)).background(fill).padding(start = 20.dp, end = 12.dp, top = fit(9, 12).dp, bottom = 2.dp)) {
    val tight = crowded
    UpTo(if (tight) 1.2f else 9f) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            OneLine(name, 18, 13, 800, ink, Modifier.weight(1f).semantics { heading() }, TextAlign.Start, -1f)
            Sign(icon, 26, sub)
        }
        Spacer(Modifier.weight(1f))
        // On a low phone a smaller amount leaves room for the day and the note above the keypad; on a tiny one at least their tops stay in sight, so that they are found.
        val size = if (room() < 665.dp) 34 else fit(46, 66)
        Typed(sum, size, size / 2, ink = ink, sub = sub, beside = tight)
    }
    Spacer(Modifier.weight(1f))
    bottom()
}

/** One of a row to pick from: a rounded square with something in it, and its name. [inside] gets the color to draw in. [sub]: a figure under the name. */
@Composable
fun Square(name: String, on: Boolean, onClick: () -> Unit, says: String = name, sub: String = "", inside: @Composable (Color) -> Unit) = Column(
    Modifier.widthIn(72.dp, 108.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)).clip(RoundedCornerShape(20.dp)).selectable(on, role = Role.RadioButton, onClick = onClick).padding(vertical = 2.dp).semantics(mergeDescendants = true) { contentDescription = says },
    horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(56.dp, fit(46, 56).dp).clip(RoundedCornerShape(fit(17, 20).dp)).background(if (on) shades.accent else shades.panel), Alignment.Center) { inside(if (on) shades.onAccent else shades.word) }
    Words(name, 13, if (on) 800 else 600, if (on) shades.ink else shades.sub, Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = if (sub.isEmpty()) 4.dp else 0.dp), lines = if (LocalDensity.current.fontScale > 1.25f) 2 else 1, line = 18, align = TextAlign.Center)
    if (sub.isNotEmpty()) Words(sub, 13, 700, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp), lines = 1, line = 18, align = TextAlign.Center)
}

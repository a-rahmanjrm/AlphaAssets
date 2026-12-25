package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Currencies
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.core.cashOf
import com.alphaassets.core.cashWays
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** What can be in a wallet of cash, the largest first. Until the server has said so, Egypt's. */
@Composable
fun notes(): List<BigDecimal> = known<Currencies>(Paths.CURRENCY).value?.notes?.ifEmpty { null } ?: EGYPT
private val EGYPT = listOf("200", "100", "50", "20", "10", "5", "1", "0.5", "0.25").map(::BigDecimal)

/** "7 × 200 + 1 × 50" */
private fun words(way: Map<String, Int>) = way.entries.sortedByDescending { it.key.toBigDecimal() }.joinToString(" + ") { (note, count) -> "$count × ${Money.amount(note.toBigDecimal(), 0).takeIf { '.' !in note } ?: note}" }

/** Cash that was received: the amount with ways to hold it in banknotes, or the notes tapped one by one. It joins what was counted before. */
@Composable
fun CashIn(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val notes = notes()
    var typed by rememberSaveable { mutableStateOf("") }
    var way by rememberSaveable { mutableStateOf(emptyMap<String, Int>()) }
    var asking by rememberSaveable { mutableStateOf(false) }
    val from = rememberTextFieldState()
    val sum = if (way.isEmpty()) BigDecimal.ZERO else cashOf(way)
    val amount = typed.toBigDecimalOrNull()
    val ways = if (amount == null) emptyList() else cashWays(amount, notes)
    val fits = amount == null || amount.compareTo(sum) == 0
    fun tap(note: BigDecimal, by: Int) { val key = Money.plain(note); val n = ((way[key] ?: 0) + by).coerceIn(0, 9999); way = if (n == 0) way - key else way + (key to n); typed = "" }
    Page(stringResource(R.string.cash_received), leaving(way.isNotEmpty() && !doing.busy, onBack), Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Words(when { !fits && sum.signum() > 0 -> stringResource(R.string.notes_make, Money.egp(sum), Money.egp(amount!!)); !fits -> stringResource(R.string.notes_cant_make); sum.signum() == 0 -> stringResource(R.string.tap_notes); else -> stringResource(R.string.joins_cash, Money.egp(sum)) },
            14, 600, shades.sub, Modifier.padding(4.dp, 8.dp), line = 20)
        MainButton(stringResource(R.string.add_to_cash), {
            doing.go({ wallet.change("POST", Paths.CASH_ADD, body("denominations" to way, "note" to from.text.toString().trim())) }) { answer ->
                voice.say(res.getString(R.string.cash_added, Money.egp(answer.json.amount("added") ?: sum), Money.egp(answer.json.amount("cash") ?: sum))); onBack()
            }
        }, enabled = online && sum.signum() > 0 && fits, busy = doing.busy)
        Gap(12)
    }) {
        Pick(stringResource(R.string.how_much), (amount ?: sum.takeIf { it.signum() > 0 })?.let(Money::amount).orEmpty(), { asking = true }, Modifier.fillMaxWidth(), "0.00")
        Gap(12)
        if (ways.isNotEmpty()) Choices(stringResource(R.string.which_notes), ways.map { it to words(it) }, way) { way = it }
        val columns = if (LocalDensity.current.fontScale > 1.4f) 2 else 3
        notes.filter { it >= BigDecimal.ONE || Money.plain(it) in way || Money.main == "EGP" }.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
                row.forEach { note -> Note(note, way[Money.plain(note)] ?: 0, Modifier.weight(1f)) { tap(note, it) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Gap(4)
        Field(from, stringResource(R.string.where_from), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), limit = 120, hint = stringResource(R.string.where_from_hint))
        Gap(12)
    }
    if (asking) AskNumber(stringResource(R.string.how_much), amount ?: sum.takeIf { it.signum() > 0 }, { asking = false }, Accepts(min = BigDecimal("0.01"))) { typed = it.toPlainString(); way = cashWays(it, notes).firstOrNull().orEmpty() }
}

/** One banknote: a tap is one more of it. */
@Composable
private fun Note(note: BigDecimal, count: Int, modifier: Modifier, onTap: (Int) -> Unit) {
    val name = noteName(note)
    val says = stringResource(R.string.one_more, name)
    Row(modifier.clip(RoundedCornerShape(16.dp)).background(if (count > 0) shades.accent else shades.panel).heightIn(64.dp), verticalAlignment = Alignment.CenterVertically) {
        val ink = if (count > 0) shades.onAccent else shades.ink
        Column(Modifier.weight(1f).clickable(role = Role.Button) { onTap(1) }.heightIn(64.dp).padding(start = 14.dp, top = 8.dp, bottom = 8.dp).semantics(mergeDescendants = true) { contentDescription = says }, Arrangement.Center) {
            Words(if (note < BigDecimal.ONE) Money.plain(note) else Money.amount(note, 0), 18, 800, ink, line = 24, lines = 1)
            if (count > 0) Words("× $count", 14, 700, ink, line = 19, lines = 1)
        }
        if (count > 0) IconButton(Icons.minus, stringResource(R.string.one_less, name), { onTap(-1) }, size = 20, color = ink)
    }
}

/** "EGP 200", and Egypt's small coins as people call them. */
@Composable
fun noteName(note: BigDecimal): String = if (Money.main == "EGP" && note < BigDecimal.ONE) stringResource(R.string.piasters, note.movePointRight(2).toInt()) else Money.egp(note).removeSuffix(".00")

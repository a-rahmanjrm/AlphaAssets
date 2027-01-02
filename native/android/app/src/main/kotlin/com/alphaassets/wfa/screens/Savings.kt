package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Accounts
import com.alphaassets.core.Life
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Worth
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** What each part of the savings looks like. Gold and silver keep their own color in every theme. */
@Composable
private fun colorOf(part: String): Color = when (part) {
    Worth.GOLD -> Color(0xFFC27C06)
    Worth.SILVER -> Color(0xFF74808F)
    Worth.ACCOUNTS -> lerp(shades.mark, shades.up, .45f)
    else -> shades.mark
}

/** What the savings are worth and of what, what stands apart from them, and the way to move money. */
@Composable
fun SavingsWorth(w: Worth, plan: Boolean, hide: Boolean, onMove: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    val go = LocalGo.current
    val hidden = stringResource(R.string.hidden)
    val veiled = hide && w.accounts.count > 0           // the accounts are a part of it
    if (veiled) { HiddenNote(); Gap(8) }
    Panel(Modifier.fillMaxWidth(), PaddingValues(16.dp, 16.dp, 16.dp, 6.dp)) {
        Words(stringResource(R.string.savings_worth), 14, 600, shades.sub, line = 20)
        Words(if (veiled) hidden else Money.egp(w.total), fit(28, 34), 800, tight = -3f, line = fit(36, 43), modifier = Modifier.semantics { heading() })
        val seen = w.parts.filter { it.amount.signum() > 0 }
        if (!veiled && seen.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp).clearAndSetSemantics { }, Arrangement.spacedBy(3.dp)) {
            for (part in seen) Box(Modifier.weight((part.amount.toDouble() / w.total.toDouble()).toFloat().coerceAtLeast(.02f)).height(14.dp).clip(RoundedCornerShape(4.dp)).background(colorOf(part.key)))
        }
        Of(w.cash, R.string.cash_put_aside, stringResource(if (plan) R.string.savings_and_backup else R.string.what_you_keep))
        Of(w.gold, R.string.gold, metalSays(w.gold)) { go(Place.Metals) }
        Of(w.silver, R.string.silver, metalSays(w.silver)) { go(Place.Metals) }
        Of(w.accounts, R.string.savings_accounts, stringResource(if (w.accounts.count == 0) R.string.none_yet else R.string.not_counted_in_free), if (veiled) hidden else null) { go(Place.Accounts) }
    }
    val notes = listOf(
        if (w.gold.count + w.silver.count > 0) stringResource(if (Money.main == "EGP") R.string.shops_differ_egypt else R.string.shops_differ) + "." else "",
        if (w.withoutRate.isNotEmpty()) stringResource(R.string.without_rate, w.withoutRate.joinToString(", ")) else "").filter { it.isNotEmpty() }
    if (notes.isNotEmpty()) Words(notes.joinToString(" "), 14, 500, shades.sub, Modifier.padding(4.dp, 8.dp, 4.dp, 0.dp), line = 20)
    Gap(10)
    Abreast {
        MainButton(stringResource(R.string.move_money), onMove, high = 52.dp)
        QuietButton(stringResource(R.string.metals), { go(Place.Metals) }, high = 52.dp)
    }
    val (certificates, goals) = w.apart.certificates to w.apart.goals
    if (certificates.count + goals.count > 0) Panel(Modifier.fillMaxWidth().padding(top = 10.dp), PaddingValues(16.dp, 4.dp)) {
        if (certificates.count > 0) Line(stringResource(R.string.certificates), certificates.ends?.let { stringResource(R.string.apart_first_ends, days.short(it)) } ?: stringResource(R.string.apart_until_end), Money.amount(certificates.amount)) { go(Place.Certificates) }
        if (goals.count > 0) Line(stringResource(R.string.goals), if (goals.count == 1) stringResource(R.string.one_goal_of_it) else stringResource(R.string.goals_of_it, goals.count), Money.amount(goals.amount)) { go(Place.Goals) }
    }
}

@Composable
private fun Of(part: Worth.Part, name: Int, says: String, instead: String? = null, onOpen: (() -> Unit)? = null) = Line(stringResource(name), says, instead ?: Money.amount(part.amount), colorOf(part.key), onOpen)

@Composable
private fun Line(name: String, says: String, figure: String, color: Color? = null, onOpen: (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier).heightIn(58.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (color != null) Box(Modifier.size(12.dp, 34.dp).clip(RoundedCornerShape(4.dp)).background(color))
        Beside({ Words(figure, 16, 700, line = 22, lines = 1) }, Modifier.weight(1f), middle = true) {
            Column { Words(name, 16, 700, line = 22); Words(says, 13, 500, shades.sub, line = 18) }
        }
    }

/** How much of it there is, and where its value comes from. */
@Composable
private fun metalSays(p: Worth.Part): String {
    if (p.count == 0) return stringResource(R.string.none_yet)
    val much = p.grams?.let { stringResource(R.string.grams_short, Money.plain(it)) } ?: if (p.count == 1) stringResource(R.string.one_piece) else stringResource(R.string.pieces, p.count)
    return much + ", " + stringResource(when (p.typed) { 0 -> R.string.at_todays_price; p.count -> R.string.at_typed_value; else -> R.string.partly_typed })
}

/** From an account into the savings, or back: the person types what they moved, and both balances follow. */
@Composable
fun MoveMoney(life: Life, hide: Boolean, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    val sum = rememberSum(null, Accepts(min = BigDecimal("0.01")))
    val banks = known<Accounts>(Paths.ACCOUNTS).value?.banks.orEmpty().filterNot { it.unused || it.foreign }
    var into by rememberSaveable { mutableStateOf(true) }
    var backup by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<Int?>(null) }
    val bank = banks.find { it.id == picked } ?: banks.firstOrNull()
    val pot = stringResource(if (backup) R.string.backup_fund else R.string.savings)
    val kept = if (backup) life.position.backup else life.position.savings
    val typed = sum.value.value?.takeIf { it.signum() > 0 }
    val line = if (typed == null || bank == null) "" else {
        val moved = if (into) typed else typed.negate()
        listOfNotNull(stringResource(R.string.goes_from_to, pot, Money.amount(kept), Money.amount(kept + moved)), if (hide) null else stringResource(R.string.goes_from_to, bank.name, Money.amount(bank.balance), Money.amount(bank.balance - moved))).joinToString("\n")
    }
    AmountSheet(stringResource(R.string.move_money), if (banks.isEmpty()) stringResource(R.string.no_account_yet) else "", sum, stringResource(R.string.move_it), doing, onClose, line, enabled = bank != null, small = true,
        head = { Choices("", listOf(true to stringResource(R.string.put_in), false to stringResource(R.string.take_money_out)), into) { into = it } },
        extras = {
            val (from, to) = stringResource(R.string.move_from) to stringResource(R.string.move_to)
            @Composable fun account() = Pick(if (into) from else to, bank?.name.orEmpty(), { if (banks.size > 1) choosing = true })
            @Composable fun place() = Pick(if (into) to else from, pot, { if (life.lifePlan) backup = !backup })
            Abreast { if (into) { account(); place() } else { place(); account() } }
            Gap(12)
        }) { amount ->
        doing.go({ wallet.change("POST", "/api/savings/move", body("way" to if (into) "in" else "out", "amount" to amount, "account_id" to bank?.id, "pot" to if (backup) "backup" else "savings")) }) {
            voice.say(res.getString(if (into) R.string.money_moved_in else R.string.money_moved_out)); onClose()
        }
    }
    if (choosing) OneOf(stringResource(if (into) R.string.move_from else R.string.move_to), "", banks.map { it.id to it.name }, bank?.id, { choosing = false }) { picked = it; choosing = false }
}

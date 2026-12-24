package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Donation
import com.alphaassets.core.DonationMonth
import com.alphaassets.core.Donations
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.core.percentOf
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.math.RoundingMode

/** What was given this donation month, next to what the person wants to give. */
@Composable
fun DonationsPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Donations>(Paths.DONATIONS)
    val unsent = unsent(Waiting.DONATION)
    var sheet by rememberSaveable { mutableStateOf("") }
    var one by remember { mutableStateOf<Donation?>(null) }
    ListPage(stringResource(R.string.donations), shown, listOf(Paths.DONATIONS, Paths.DONATION_MONTH), onBack, { Plus(stringResource(R.string.add_donation)) { go(Place.AddDonation) } }) {
        val d = shown.value ?: return@ListPage
        item("card") {
            BigCard(stringResource(R.string.given_this_month), Icons.donation, d.monthlyTotal, given(d), listOf(Act(stringResource(R.string.set_target)) { sheet = "target" }, Act(stringResource(R.string.start_new_month)) { sheet = "month" }),
                if (d.target.signum() > 0) d.monthlyTotal.toFloat() / d.target.toFloat() else null)
        }
        item("history") { Title(stringResource(R.string.history)) }
        items(unsent, key = { it.key }) { Unsaved(it, Modifier.animateItem()) }
        if (d.donations.isEmpty() && unsent.isEmpty()) item("none") { Words(stringResource(R.string.no_donations), 16, 500, shades.sub, Modifier.padding(4.dp), line = 23) }
        items(d.donations, key = { it.id }) { Item(it.description.ifEmpty { stringResource(R.string.donation) }, near(it.donationDate).replaceFirstChar(Char::uppercase), Money.amount(it.amount), Modifier.animateItem(), { one = it }) }
    }
    val close = { sheet = "" }
    when (sheet) { "target" -> shown.value?.let { Target(it.target, close) }; "month" -> NewMonth(close) }
    one?.let {
        Recorded(it.description.ifEmpty { stringResource(R.string.donation) }, listOfNotNull(Money.egp(it.amount), it.donationDate?.let(days::full)).joinToString(". "), "/api/donations/${it.id}",
            stringResource(R.string.remove), stringResource(R.string.remove_donation), stringResource(R.string.remove_donation_text), stringResource(R.string.donation_removed)) { one = null }
    }
}

/** "24% of 4,900.00", with [more] on top of what is given already. */
@Composable
private fun given(d: Donations, more: BigDecimal = BigDecimal.ZERO): String =
    if (d.target.signum() <= 0) stringResource(R.string.no_target)
    else stringResource(R.string.percent_of_target, "${(d.monthlyTotal + more).multiply(BigDecimal(100)).divide(d.target, 0, RoundingMode.HALF_UP).min(BigDecimal(100))}", Money.amount(d.target))

@Composable
fun AddDonation(onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val donations = known<Donations>(Paths.DONATIONS).value
    val entry = rememberEntry()
    Adding(stringResource(R.string.add_donation), Place.AddDonation, entry, onClose, said = { voice.say(res.getString(R.string.donation_added)) }, add = { amount ->
        val note = entry.note.value
        wallet.add(Waiting.DONATION, "POST", Paths.DONATIONS, body("amount" to amount, "description" to note, "date" to entry.day.value), res.getString(R.string.entry_title, note.ifEmpty { res.getString(R.string.donation) }, Money.egp(amount)))
    }) {
        AddCard(stringResource(R.string.donation), Icons.donation, entry.sum.value, Modifier.padding(horizontal = 20.dp)) {
            Words(donations?.let { given(it, entry.sum.value.value ?: BigDecimal.ZERO) }.orEmpty(), 14, 600, shades.front.sub, Modifier.heightIn(40.dp), line = 19)
        }
        Gap(fit(8, 12))
    }
}

@Composable
private fun Target(now: BigDecimal, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val sum = rememberSum(now.takeIf { it.signum() > 0 }, Accepts(min = BigDecimal.ZERO))
    val done = stringResource(R.string.target_updated)
    AmountSheet(stringResource(R.string.monthly_target), stringResource(R.string.monthly_target_text), sum, stringResource(R.string.save), doing, onClose) { target ->
        doing.go({ wallet.change("POST", "/api/donations/target", body("target" to target)) }) { voice.say(done); onClose() }
    }
}

/** The next donation month: a target of its own, and what was left to give comes on top. */
@Composable
private fun NewMonth(onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val shown = known<DonationMonth>(Paths.DONATION_MONTH)
    var ready by rememberSaveable { mutableStateOf(false) }
    var percents by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var percent by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var income by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var asked by rememberSaveable { mutableStateOf("") }
    fun BigDecimal.some() = takeIf { it.signum() > 0 }
    LaunchedEffect(shown.value) { shown.value?.takeIf { !ready }?.let { ready = true; percents = it.mode == "percent"; target = it.baseTarget.some(); percent = it.percent.some(); income = it.income.some() } }
    val month = shown.value
    val (part, of) = percent to income
    val base = if (!percents) target else if (part != null && of != null) percentOf(of, part) else null
    Sheet(onClose, stringResource(R.string.start_new_month), month?.let { if (it.rollover.signum() > 0) stringResource(R.string.leftover, Money.egp(it.rollover)) else stringResource(R.string.no_leftover) }.orEmpty(), foot = {
        Problem(doing.problem)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(vertical = 8.dp))
        Gap(10)
        MainButton(stringResource(R.string.start_month), {
            doing.go({ wallet.change("POST", Paths.DONATION_MONTH, if (percents) body("mode" to "percent", "percent" to percent, "income" to income) else body("mode" to "fixed", "target" to target)) }) { answer ->
                voice.say(res.getString(R.string.month_started, answer.json.amount("compounded_target")?.let(Money::egp).orEmpty())); onClose()
            }
        }, enabled = online && base != null, busy = doing.busy)
    }, stays = true) {
        if (month == null) { Nothing(shown); return@Sheet }
        asOf(shown)?.let { Words(it, 14, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 10.dp), line = 20) }
        Choices(stringResource(R.string.new_target_from), listOf(false to stringResource(R.string.fixed_amount), true to stringResource(R.string.percent_of_income)), percents) { percents = it }
        if (percents) {
            Pick(stringResource(R.string.percentage), percent?.let { "${Money.plain(it)}%" }.orEmpty(), { asked = "percent" }); Gap(8)
            Pick(stringResource(R.string.of_income), income?.let(Money::egp).orEmpty(), { asked = "income" })
        } else Pick(stringResource(R.string.amount), target?.let(Money::egp).orEmpty(), { asked = "target" })
        Gap(12)
        if (base != null) Words(stringResource(R.string.new_target, Money.egp(base), Money.egp(month.rollover), Money.egp(base + month.rollover)), 15, 600, modifier = Modifier.padding(horizontal = 4.dp), line = 22)
        Gap(4)
    }
    val close = { asked = "" }
    when (asked) {
        "percent" -> AskNumber(stringResource(R.string.percentage), percent, close, Accepts(min = BigDecimal.ZERO, max = BigDecimal(100)), "%") { percent = it }
        "income" -> AskNumber(stringResource(R.string.of_income), income, close) { income = it }
        "target" -> AskNumber(stringResource(R.string.amount), target, close) { target = it }
    }
}

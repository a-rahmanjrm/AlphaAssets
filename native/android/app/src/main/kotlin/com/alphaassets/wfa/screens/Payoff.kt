package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Failure
import com.alphaassets.wfa.design.Figure
import com.alphaassets.core.Loans
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Payoff
import com.alphaassets.core.Sum
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Slide
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

/** How to be free of it: what so much extra a month does, and which debt gets it first. */
@Composable
fun PayoffPage(onBack: () -> Unit) {
    val shown = known<Loans>(Paths.LOANS)
    val all = shown.value
    val plan = all?.plan
    if (plan == null) Page(stringResource(R.string.shut_it_down), onBack) { Nothing(shown) } else Planning(all, plan, onBack)
}

@Composable
private fun Planning(all: Loans, saved: Payoff, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val riba = seesRiba
    var extra by rememberSaveable { mutableStateOf(saved.extra) }
    var strategy by rememberSaveable { mutableStateOf(saved.strategy) }
    var ribaFirst by rememberSaveable { mutableStateOf(saved.ribaFirst) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var tried by remember { mutableStateOf(saved) }
    var refused by remember { mutableStateOf("") }
    val same = saved.same(extra, strategy, ribaFirst)
    // Trying saves nothing. An answer to what was chosen before never takes the place of a newer one.
    LaunchedEffect(extra, strategy, ribaFirst, saved, online) {
        refused = ""
        if (same) tried = saved
        if (same || !online) return@LaunchedEffect
        delay(250)
        try { tried = wallet.ask("${Paths.LOANS}/plan?extra=${extra.toPlainString()}&strategy=$strategy&riba_first=${if (ribaFirst) 1 else 0}").read<Tried>().plan } catch (e: Failure) { refused = e.sentence(res) }
    }
    val fresh = tried.same(extra, strategy, ribaFirst)
    val most = all.most.max(extra)
    val hide = balanceHidden()
    Page(stringResource(R.string.shut_it_down), onBack, foot = {
        if (same) return@Page
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.use_this_plan), { doing.go({ wallet.change("POST", "${Paths.LOANS}/plan", body("extra" to extra, "strategy" to strategy, "riba_first" to ribaFirst)) }) { voice.say(res.getString(R.string.plan_saved)); onBack() } }, enabled = online && fresh, busy = doing.busy)
        Gap(12)
    }) {
        val name = stringResource(R.string.extra_each_month)
        val free = all.freeToSpend.takeUnless { hide }
        Panel(Modifier.fillMaxWidth()) {
            Words(name, 14, 600, shades.sub, line = 19)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { typing = true }.heightIn(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Figure(extra, 34, 18, Modifier.weight(1f), tight = -3f)
                Sign(Icons.edit, 20, shades.sub)
            }
            Slide(name, (extra.toFloat() / most.toFloat()), { extra = BigDecimal((it * most.toFloat() / 100).roundToInt() * 100) }, Money.egp(extra)) {
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(shades.rest)) {
                    Box(Modifier.fillMaxWidth((extra.toFloat() / most.toFloat()).coerceIn(0f, 1f)).height(8.dp).background(shades.mark))
                }
            }
            if (free != null) Words(if (extra > free) stringResource(R.string.more_than_free, Money.egp(free)) else stringResource(R.string.free_now_amount, Money.egp(free)), 14, 500, shades.sub, line = 20)
        }
        Gap(12)
        Choices("", listOf(Payoff.DEAREST to stringResource(R.string.dearest_first), Payoff.SMALLEST to stringResource(R.string.smallest_first)), strategy) { strategy = it }
        Words(stringResource(if (strategy == Payoff.SMALLEST) R.string.smallest_note else R.string.dearest_note), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20)
        if (riba) { Gap(8); ToggleRow(stringResource(R.string.riba_first), ribaFirst, { ribaFirst = it }) }
        Gap(4)
        if (!fresh && refused.isNotEmpty()) { Problem(refused); Gap(8) }
        Column(Modifier.fillMaxWidth().alpha(if (fresh) 1f else .45f)) {
            Results(tried)
            if (tried.order.isNotEmpty()) { Title(stringResource(R.string.where_extra_goes)); Gap(4) }
            tried.order.forEachIndexed { i, turn ->
                val loan = all.summary.loans.find { it.id == turn.id }
                Item("${i + 1}. ${turn.name}", loan?.let { l -> listOfNotNull(stringResource(R.string.riba).takeIf { l.riba && riba }, Money.amount(l.owed), l.ear?.let { stringResource(R.string.a_year, Money.percent(it)) }).joinToString(", ").replaceFirstChar(Char::uppercase) }.orEmpty(),
                    turn.ends?.let { days.short(it) } ?: stringResource(R.string.never), Modifier.padding(bottom = 6.dp))
            }
            if (tried.milestones.isNotEmpty()) {
                Title(stringResource(R.string.milestones)); Gap(4)
                Panel(Modifier.fillMaxWidth()) { tried.milestones.forEach { Milestone(it) } }
            }
        }
        Gap(24)
    }
    if (typing) Exact(extra, free = all.freeToSpend.takeUnless { hide }, onClose = { typing = false }) { extra = it }
}

/** Today's payments next to the plan. */
@Composable
private fun Results(plan: Payoff) = Panel(Modifier.fillMaxWidth()) {
    val never = stringResource(R.string.never_ends)
    val (months, before) = plan.months to plan.baseMonths
    Fact(stringResource(R.string.todays_payments), plan.baseEnds?.let { days.short(it) } ?: never, before?.let { span(it) }.orEmpty())
    Fact(stringResource(R.string.with_this_plan), plan.ends?.let { days.short(it) } ?: never,
        listOfNotNull(months?.let { span(it) }, if (plan.extra.signum() > 0) stringResource(R.string.extra_and_rolls, Money.amount(plan.extra)) else stringResource(R.string.only_rolls)).joinToString(". "))
    plan.monthsSaved?.let { Fact(stringResource(R.string.time_saved), if (it > 0) span(it) else "–", strong = true) }
    plan.interestSaved?.takeIf { plan.canSave }?.let { Fact(stringResource(R.string.interest_saved), Money.amount(it), strong = true) }
    if (before == null && months != null) Fact(stringResource(R.string.from_never_to), span(months), strong = true)
}

@Composable
private fun Milestone(one: Payoff.Milestone) {
    val says = stringResource(if (one.done) R.string.done else R.string.not_yet)
    Row(Modifier.fillMaxWidth().heightIn(36.dp).semantics(mergeDescendants = true) { stateDescription = says }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).then(if (one.done) Modifier.background(shades.accent) else Modifier.border(2.dp, shades.edge, RoundedCornerShape(8.dp))), Alignment.Center) { if (one.done) Sign(Icons.check, 16, shades.onAccent) }
        Words(one.name, 15, if (one.done) 700 else 500, if (one.done) shades.ink else shades.sub, line = 20)
    }
}

@Serializable private data class Tried(val plan: Payoff)

/** The extra money to the piaster. */
@Composable
private fun Exact(start: BigDecimal, free: BigDecimal?, onClose: () -> Unit, onDone: (BigDecimal) -> Unit) {
    val sum = rememberSum(start.takeIf { it.signum() > 0 }, Accepts(min = BigDecimal.ZERO))
    val value = sum.value.value
    AmountSheet(stringResource(R.string.extra_each_month), free?.let { stringResource(R.string.free_now_amount, Money.egp(it)) }.orEmpty(), sum, stringResource(R.string.use_it), rememberDoing(), onClose,
        if (value != null && free != null && value > free) stringResource(R.string.more_than_this_month) else stringResource(R.string.can_keep_up), needsServer = false, small = true, extras = {
            Choices("", listOf(500, 1000, 2000).map { BigDecimal(it) to Money.amount(BigDecimal(it), 0) }, listOf(500, 1000, 2000).map { BigDecimal(it) }.find { value?.compareTo(it) == 0 }, row = true) { sum.value = Sum.of(it, sum.value.accepts) }
        }) { onDone(it); onClose() }
}

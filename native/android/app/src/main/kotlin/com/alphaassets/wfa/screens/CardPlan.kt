package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.CardDue
import com.alphaassets.core.CardsDue
import com.alphaassets.core.Money
import com.alphaassets.core.body
import com.alphaassets.core.inMonths
import com.alphaassets.core.percentOf
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Chip
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** A sentence about interest, with the word for it that the person asked for. */
@Composable
private fun interest(says: String) = if (seesRiba) "$says · ربا" else says

@Composable
private fun months(n: Int) = pluralStringResource(R.plurals.months_count, n, n)

/** One card: how next month pays it, what that costs, and until when. */
@Composable
fun OneCard(one: CardDue, modifier: Modifier, onOpen: () -> Unit) {
    val (due, fee) = one.due to one.lateFee
    val day = due?.day?.let { days.short(it) }
    Item(one.name, listOfNotNull(
        when (one.way) { CardsDue.MINIMUM -> stringResource(R.string.card_waits, Money.amount(one.later)); CardsDue.PARTS -> stringResource(R.string.card_months, months(one.parts.months ?: 0), Money.amount(one.parts.monthly ?: BigDecimal.ZERO)); else -> stringResource(R.string.card_full_text) },
        one.minimum.interest?.takeIf { one.way == CardsDue.MINIMUM && it.signum() > 0 }?.let { interest(stringResource(R.string.card_adds, Money.amount(it))) },
        one.parts.total?.takeIf { one.way == CardsDue.PARTS && it.signum() > 0 }?.let { interest(stringResource(R.string.card_cost, Money.amount(it))) },
        when {
            due != null && day != null && due.late -> if (fee != null) stringResource(R.string.card_was_due_fee, day, Money.amount(fee)) else stringResource(R.string.card_was_due, day)
            day != null -> if (fee != null) stringResource(R.string.card_pay_by_fee, day, Money.amount(fee)) else stringResource(R.string.card_pay_by, day)
            else -> fee?.let { stringResource(R.string.card_late_fee, Money.amount(it)) }
        }).joinToString("\n"), Money.amount(one.pay), modifier, onOpen, lines = 8)
}

/** How one card is paid: in full, only the minimum, or its purchases in installments. A figure the bank doesn't publish is asked for. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CardSheet(one: CardDue, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var way by rememberSaveable { mutableStateOf(one.way) }
    var least by rememberSaveable { mutableStateOf(one.minimum.amount) }
    var rate by rememberSaveable { mutableStateOf(one.minimum.rate) }
    var count by rememberSaveable { mutableStateOf(one.parts.months ?: 12) }
    var flat by rememberSaveable { mutableStateOf(one.parts.rate) }
    var fee by rememberSaveable { mutableStateOf(one.parts.fee ?: BigDecimal.ZERO) }
    var asked by rememberSaveable { mutableStateOf("") }
    val close = { asked = "" }
    val percent = Accepts(BigDecimal.ZERO, BigDecimal(100))
    when (asked) {
        "least" -> return AskNumber(stringResource(R.string.minimum_payment), least, close, Accepts(min = BigDecimal("0.01"), max = one.owed)) { least = it; close() }
        "rate" -> return AskNumber(stringResource(R.string.interest_month), rate, close, percent, "%") { rate = it; close() }
        "count" -> return AskNumber(stringResource(R.string.how_many_months), null, close, Accepts(BigDecimal(2), BigDecimal(CardsDue.MOST_MONTHS), whole = true), stringResource(R.string.unit_months)) { count = it.toInt(); close() }
        "flat" -> return AskNumber(stringResource(R.string.interest_month), flat, close, percent, "%") { flat = it; close() }
        "fee" -> return AskNumber(stringResource(R.string.fee_once), fee.takeIf { it.signum() > 0 }, close) { fee = it; close() }
    }
    val known = when (way) { CardsDue.MINIMUM -> least != null && (rate != null || one.islamic); CardsDue.PARTS -> flat != null; else -> true }
    Sheet(onClose, one.name, stringResource(R.string.card_on_statement, Money.egp(one.owed)), foot = {
        Refusal(doing, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.save), {
            val how = when (way) {
                CardsDue.MINIMUM -> listOfNotNull("minimum" to least, rate?.takeUnless { one.islamic }?.let { "rate" to it })
                CardsDue.PARTS -> listOf("months" to count, "rate" to flat, "fee" to fee)
                else -> emptyList()
            }
            doing.go({ wallet.change("PUT", "/api/next-month/cards", body("id" to one.id, "way" to way, *how.toTypedArray())) }) { voice.say(res.getString(R.string.saved)); onClose() }
        }, enabled = online && known, busy = doing.busy)
        Gap(12)
    }) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            Chip(stringResource(R.string.card_full), way == CardsDue.FULL, { way = CardsDue.FULL })
            Chip(stringResource(R.string.card_minimum), way == CardsDue.MINIMUM, { way = CardsDue.MINIMUM })
            if (one.purchases.signum() > 0) Chip(stringResource(R.string.in_installments), way == CardsDue.PARTS, { way = CardsDue.PARTS })
        }
        Gap(12)
        @Composable fun percents(value: BigDecimal?) = value?.let { Money.plain(it) + "%" }.orEmpty()
        val says = when (way) {
            CardsDue.MINIMUM -> {
                val first = @Composable { it: Modifier -> Pick(stringResource(R.string.minimum_payment), least?.let { Money.amount(it) }.orEmpty(), { asked = "least" }, it, hint = stringResource(R.string.from_statement)) }
                if (one.islamic) first(Modifier.fillMaxWidth()) else Two(first, { Pick(stringResource(R.string.interest_month), percents(rate), { asked = "rate" }, it, hint = stringResource(R.string.from_bank)) })
                val pay = least
                val adds = if (pay == null || one.islamic) BigDecimal.ZERO else percentOf(one.owed - pay, rate ?: BigDecimal.ZERO)
                // How long it goes on is only known for the bank's own figures.
                val bank = pay != null && one.minimum.amount?.compareTo(pay) == 0 && one.minimum.rate?.compareTo(rate ?: BigDecimal.ZERO) == 0
                listOfNotNull(pay?.let { stringResource(R.string.card_now_waits, Money.egp(it), Money.egp(one.owed - it)) },
                    if (adds.signum() > 0) interest(stringResource(R.string.card_adds, Money.egp(adds))) else null,
                    if (bank && one.minimum.never) stringResource(R.string.card_never) else one.minimum.total?.takeIf { bank }?.let { stringResource(R.string.card_takes, months(one.minimum.months ?: 0), Money.egp(it)) })
            }
            CardsDue.PARTS -> {
                Two({ Pick(stringResource(R.string.months), count.toString(), { asked = "count" }, it) }, { Pick(stringResource(R.string.interest_month), percents(flat), { asked = "flat" }, it, hint = stringResource(R.string.from_bank)) })
                Pick(stringResource(R.string.fee_once), if (fee.signum() > 0) Money.amount(fee) else "", { asked = "fee" }, hint = "0.00")
                Words(stringResource(R.string.card_flat), 14, 500, shades.sub, Modifier.padding(4.dp, 4.dp), line = 20)
                listOfNotNull(if (one.purchases < one.owed) stringResource(R.string.card_can_split, Money.egp(one.purchases)) else null) + (flat?.let { f ->
                    val (each, all) = inMonths(one.purchases, count, f, fee)
                    listOf(if (fee.signum() > 0) stringResource(R.string.card_first_then, Money.egp(each + fee), Money.egp(each)) else stringResource(R.string.a_month, Money.egp(each)),
                        if (all.signum() > 0) interest(stringResource(R.string.card_costs_all, Money.egp(all))) else stringResource(R.string.card_costs_nothing))
                } ?: emptyList())
            }
            else -> listOf(stringResource(R.string.card_full_long))
        }
        Gap(4)
        says.forEach { Words(it, 15, 600, line = 21, modifier = Modifier.padding(bottom = 4.dp)) }
        Gap(8)
    }
}

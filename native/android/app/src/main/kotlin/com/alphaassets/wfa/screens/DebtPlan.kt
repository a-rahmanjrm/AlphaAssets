package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Money
import com.alphaassets.core.NextMonth
import com.alphaassets.core.Owed
import com.alphaassets.core.Owing
import com.alphaassets.core.body
import com.alphaassets.core.monthlyFor
import com.alphaassets.core.payBack
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Portrait
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

const val PLAN_DEBTS = "/api/next-month/debts"

/** Pay everything back at once, or in installments: what each asks of next month, side by side. */
@Composable
fun DebtWays(n: NextMonth, can: Boolean, onPick: (String) -> Unit) {
    @Composable fun way(mode: String, name: Int, way: Owing.Way?, modifier: Modifier) {
        val on = n.debts.mode == mode
        val shape = RoundedCornerShape(18.dp)
        Column(modifier.clip(shape).background(shades.panel).border(BorderStroke(2.dp, if (on) shades.accent else Color.Transparent), shape).selectable(on, can, Role.RadioButton) { if (!on) onPick(mode) }.padding(14.dp, 12.dp), Arrangement.spacedBy(2.dp)) {
            Words(stringResource(name), 15, 700, line = 20)
            if (way == null) return@Column
            Words(stringResource(R.string.amount_next_month, Money.amount(way.pay)), 13, 500, shades.sub, line = 18)
            if (n.expected.signum() > 0) Words(stringResource(if (way.newDisc.signum() >= 0) R.string.brief_left else R.string.brief_short, Money.amount(way.newDisc.abs())), 13, 600, shades.left(way.newDisc), line = 18)
        }
    }
    Two({ way(Owing.ALL, R.string.all_at_once, n.debts.all, it) }, { way(Owing.PARTS, R.string.in_installments, n.debts.parts, it) })
}

/** One person who gets money back. Only an installment has something to change. */
@Composable
fun OneDebt(one: Owed, inParts: Boolean, modifier: Modifier, onOpen: () -> Unit) {
    if (!inParts) return Item(one.name, amount = Money.amount(one.owed), modifier = modifier) { Portrait(one.name, one.face) }
    val says = listOfNotNull(
        stringResource(R.string.owed_in_all, Money.amount(one.owed), pluralStringResource(R.plurals.months_count, one.ahead.months, one.ahead.months)),
        if (one.cost.signum() > 0) stringResource(R.string.cost_of_it, Money.amount(one.cost), Money.amount(one.ahead.cost)) else null,
        if (one.thisMonth.signum() > 0) stringResource(R.string.still_this_month, Money.amount(one.thisMonth)) else null,
        one.tooLate?.let { due -> due.day?.let { stringResource(R.string.back_by, Money.amount(due.amount), days.short(it)) } })
    Item(one.name, says.joinToString("\n"), Money.amount(one.pay), modifier, onOpen, lines = 8) { Portrait(one.name, one.face) }
}

/** How one person is paid back: over so many months or so much a month, and what that costs. */
@Composable
fun DebtSheet(one: Owed, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    /** Empty while an amount a month was typed. */
    var months by rememberSaveable { mutableStateOf<Int?>(null) }
    var monthly by rememberSaveable { mutableStateOf(one.monthly.min(one.owed)) }
    var fee by rememberSaveable { mutableStateOf(one.fee) }
    var rate by rememberSaveable { mutableStateOf(one.rate) }
    var asked by rememberSaveable { mutableStateOf("") }
    val close = { asked = "" }
    val least = Accepts(min = BigDecimal("0.01"), max = one.owed)
    when (asked) {
        "months" -> return AskNumber(stringResource(R.string.how_many_months), null, close, Accepts(BigDecimal.ONE, BigDecimal(Owing.MOST_MONTHS), whole = true), stringResource(R.string.unit_months)) { months = it.toInt(); monthly = monthlyFor(one.owed, it.toInt()); close() }
        "monthly" -> return AskNumber(stringResource(R.string.amount_each_month), monthly, close, least) { months = null; monthly = it; close() }
        "fee" -> return AskNumber(stringResource(R.string.fee_each), fee.takeIf { it.signum() > 0 }, close) { fee = it; close() }
        "rate" -> return AskNumber(stringResource(R.string.interest_month), rate.takeIf { it.signum() > 0 }, close, Accepts(BigDecimal.ZERO, BigDecimal(100)), "%") { rate = it; close() }
    }
    val goes = payBack(one.owed, monthly, fee, rate)
    Sheet(onClose, one.name, stringResource(R.string.you_owe_sum, Money.egp(one.owed)), foot = {
        Refusal(doing, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.save), {
            doing.go({ wallet.change("PUT", PLAN_DEBTS, body("uid" to one.uid, if (months != null) "months" to months else "monthly" to monthly, "fee" to fee, "rate" to rate)) }) { voice.say(res.getString(R.string.saved)); onClose() }
        }, enabled = online && goes != null, busy = doing.busy)
        Gap(12)
    }) {
        Two({ Pick(stringResource(R.string.months), goes?.months?.toString().orEmpty(), { asked = "months" }, it, hint = "–") }, { Pick(stringResource(R.string.amount_each_month), Money.amount(monthly), { asked = "monthly" }, it) })
        Two({ Pick(stringResource(R.string.fee_each), if (fee.signum() > 0) Money.amount(fee) else "", { asked = "fee" }, it, hint = "0.00") }, { Pick(stringResource(R.string.interest_month), if (rate.signum() > 0) Money.plain(rate) + "%" else "", { asked = "rate" }, it, hint = "0%") })
        Words(when {
            goes == null -> stringResource(R.string.takes_too_long)
            goes.cost.signum() > 0 -> stringResource(R.string.first_payment, Money.egp(monthly.min(one.owed) + (payBack(one.owed, one.owed, fee, rate)?.cost ?: BigDecimal.ZERO)), Money.egp(goes.cost))
            else -> stringResource(R.string.a_month, Money.egp(monthly.min(one.owed)))
        }, 15, 600, line = 21)
        Gap(12)
    }
}

/** A usual month beside the plan: whether it fits, and where to spend less when it doesn't. */
@Composable
fun Usually(n: NextMonth, can: Boolean, onMonths: (Int) -> Unit) = Panel(Modifier.fillMaxWidth()) {
    val f = n.forecast
    if (f.months == 0) { Words(stringResource(R.string.usual_later), 15, 500, shades.sub, line = 22); return@Panel }
    var all by rememberSaveable { mutableStateOf(false) }
    Words(listOfNotNull(pluralStringResource(R.plurals.usual_from, f.months, f.months, Money.egp(f.usual)), if (f.extra.signum() > 0) stringResource(R.string.usual_extra, Money.egp(f.extra)) else null).joinToString(" "), 15, 500, line = 22)
    val left = f.left
    Words(when { left == null -> stringResource(R.string.usual_set); f.short.signum() == 0 -> stringResource(R.string.usual_fits, Money.egp(left)); else -> stringResource(R.string.usual_short, Money.egp(f.short)) }, 15, 800,
        if (left == null) Color.Unspecified else shades.left(left), Modifier.padding(top = 6.dp), line = 22)
    if (f.saved.signum() > 0) Words(stringResource(R.string.usual_less, Money.egp(f.saved)) + if (f.stillShort.signum() > 0) " " + stringResource(R.string.usual_still, Money.egp(f.stillShort)) else "", 15, 500, modifier = Modifier.padding(top = 6.dp), line = 22)
    f.fitMonths?.let { m -> Gap(10); QuietButton(pluralStringResource(R.plurals.pay_over, m, m), { onMonths(m) }, Modifier.fillMaxWidth(), fill = shades.up, enabled = can) }
    Gap(8)
    Rows(n, if (all) f.rows.size else 5)
    if (f.rows.size > 5 && !all) { Gap(6); QuietButton(stringResource(R.string.show_all), { all = true }, Modifier.fillMaxWidth(), fill = shades.up) }
}

@Composable
private fun ColumnScope.Rows(n: NextMonth, most: Int) = n.forecast.rows.take(most).forEach { r ->
    val less = r.less
    Fact(categoryName(r.category), Money.amount(r.usual), when { less != null -> stringResource(R.string.aim_for, Money.amount(less)); r.extra.signum() > 0 && r.planned.signum() > 0 -> stringResource(R.string.amount_planned, Money.amount(r.planned)); else -> "" })
}

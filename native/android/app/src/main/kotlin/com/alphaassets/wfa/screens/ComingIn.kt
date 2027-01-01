package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.alphaassets.core.Coming
import com.alphaassets.core.Money
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** An amount of the main currency stands alone, one in another currency with its name. */
private fun figure(currency: String, amount: BigDecimal) = if (currency == Money.main) Money.amount(amount) else Money.of(currency, amount)

/** Interest that certificates still pay and the ones that end, for the plans. [foot]: what stands under them. */
@Composable
fun ComingIn(c: Coming, foot: @Composable () -> Unit = { }) {
    val go = LocalGo.current
    Panel(Modifier.fillMaxWidth(), onClick = { go(Place.Certificates) }) {
        for (r in c.rows) Fact(stringResource(R.string.cd_interest_from, r.name), "+" + figure(r.currency, r.kept), listOfNotNull(
            r.day?.let { days.short(it) }, r.accountName.ifEmpty { null }?.let { stringResource(R.string.coming_into, it) },
            if (r.donation.signum() > 0) stringResource(R.string.coming_give, figure(r.currency, r.donation)) else null, if (r.counts) null else stringResource(R.string.coming_not_free)).joinToString(" · "), color = if (r.counts) shades.plus else Color.Unspecified)
        for (e in c.ends) Fact(stringResource(R.string.cd_name_ends, e.name), figure(e.currency, e.amount), listOfNotNull(e.day?.let { days.short(it) }, e.planLabel.ifEmpty { null }, stringResource(R.string.coming_not_counted)).joinToString(" · "), color = shades.sub)
        foot()
    }
}

/** Free to spend once the interest before the next paycheck is there. */
@Composable
fun FreeThen(c: Coming) {
    if (balanceHidden()) return
    c.by?.let { Fact(stringResource(R.string.free_then), Money.amount(c.freeThen), stringResource(R.string.coming_by, days.short(it)), strong = true, color = shades.left(c.freeThen)) }
}

/** The same in one line. */
@Composable
fun laterFree(c: Coming): String = c.by?.let { stringResource(if (c.freeThen.signum() < 0) R.string.coming_short else R.string.coming_free, days.short(it), Money.amount(c.freeThen.abs())) }.orEmpty()

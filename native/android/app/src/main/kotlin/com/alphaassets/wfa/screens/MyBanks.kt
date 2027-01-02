package com.alphaassets.wfa.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.alphaassets.core.BankGroup
import com.alphaassets.core.BankOverview
import com.alphaassets.core.Money
import com.alphaassets.core.OverviewAccount
import com.alphaassets.core.Paths
import com.alphaassets.core.Tongue
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

/** Everything there is with each bank: accounts, certificates, cards, loans, and the number to call. */
@Composable
fun BanksPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<BankOverview>(Paths.OVERVIEW_BANKS)
    val edit = { go(Place.Accounts) }
    val hide = balanceHidden()
    ListPage(stringResource(R.string.my_banks), shown, listOf(Paths.OVERVIEW_BANKS), onBack, { IconButton(Icons.edit, stringResource(R.string.edit_accounts), edit); Plus(stringResource(R.string.add_bank_account)) { go(Place.Account(card = false, pick = true)) } }) {
        val all = shown.value ?: return@ListPage
        if (all.banks.isEmpty()) { item("none") { Empty(stringResource(R.string.no_banks_yet), stringResource(R.string.accounts), edit) }; return@ListPage }
        if (hide) item("hidden") { HiddenNote() }
        else item("card") { BigCard(stringResource(R.string.with_your_banks), Icons.bank, all.totals.have, stringResource(R.string.owed_to_banks_brief, Money.amount(all.totals.owe))) }
        items(all.banks, key = { "bank ${it.mark} ${it.name}" }) { OneBank(it, Modifier.animateItem()) }
    }
}

@Composable
private fun OneBank(b: BankGroup, modifier: Modifier) = Panel(modifier.fillMaxWidth().padding(top = 4.dp)) {
    val go = LocalGo.current
    Beside({
        Column(horizontalAlignment = Alignment.End) {
            if (b.have.signum() != 0 && !balanceHidden()) Words(Money.egp(b.have), 17, 800, line = 24, lines = 1)
            if (b.owe.signum() != 0) Words(stringResource(R.string.you_owe_amount, Money.egp(b.owe)), 13, 600, shades.sub, line = 18, align = TextAlign.End)
        }
    }, Modifier.fillMaxWidth()) {
        Row(Modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            BankMark(b.mark, 44)
            Column(Modifier.weight(1f, fill = false)) {
                Words(b.name.ifEmpty { stringResource(R.string.no_bank_chosen) }, 18, 800, modifier = Modifier.semantics { heading() }, line = 25)
                val full = b.nameAr.takeIf { it.isNotEmpty() && Tongue.now == Tongue.AR } ?: b.fullName
                if (full.isNotEmpty() && full != b.name) Words(full, 13, 500, shades.sub, line = 18)
            }
        }
    }
    Hotline(b.hotline)
    val (savings, daily) = b.accounts.partition { it.isSavings }
    Kind(R.string.accounts, daily.isNotEmpty()) { daily.forEach { AccountLine(it) } }
    Kind(R.string.savings_accounts, savings.isNotEmpty()) { savings.forEach { AccountLine(it) } }
    Kind(R.string.certificates, b.certificates.isNotEmpty()) {
        for (c in b.certificates) Linked(c.name, listOfNotNull(c.rateNow?.let { stringResource(R.string.a_year_rate, "${Money.plain(it)}%") }, c.payoutLabel, if (c.matured) stringResource(R.string.has_ended) else c.maturity?.let { stringResource(R.string.ends_on, days.short(it, LocalWallet.current.today())) }),
            Money.of(c.currency, c.principal), worth(c.currency, c.inMain)) { go(Place.Certificate(c.id)) }
    }
    Kind(R.string.credit_cards, b.cards.isNotEmpty()) {
        for (c in b.cards) Linked(c.name, listOfNotNull(c.digits.joinToString("  ") { "•$it" }.ifEmpty { null }, stringResource(R.string.available_of, Money.amount(c.available), Money.amount(c.limit, 0)), if (c.overLimit) stringResource(R.string.over_its_limit) else null),
            Money.egp(c.owed), stringResource(R.string.owed_small)) { go(Place.Card(c.id)) }
    }
    Kind(R.string.loans, b.loans.isNotEmpty()) {
        for (l in b.loans) Linked(l.name, listOf(until(l.payment, l.ends)), Money.egp(l.owed), stringResource(R.string.left_small)) { go(Place.Loan(l.id)) }
    }
}

/** "EGP 2,000.00 a month, until Dec 2027" */
@Composable
private fun until(payment: java.math.BigDecimal, ends: java.time.YearMonth?): String = stringResource(R.string.a_month, Money.egp(payment)).let { if (ends == null) it else stringResource(R.string.until_month, it, days.short(ends)) }

@Composable
private fun AccountLine(a: OverviewAccount) {
    val go = LocalGo.current
    val hide = balanceHidden()
    Linked(a.name, listOfNotNull(listOf(a.product, if (a.accountNumber.isEmpty()) "" else stringResource(R.string.account_n, a.accountNumber)).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null },
        if (a.debitCards.isEmpty()) null else stringResource(R.string.debit_cards_are, a.debitCards.joinToString("  ") { "•$it" }), if (a.countsInFree) null else stringResource(R.string.not_in_free)),
        if (hide) stringResource(R.string.hidden) else Money.of(a.currency, a.balance), if (hide) "" else worth(a.currency, a.inMain)) { go(Place.Bank(a.id)) }
}

@Composable
private fun Kind(name: Int, any: Boolean, lines: @Composable () -> Unit) { if (any) { Words(stringResource(name), 13, 700, shades.sub, Modifier.padding(top = 12.dp, bottom = 2.dp).semantics { heading() }, line = 18); lines() } }

/** One line inside a box, which leads to the page of its own. */
@Composable
fun Linked(name: String, sub: List<String>, figure: String, small: String = "", onClick: () -> Unit) = Beside({
    Column(horizontalAlignment = Alignment.End) {
        Words(figure, 15, 700, line = 20, align = TextAlign.End)
        if (small.isNotEmpty()) Words(small, 13, 500, shades.sub, line = 18, align = TextAlign.End)
    }
}, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(48.dp).padding(vertical = 6.dp), middle = true) {
    Column {
        Words(name, 15, 600, line = 20)
        for (one in sub) Words(one, 13, 500, shades.sub, line = 18)
    }
}

/** The bank's own number: one tap opens the phone's dialer with it. The person still presses call. */
@Composable
fun Hotline(hotline: String) {
    val number = hotline.filter { it.isDigit() || it == '+' }
    if (number.length < 3) return
    val context = LocalContext.current
    val voice = LocalVoice.current
    val none = stringResource(R.string.no_dialer)
    Gap(10)
    QuietButton(stringResource(R.string.call_n, hotline), { try { context.startActivity(Intent(Intent.ACTION_DIAL, "tel:$number".toUri())) } catch (_: ActivityNotFoundException) { voice.say(none) } }, Modifier.fillMaxWidth(), Icons.call, shades.up)
}

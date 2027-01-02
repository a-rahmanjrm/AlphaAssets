package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Budget
import com.alphaassets.core.BudgetItem
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Due
import com.alphaassets.core.Loans
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.bills
import com.alphaassets.core.with
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Chip
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

/** How the bills are laid out: the cards, a smaller card with only the name and amount, or one vertical list. The phone keeps what the person picked. */
enum class BillView(val icon: ImageVector, val title: Int) {
    CARDS(Icons.asCards, R.string.view_cards), COLLAPSED(Icons.asCompact, R.string.view_collapsed), LIST(Icons.asList, R.string.view_list);

    /** The one a tap on the button brings. */
    val next: BillView get() = entries[(ordinal + 1) % entries.size]
}

private val KINDS = listOf(Due.BUDGET to R.string.budget, Due.LOAN to R.string.loans, Due.INSTALLMENT to R.string.installments, Due.CARD to R.string.cards, Due.DONATION to R.string.donation)

/** Every bill of the month as a tile with a switch. */
@Composable
fun BillsScreen() {
    val dashboard = known<Dashboard>(Paths.DASHBOARD)
    val budget = known<Budget>(Paths.BUDGET)
    val ticks = rememberTicks(budget.value)
    val go = LocalGo.current
    var kind by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    val wallet = LocalWallet.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val laying = rememberDoing()
    val view = BillView.entries.find { it.name == settings.bills } ?: BillView.CARDS
    fun lay(as_: BillView) = laying.go({ wallet.set { it.copy(bills = as_.name) } })
    fun tick(bill: Due, to: Boolean) = ticks.set(bill.id!!, bill.name, to)
    val door = LocalDoor.current
    LaunchedEffect(door.bill) { if (door.bill.isNotEmpty()) { kind = ""; asked = door.bill; door.bill = "" } }

    val d = dashboard.value
    val moods = d?.moods
    val all = if (moods == null) emptyList() else bills(moods.bills, budget.value, ticks.all)
    val shown = all.filter { kind.isEmpty() || it.kind == kind }
    Plus(stringResource(R.string.add_budget_item)) { go(Place.Item()) }
    Pull(listOf(Paths.DASHBOARD, Paths.BUDGET)) {
        val one = LocalDensity.current.fontScale > 1.5f || view == BillView.LIST
        LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(if (one) 1 else 2), Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = barRoom()),
            verticalItemSpacing = 8.dp, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item("head", span = StaggeredGridItemSpan.FullLine) {
                Column {
                    Beside({ if (moods != null) Words(Money.amount(d.discBreakdown.toPay.total), 24, 800, tight = -2f, line = 34, lines = 1) }, Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 5.dp), middle = true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Words(stringResource(R.string.bills), 30, 800, modifier = Modifier.weight(1f, fill = false).semantics { heading() }, tight = -3f, line = 38)
                            IconButton(Icons.edit, stringResource(R.string.edit_budget), { go(Place.Budget) }, size = 20, color = shades.sub)
                            IconButton(view.icon, stringResource(R.string.view_is, stringResource(view.title), stringResource(view.next.title)), { lay(view.next) }, size = 20, color = shades.sub)
                        }
                    }
                    if (moods != null) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp)) {
                        val count = moods.bills.count
                        Words(if (count > 0) pluralStringResource(R.plurals.budget_finished, count, moods.bills.done, count) else "", 14, 600, shades.sub, Modifier.weight(1f), line = 19)
                        Words(stringResource(R.string.still_to_pay_small), 14, 600, shades.sub, line = 19)
                    }
                    if (d == null) Nothing(dashboard) else if (moods == null) { Gap(20); Words(stringResource(R.string.bills_unknown), 16, 500, shades.sub, line = 23) }
                    val present = KINDS.filter { (k, _) -> all.any { it.kind == k } }
                    if (present.size > 1) Row(Modifier.padding(top = 12.dp).fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                        Chip(stringResource(R.string.all_count, all.size), kind.isEmpty(), { kind = "" })
                        present.forEach { (k, name) -> Chip(stringResource(name), kind == k, { kind = k }) }
                    }
                    if (moods != null && all.isEmpty()) {
                        Gap(20)
                        if (budget.value?.items.isNullOrEmpty()) Empty(stringResource(R.string.no_bills_ever), stringResource(R.string.add_first_bill), { go(Place.Item()) })
                        else Words(stringResource(R.string.no_bills), 16, 500, shades.sub, line = 23)
                    }
                    if (all.any { it.due != null && !it.done }) RemindersOffer(Modifier.padding(top = 12.dp))
                    Gap(4)
                }
            }
            items(shown, key = { it.key }) { bill ->
                val waits = bill.kind == Due.BUDGET && bill.id in ticks.waits
                val open = { asked = bill.key }
                val switch = { to: Boolean -> if (bill.kind == Due.BUDGET) tick(bill, to) else asked = bill.key }
                when (view) {
                    BillView.CARDS -> Tile(bill, waits, Modifier.animateItem(), open, switch)
                    BillView.COLLAPSED -> Compact(bill, waits, Modifier.animateItem(), open, switch)
                    BillView.LIST -> ListRow(bill, waits, Modifier.animateItem(), open, switch)
                }
            }
        }
    }
    // Paid meanwhile, so there is nothing left to open, and next month it mustn't open by itself.
    LaunchedEffect(dashboard.at, asked) { if (asked.isNotEmpty() && moods != null && !dashboard.loading && all.none { it.key == asked }) asked = "" }
    all.find { it.key == asked }?.let { bill ->
        val close = { asked = "" }
        when (bill.kind) {
            Due.BUDGET -> BudgetBill(budget.value?.items?.with(ticks.all)?.find { it.id == bill.id } ?: BudgetItem(bill.id!!, bill.category, bill.name, bill.total ?: bill.amount, isChecked = bill.done, paidAmount = bill.paid),
                words(bill).replace("\n", ", "), close) { tick(bill, it) }
            Due.LOAN -> LoanBill(bill, close)
            Due.CARD -> d?.let { PayCard(it, bill.id, close) }
            else -> PaySimple(bill, close)
        }
    }
}

fun icon(bill: Due): ImageVector = when (bill.kind) { Due.LOAN -> Icons.loan; Due.INSTALLMENT -> Icons.installment; Due.CARD -> Icons.wallet; Due.DONATION -> Icons.donation; else -> Icons.category(bill.category) }

/** When it is due, in a few words. */
@Composable
internal fun whenDue(bill: Due): String = words(bill).substringBefore("\n")

/** When it is due, and what else there is to know. */
@Composable
private fun words(bill: Due): String = listOfNotNull(
    when {
        bill.done -> stringResource(R.string.paid)
        bill.due != null -> if (bill.overdue) stringResource(R.string.was_due, days.due(bill.due!!)) else days.due(bill.due!!)
        bill.closes != null -> stringResource(R.string.next_statement, days.due(bill.closes!!))
        else -> stringResource(R.string.any_day)
    },
    if (!bill.done && bill.paid != null && bill.total != null) stringResource(R.string.part_paid, Money.amount(bill.paid!!), Money.amount(bill.total!!)) else null,
    if (!bill.done && !bill.covered) stringResource(R.string.not_covered) else null).joinToString("\n")

@Composable
private fun Tile(bill: Due, waits: Boolean, modifier: Modifier, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit) = Box(modifier.clip(RoundedCornerShape(18.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onOpen).fillMaxWidth().heightIn(122.dp)) {
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp)) {
        Sign(icon(bill), 24, shades.word)
        Gap(10)
        Words(bill.name, 15, 700, line = 20, lines = 2)
        Words(words(bill), 13, 500, shades.sub, line = 18)
        if (waits) Words(stringResource(R.string.not_sent), 13, 700, shades.word, line = 18)
        Gap(2)
        Words(Money.amount(bill.amount), 18, 800, if (bill.done) shades.sub else shades.ink, tight = -1f, line = 24, lines = 1)
    }
    Toggle(bill.done, onSwitch, stringResource(R.string.paid_switch, bill.name), Modifier.align(Alignment.TopEnd).offset((-4).dp, 2.dp), track = shades.up)
}

/** The same bill with only its name and amount: the switch and the amount stay where they are on the card. */
@Composable
private fun Compact(bill: Due, waits: Boolean, modifier: Modifier, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit) = Box(modifier.clip(RoundedCornerShape(14.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onOpen).fillMaxWidth().heightIn(64.dp)) {
    Column(Modifier.padding(start = 12.dp, end = 52.dp, top = 10.dp, bottom = 10.dp)) {
        Words(bill.name, 14, 700, line = 19, lines = 1)
        Words(Money.amount(bill.amount) + if (waits) "  ·  " + stringResource(R.string.not_sent) else "", 14, 800, if (bill.done) shades.sub else shades.ink, tight = -1f, line = 20, lines = 1)
    }
    Toggle(bill.done, onSwitch, stringResource(R.string.paid_switch, bill.name), Modifier.align(Alignment.CenterEnd).padding(end = 6.dp), track = shades.up)
}

/** The bills as one vertical list: icon, name with when it is due, and the amount. */
@Composable
private fun ListRow(bill: Due, waits: Boolean, modifier: Modifier, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit) = Box(modifier.clip(RoundedCornerShape(16.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onOpen).fillMaxWidth().heightIn(72.dp)) {
    Row(Modifier.padding(start = 14.dp, end = 72.dp, top = 12.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Sign(icon(bill), 22, shades.word)
        Column(Modifier.weight(1f)) {
            Words(bill.name, 15, 700, line = 20, lines = 1)
            Words(words(bill).replace("\n", " · ") + if (waits) " · " + stringResource(R.string.not_sent) else "", 13, 500, shades.sub, line = 18)
        }
        Words(Money.amount(bill.amount), 16, 800, if (bill.done) shades.sub else shades.ink, tight = -1f, line = 22, lines = 1)
    }
    Toggle(bill.done, onSwitch, stringResource(R.string.paid_switch, bill.name), Modifier.align(Alignment.CenterEnd).padding(end = 6.dp), track = shades.up)
}

/** This month's payment of a loan. */
@Composable
private fun LoanBill(bill: Due, onClose: () -> Unit) {
    val loans = known<Loans>(Paths.LOANS)
    val loan = loans.value?.summary?.loans?.find { it.id == bill.id }
    if (loan != null) PayLoan(loan, loans.value?.banks.orEmpty(), extra = false, onClose = onClose) else Sheet(onClose, bill.name, words(bill)) { Nothing(loans) }
}

/** An installment's month and what is left of the donation: the server knows the amount, it only needs a yes. */
@Composable
fun PaySimple(bill: Due, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val online by wallet.online.collectAsStateWithLifecycle()
    val donation = bill.kind == Due.DONATION
    val saved = stringResource(if (donation) R.string.donation_saved else R.string.is_paid, bill.name)
    Sheet(onClose, bill.name, stringResource(if (donation) R.string.donation_text else R.string.installment_text)) {
        Words(Money.egp(bill.amount), 30, 800, tight = -3f, line = 38)
        Gap(14)
        Refusal(doing)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub)
        Gap(10)
        MainButton(stringResource(if (donation) R.string.i_gave_it else R.string.i_paid_it), {
            doing.go({ wallet.change("POST", if (donation) "/api/budget/donation/pay" else "/api/installments/${bill.id}/pay-month") }) { voice.say(saved); onClose() }
        }, enabled = online, busy = doing.busy)
    }
}

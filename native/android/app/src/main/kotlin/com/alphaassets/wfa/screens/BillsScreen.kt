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
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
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
import com.alphaassets.core.Category
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Due
import com.alphaassets.core.Loans
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Share
import com.alphaassets.core.bills
import com.alphaassets.core.byCategory
import com.alphaassets.core.byNeed
import com.alphaassets.core.with
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Chip
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** How the bills are laid out: the cards, a smaller card with only the name and amount, or one vertical list. The phone keeps what the person picked. */
enum class BillView(val icon: ImageVector, val title: Int) {
    CARDS(Icons.asCards, R.string.view_cards), COLLAPSED(Icons.asCompact, R.string.view_collapsed), LIST(Icons.asList, R.string.view_list);

    /** The one a tap on the button brings. */
    val next: BillView get() = entries[(ordinal + 1) % entries.size]
}

/** The order the bills stand in. */
private enum class BillOrder(val title: Int) { DATE(R.string.by_date), CATEGORY(R.string.by_category), LEFT(R.string.left_to_pay) }

/** What is paid every month, and everything that can be changed about it: by date, by category, or only what is left. */
@Composable
fun BillsScreen() {
    val dashboard = known<Dashboard>(Paths.DASHBOARD)
    val budget = known<Budget>(Paths.BUDGET)
    val categories = known<List<Category>>(Paths.CATEGORIES).value.orEmpty()
    val ticks = rememberTicks(budget.value)
    val go = LocalGo.current
    var asked by rememberSaveable { mutableStateOf("") }
    var sheet by rememberSaveable { mutableStateOf("") }
    /** Categories opened or closed by hand. Every other one closes once all of it is paid. */
    var turned by rememberSaveable { mutableStateOf(emptyMap<String, Boolean>()) }
    val wallet = LocalWallet.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val laying = rememberDoing()
    val view = BillView.entries.find { it.name == settings.bills } ?: BillView.CARDS
    val order = BillOrder.entries.find { it.name == settings.billsBy } ?: BillOrder.DATE
    val door = LocalDoor.current
    LaunchedEffect(door.bill) { if (door.bill.isNotEmpty()) { asked = door.bill; door.bill = "" } }

    val d = dashboard.value
    val b = budget.value
    val moods = d?.moods
    val items = b?.items.orEmpty().with(ticks.all)
    val all = if (moods == null) emptyList() else bills(moods.bills, b, ticks.all)
    val shown = if (order == BillOrder.LEFT) all.filterNot { it.done } else all
    val hide = balanceHidden()
    Plus(stringResource(R.string.add_budget_item)) { go(Place.Item()) }
    Pull(listOf(Paths.DASHBOARD, Paths.BUDGET, Paths.CATEGORIES)) {
        val one = LocalDensity.current.fontScale > 1.5f || view == BillView.LIST
        LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(if (one) 1 else 2), Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = barRoom()),
            verticalItemSpacing = 8.dp, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            line("head") {
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(48.dp).padding(start = 4.dp, top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Words(stringResource(R.string.bills), 30, 800, modifier = Modifier.weight(1f).semantics { heading() }, tight = -3f, line = 38)
                        if (order != BillOrder.CATEGORY) IconButton(view.icon, stringResource(R.string.view_is, stringResource(view.title), stringResource(view.next.title)), { laying.go({ wallet.set { it.copy(bills = view.next.name) } }) }, size = 20, color = shades.sub)
                    }
                    (d?.discBreakdown?.toPay?.total ?: b?.disc?.toPay)?.let { left ->
                        Gap(6)
                        StillToPay(left, listOfNotNull(b?.totalChecked?.takeIf { it.signum() > 0 }?.let { stringResource(R.string.paid_so_far, Money.amount(it)) }, items.count { it.isChecked }.takeIf { items.isNotEmpty() }?.let { pluralStringResource(R.plurals.budget_finished, items.size, it, items.size) }).joinToString("\n"),
                            items.byNeed(categories), { sheet = SUM }.takeUnless { hide || b == null }, { sheet = MONTH }.takeIf { items.isNotEmpty() })
                    }
                    if (d == null && b == null) Nothing(dashboard)
                    if (all.isNotEmpty() || items.isNotEmpty()) Row(Modifier.padding(top = 10.dp).fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                        BillOrder.entries.forEach { one -> Chip(stringResource(one.title), order == one, { laying.go({ wallet.set { it.copy(billsBy = one.name) } }) }) }
                    }
                    if (d != null && moods == null && order != BillOrder.CATEGORY) { Gap(20); Words(stringResource(R.string.bills_unknown), 16, 500, shades.sub, line = 23) }
                    if (b != null && items.isEmpty() && all.isEmpty()) { Gap(20); Empty(stringResource(R.string.no_bills_ever), stringResource(R.string.add_first_bill), { go(Place.Item()) }) }
                    else if (moods != null && shown.isEmpty() && order != BillOrder.CATEGORY) { Gap(20); Words(stringResource(R.string.no_bills), 16, 500, shades.sub, line = 23) }
                    if (all.any { it.due != null && !it.done }) RemindersOffer(Modifier.padding(top = 12.dp))
                    Gap(4)
                }
            }
            if (order == BillOrder.CATEGORY) byCategory(b, items, categories, all.filter { it.kind == Due.LOAN }, ticks, turned, { name, open -> turned = turned + (name to open) }, { asked = it }, { sheet = it })
            else items(shown, key = { it.key }) { bill ->
                val waits = bill.kind == Due.BUDGET && bill.id in ticks.waits
                val open = { asked = bill.key }
                val switch = { to: Boolean -> if (bill.kind == Due.BUDGET) ticks.set(bill.id!!, bill.name, to) else asked = bill.key }
                when (view) {
                    BillView.CARDS -> Tile(bill, waits, Modifier.animateItem(), open, switch)
                    BillView.COLLAPSED -> Compact(bill, waits, Modifier.animateItem(), open, switch)
                    BillView.LIST -> ListRow(bill, waits, Modifier.animateItem(), open, switch)
                }
            }
            if (b?.coming?.any == true) line("coming") { Column { Title(stringResource(R.string.coming_in)); Gap(6); ComingIn(b.coming) { FreeThen(b.coming) } } }
        }
    }
    val due = all.find { it.key == asked }
    val item = items.find { asked == keyOf(it) }
    // Paid meanwhile, so there is nothing left to open, and next month it mustn't open by itself.
    LaunchedEffect(dashboard.at, asked) { if (asked.isNotEmpty() && moods != null && !dashboard.loading && due == null && item == null) asked = "" }
    val close = { asked = ""; sheet = "" }
    if (item != null || due?.kind == Due.BUDGET) {
        val it = item ?: due!!.let { bill -> BudgetItem(bill.id!!, bill.category, bill.name, bill.total ?: bill.amount, isChecked = bill.done, paidAmount = bill.paid) }
        BudgetBill(it, due?.let { bill -> words(bill).replace("\n", ", ") } ?: about(it, it.id in ticks.waits, priced = false), close) { paid -> ticks.set(it.id, it.name, paid) }
    } else if (due != null) when (due.kind) {
        Due.LOAN -> LoanBill(due, close)
        Due.CARD -> d?.let { PayCard(it, due.id, close) }
        else -> PaySimple(due, close)
    }
    if (b != null) when (sheet) {
        SUM -> AddsUp(b.disc, close)
        MONTH -> BillsAnew(close)
        GIVE -> PaySimple(Due(Due.DONATION, null, stringResource(R.string.donation), b.donation.amount), close)
    }
}

private const val SUM = "sum"
private const val MONTH = "month"
private const val GIVE = "give"

private fun keyOf(item: BudgetItem) = "${Due.BUDGET}:${item.id}"

/** One line of the page that is as wide as all of it. */
private fun LazyStaggeredGridScope.line(key: String, content: @Composable () -> Unit) = item(key, span = StaggeredGridItemSpan.FullLine) { Box(Modifier.animateItem()) { content() } }

/** What this month still takes, how much of it all is a need, and the way to a new month. */
@Composable
private fun StillToPay(left: BigDecimal, paid: String, parts: List<Share>, onSum: (() -> Unit)?, onMonth: (() -> Unit)?) = Panel(Modifier.fillMaxWidth()) {
    Beside({ if (onMonth != null) QuietButton(stringResource(R.string.new_month), onMonth, fill = shades.up) }, Modifier.fillMaxWidth(), middle = true) {
        Column {
            Words(stringResource(R.string.still_to_pay_month), 14, 600, shades.sub, line = 19)
            Words(Money.amount(left), 30, 800, tight = -3f, line = 38, lines = 1)
        }
    }
    if (paid.isNotEmpty()) Words(paid, 14, 500, shades.sub, line = 20)
    if (parts.isNotEmpty()) { Gap(12); NeedsLine(parts) }
    if (onSum != null) Row(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onSum).heightIn(44.dp).fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Words(stringResource(R.string.how_it_adds_up), 14, 700, shades.word, Modifier.weight(1f), line = 20)
        Sign(Icons.right, 16, shades.sub)
    }
}

/** The items under their categories, then each card's next statement, and the loans, installments and donation that no item stands for. */
private fun LazyStaggeredGridScope.byCategory(b: Budget?, items: List<BudgetItem>, categories: List<Category>, loans: List<Due>, ticks: Ticks, turned: Map<String, Boolean>, onTurn: (String, Boolean) -> Unit, onOpen: (String) -> Unit, onSheet: (String) -> Unit) {
    for ((category, some) in items.byCategory(categories) { it.category }) line("group ${category.name}") {
        val open = turned[category.name] ?: some.any { !it.isChecked }
        Group(category, some, ticks.waits, open, Modifier, { onTurn(category.name, !open) }, { onOpen(keyOf(it)) }) { item, paid ->
            onTurn(category.name, true)                                          // it doesn't close under the finger
            ticks.set(item.id, item.name, paid)
        }
    }
    if (b != null && b.cards.isNotEmpty()) {
        line("cards") { Title(stringResource(R.string.card_statements)) }
        for (card in b.cards) line("card ${card.id}") { val go = LocalGo.current; CardStatement(card, b.installments, Modifier) { go(Place.Card(card.id)) } }
        line("about cards") { Words(stringResource(R.string.statements_text), 13, 500, shades.sub, Modifier.padding(4.dp, 2.dp), line = 18) }
    }
    if (loans.isNotEmpty()) {
        line("loans") { Title(stringResource(R.string.loans)) }
        for (loan in loans) line(loan.key) { Item(loan.name, whenDue(loan), Money.amount(loan.amount), onClick = { onOpen(loan.key) }) { Sign(Icons.loan, 22, shades.word) } }
    }
    val plans = b?.installments.orEmpty().filterNot { it.onCard }
    if (b != null && plans.isNotEmpty()) {
        line("plans") { val today = LocalWallet.current.today(); Title(b.installmentPeriod?.let { stringResource(R.string.installments_for, days.month(it, today)) } ?: stringResource(R.string.installments)) }
        for (plan in plans) line("plan ${plan.id}") {
            val go = LocalGo.current
            val paid = plan.lastPaidMonth?.let { last -> b.installmentPeriod?.let { last >= it } } == true
            Item(plan.product, listOf(if (paid) stringResource(R.string.paid_this_month) else stringResource(R.string.due_day, plan.paymentDay), pluralStringResource(R.plurals.months_left, plan.remainingMonths, plan.remainingMonths, plan.months)).joinToString(", "),
                Money.amount(plan.monthlyAmount), onClick = { go(Place.Plan(plan.id)) }) { Sign(if (paid) Icons.check else Icons.installment, 22, shades.word) }
        }
    }
    if (b != null && b.donation.target.signum() > 0) {
        line("donation") { Title(stringResource(R.string.donation)) }
        line("give") {
            val go = LocalGo.current
            Item(stringResource(R.string.this_months_donation), stringResource(if (b.donation.paid) R.string.given_this_month else R.string.still_to_give), Money.amount(b.donation.amount),
                onClick = { if (b.donation.paid) go(Place.Donations) else onSheet(GIVE) }) { Sign(if (b.donation.paid) Icons.check else Icons.donation, 22, shades.word) }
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

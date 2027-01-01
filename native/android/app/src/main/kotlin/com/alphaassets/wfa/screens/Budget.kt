package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Added
import com.alphaassets.core.Budget
import com.alphaassets.core.BudgetItem
import com.alphaassets.core.BudgetSettings
import com.alphaassets.core.Category
import com.alphaassets.core.Due
import com.alphaassets.core.Equation
import com.alphaassets.core.Failure
import com.alphaassets.core.Installment
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Statement
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.core.byCategory
import com.alphaassets.core.byNeed
import com.alphaassets.core.ticks
import com.alphaassets.core.with
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.coroutines.launch

/** Budget items that were ticked or unticked on this phone. They count as such at once: [all]. [waits]: the ones the server doesn't know about yet. */
class Ticks(val all: Map<Int, Boolean>, val waits: Set<Int>, val set: (id: Int, name: String, paid: Boolean) -> Unit)

@Composable
fun rememberTicks(budget: Budget?): Ticks {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val work = LocalWork.current
    val res = LocalResources.current
    /** Switched and sent, but the lists on the screen are still the ones from before. */
    var sent by remember { mutableStateOf(emptyMap<Int, Boolean>()) }
    LaunchedEffect(budget) { sent = sent.filter { (id, to) -> budget?.items?.find { it.id == id }?.isChecked != to } }
    val onTheWay = ticks(unsent(Waiting.BILL))

    fun tick(id: Int, name: String, to: Boolean, undo: Boolean = false) {
        work.launch {
            try {
                val added = wallet.add(Waiting.BILL, "POST", "/api/budget/$id/check", body("to" to to), name, res.getString(if (to) R.string.marked_paid else R.string.marked_unpaid))
                if (added is Added.NeedsYou) { voice.say(added.change.refusal); wallet.remove(added.change); return@launch }
                if (added is Added.Sent) sent = sent + (id to to)
                if (!undo) voice.say(res.getString(if (to) R.string.is_paid else R.string.is_unpaid, name), res.getString(R.string.undo)) { tick(id, name, !to, undo = true) }
            } catch (e: Failure) { voice.say(e.sentence(res)) }
        }
    }
    return Ticks(sent + onTheWay, onTheWay.keys) { id, name, paid -> tick(id, name, paid) }
}

/** What is paid every month: the list behind the Bills screen, with everything that can be changed about it. */
@Composable
fun BudgetPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Budget>(Paths.BUDGET)
    val categories = known<List<Category>>(Paths.CATEGORIES).value.orEmpty()
    val ticks = rememberTicks(shown.value)
    val today = LocalWallet.current.today()
    var sheet by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf<Int?>(null) }
    /** Opened or closed by hand. Every other category closes once all of it is paid. */
    var turned by rememberSaveable { mutableStateOf(emptyMap<String, Boolean>()) }
    val items = shown.value?.items.orEmpty().with(ticks.all)
    val hide = balanceHidden()
    val add = stringResource(R.string.add_budget_item)
    ListPage(stringResource(R.string.budget), shown, listOf(Paths.BUDGET, Paths.CATEGORIES), onBack, { Plus(add) { go(Place.Item()) } }) {
        val b = shown.value ?: return@ListPage
        val direct = b.installments.filterNot { it.onCard }
        if (items.isNotEmpty() || b.cards.isNotEmpty() || direct.isNotEmpty() || b.donation.target.signum() > 0) item("card") {
            val done = items.count { it.isChecked }
            BigCard(stringResource(R.string.still_to_pay_name), Icons.bills, b.disc.toPay, listOfNotNull(
                stringResource(R.string.paid_so_far, Money.amount(b.totalChecked)), if (items.isEmpty()) null else pluralStringResource(R.plurals.budget_finished, items.size, done, items.size)).joinToString("\n"),
                listOfNotNull(Act(stringResource(R.string.how_it_adds_up)) { sheet = "sum" }.takeUnless { hide }, Act(stringResource(R.string.new_month)) { sheet = "month" }.takeIf { items.isNotEmpty() }), if (items.isEmpty()) null else done.toFloat() / items.size)
        }
        if (b.coming.any) {
            item("coming title") { Title(stringResource(R.string.coming_in)) }
            item("coming") { ComingIn(b.coming) { FreeThen(b.coming) } }
        }
        if (items.isEmpty()) item("none") { Empty(stringResource(R.string.no_budget_items), stringResource(R.string.add_first_bill), { go(Place.Item()) }) }
        else item("needs") { Needs(items.byNeed(categories)) }
        items(items.byCategory(categories) { it.category }, key = { "group ${it.first.name}" }) { (category, some) ->
            val open = turned[category.name] ?: some.any { !it.isChecked }
            Group(category, some, ticks.waits, open, Modifier.animateItem(), { turned = turned + (category.name to !open) }, { asked = it.id }) { item, paid ->
                turned = turned + (category.name to true)                        // it doesn't close under the finger
                ticks.set(item.id, item.name, paid)
            }
        }
        if (b.cards.isNotEmpty()) {
            item("cards") { Title(stringResource(R.string.card_statements)) }
            items(b.cards, key = { "card ${it.id}" }) { card -> CardStatement(card, b.installments, Modifier.animateItem()) { go(Place.Card(card.id)) } }
            item("about cards") { Words(stringResource(R.string.statements_text), 13, 500, shades.sub, Modifier.padding(4.dp, 2.dp), line = 18) }
        }
        if (direct.isNotEmpty()) {
            item("plans") { Title(b.installmentPeriod?.let { stringResource(R.string.installments_for, days.month(it, today)) } ?: stringResource(R.string.installments)) }
            items(direct, key = { "plan ${it.id}" }) { plan ->
                val paid = plan.lastPaidMonth?.let { last -> b.installmentPeriod?.let { last >= it } } == true
                Item(plan.product, listOf(if (paid) stringResource(R.string.paid_this_month) else stringResource(R.string.due_day, plan.paymentDay), pluralStringResource(R.plurals.months_left, plan.remainingMonths, plan.remainingMonths, plan.months)).joinToString(", "),
                    Money.amount(plan.monthlyAmount), Modifier.animateItem(), { go(Place.Plan(plan.id)) }) { Sign(if (paid) Icons.check else Icons.installment, 22, shades.word) }
            }
        }
        if (b.donation.target.signum() > 0) {
            item("donation") { Title(stringResource(R.string.donation)) }
            item("give") {
                Item(stringResource(R.string.this_months_donation), stringResource(if (b.donation.paid) R.string.given_this_month else R.string.still_to_give), Money.amount(b.donation.amount),
                    onClick = { if (b.donation.paid) go(Place.Donations) else sheet = "donation" }) { Sign(if (b.donation.paid) Icons.check else Icons.donation, 22, shades.word) }
            }
        }
    }
    val close = { sheet = "" }
    shown.value?.let { b ->
        when (sheet) {
            "sum" -> AddsUp(b.disc, close)
            "month" -> NewMonth(close)
            "donation" -> PaySimple(Due(Due.DONATION, null, stringResource(R.string.donation), b.donation.amount), close)
        }
    }
    items.find { it.id == asked }?.let { item -> BudgetBill(item, about(item, item.id in ticks.waits, priced = false).let { if (item.category == item.name) it else it.replaceFirstChar(Char::lowercase) }, { asked = null }) { ticks.set(item.id, item.name, it) } }
}

@Composable
fun needName(need: String): String = stringResource(when (need) { "want" -> R.string.want; "save" -> R.string.savings; else -> R.string.need })

/** "USD 20.00 at 48.9", or null for a price in the main currency. */
@Composable
fun price(item: BudgetItem): String? = if (!item.foreign) null else Money.of(item.currency, item.foreignAmount!!).let { p -> item.fxRate?.let { stringResource(R.string.price_at, p, Money.plain(it, 4)) } ?: p }

/** What there is to know about an item next to its name and amount. */
@Composable
private fun about(item: BudgetItem, waits: Boolean, priced: Boolean = true): String = listOfNotNull(
    if (priced) price(item) else null,
    if (item.billingDay > 0) stringResource(R.string.due_day, item.billingDay) else null, if (item.isSubscription) stringResource(R.string.charged_by_itself) else null,
    item.paidAmount?.takeIf { !item.isChecked && it.signum() > 0 }?.let { stringResource(R.string.part_paid, Money.amount(it), Money.amount(item.amount)) }, if (waits) stringResource(R.string.not_sent) else null).mapIndexed { i, one -> if (i == 0) one else one.replaceFirstChar(Char::lowercase) }.joinToString(", ")

/** The square with a category's picture. */
@Composable
fun CategoryMark(name: String, done: Boolean = false) = Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(shades.up), Alignment.Center) { Sign(if (done) Icons.check else Icons.category(name), 22, shades.word) }

/** Part of a list that opens and closes with a tap on its first line. */
@Composable
fun Fold(open: Boolean, onTurn: () -> Unit, modifier: Modifier = Modifier, start: (@Composable () -> Unit)?, title: String, sub: String, figure: String, small: String = "", content: @Composable () -> Unit) = Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(shades.panel)) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onTurn).semantics { if (open) collapse { onTurn(); true } else expand { onTurn(); true } }.heightIn(64.dp).padding(14.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        start?.invoke()
        Beside({
            if (figure.isNotEmpty()) Column(horizontalAlignment = Alignment.End) {
                Words(figure, 15, 800, line = 20, lines = 1)
                if (small.isNotEmpty()) Words(small, 13, 500, shades.sub, line = 18, align = TextAlign.End)
            }
        }, Modifier.weight(1f), middle = true) {
            Column {
                Words(title, 15, 700, line = 20, lines = 2)
                if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18)
            }
        }
        Sign(if (open) Icons.up else Icons.down, 16, shades.sub)
    }
    if (open) { content(); Gap(6) }
}

/** One line of a fold, with a switch at its end. */
@Composable
fun Switched(name: String, sub: String, amount: String, on: Boolean, says: String, onSwitch: ((Boolean) -> Unit)?, quiet: Boolean = false, can: Boolean = true, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).heightIn(52.dp).padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    Beside({ Words(amount, 15, 700, if (quiet) shades.sub else shades.ink, line = 20, lines = 1) }, Modifier.weight(1f).padding(end = if (onSwitch == null) 10.dp else 0.dp), middle = true) {
        Column {
            Words(name, 15, 600, if (quiet) shades.sub else shades.ink, line = 20, lines = 2)
            if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18)
        }
    }
    if (onSwitch != null) Toggle(on, onSwitch, says, enabled = can)
}

/** One category: what is left of it, and its items with their switches. */
@Composable
private fun Group(category: Category, items: List<BudgetItem>, waits: Set<Int>, open: Boolean, modifier: Modifier, onTurn: () -> Unit, onOpen: (BudgetItem) -> Unit, onSwitch: (BudgetItem, Boolean) -> Unit) {
    val (total, left) = items.sumOf { it.amount } to items.sumOf { it.left }
    val paid = items.count { it.isChecked }
    val all = paid == items.size
    Fold(open, onTurn, modifier, { CategoryMark(category.name, all) }, categoryName(category.name), stringResource(R.string.kind_paid, needName(category.need), paid, items.size), if (all) stringResource(R.string.paid) else Money.amount(left),
        if (all) Money.amount(total) else if (left < total) stringResource(R.string.left_of_total, Money.amount(total)) else stringResource(R.string.to_pay)) {
        items.forEach { item ->
            Switched(LocalResources.current.called(item.name), about(item, item.id in waits), Money.amount(if (item.isChecked) item.amount else item.left), item.isChecked, stringResource(R.string.paid_switch, item.name), { onSwitch(item, it) }, quiet = item.isChecked) { onOpen(item) }
        }
    }
}

/** A card's next statement: the months it has billed or will bill, and what was bought. All of it is read only here. */
@Composable
private fun CardStatement(card: Statement, plans: List<Installment>, modifier: Modifier, onOpen: () -> Unit) = Panel(modifier.fillMaxWidth(), onClick = onOpen) {
    val today = LocalWallet.current.today()
    @Composable fun step(id: Int, now: (Installment) -> Pair<Int, Int>?) = plans.find { it.id == id }?.let { plan -> now(plan)?.let { (month, left) -> stringResource(R.string.month_n_of, month, plan.months, left) } }
    Beside({ Words(Money.amount(card.estimate), 15, 800, line = 21, lines = 1) }, Modifier.fillMaxWidth()) {
        Column {
            Words(card.name, 15, 700, line = 21)
            card.nextCutoff?.let { Words(stringResource(R.string.statement_of, days.short(it, today)), 13, 500, shades.sub, line = 18) }
        }
    }
    Gap(4)
    card.billed.forEachIndexed { i, m ->
        val later = card.billed.drop(i + 1).count { it.id == m.id }                  // several months of one plan can be on it
        Fact(m.product, Money.amount(m.amount), listOfNotNull(m.period?.let { stringResource(R.string.month_was_billed, days.month(it, today)) }, step(m.id) { it.billedCount - later to it.remainingMonths + later }).joinToString(", "))
    }
    card.upcoming.forEach { m ->
        Fact(m.product, Money.amount(m.amount), listOfNotNull(card.nextCutoff?.let { stringResource(R.string.bills_on, days.short(it, today)) }, step(m.id) { plan -> plan.nextMonthNo?.let { it to plan.remainingMonths - 1 } }, if (card.held.signum() > 0) stringResource(R.string.counts_from_paycheck) else null).joinToString(", ").replaceFirstChar(Char::uppercase))
    }
    if (card.purchases.signum() > 0) Fact(stringResource(R.string.purchases_on_card), Money.amount(card.purchases))
    if (card.billed.isEmpty() && card.upcoming.isEmpty() && card.purchases.signum() <= 0) Words(stringResource(R.string.nothing_on_statement), 14, 500, shades.sub, line = 20)
    if (card.credit.signum() > 0) Fact(stringResource(R.string.credit_on_card), Money.amount(card.credit.negate()), stringResource(R.string.paid_ahead))
    if (card.credit.signum() > 0 || card.held.signum() > 0) Fact(stringResource(R.string.set_aside_now), Money.amount(card.owed), strong = true)
    if (card.held.signum() > 0) card.heldUntil?.let { Words(stringResource(R.string.counts_later_above, days.short(it, today)), 13, 500, shades.sub, line = 18) }
}

/** An amount that is taken off. One below zero is given back: a credit. */
private fun off(amount: BigDecimal): String = when (amount.signum()) { 0 -> Money.amount(amount); 1 -> Money.amount(amount.negate()); else -> "+" + Money.amount(amount.negate()) }

/** What there is, less everything still to pay, each counted once. */
@Composable
private fun AddsUp(d: Equation, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.free_to_spend), stringResource(R.string.counted_once)) {
    Panel(Modifier.fillMaxWidth()) {
        Fact(stringResource(R.string.bank_accounts), Money.amount(d.banks))
        Fact(stringResource(R.string.cash), Money.amount(d.cash))
        Fact(stringResource(R.string.owed_to_you), Money.amount(d.owedToMe))
        Fact(stringResource(R.string.you_owe_people), off(d.iOwe))
        Fact(stringResource(R.string.card_statements), off(d.cardStatements), stringResource(R.string.sum_cards))
        Fact(stringResource(R.string.sum_budget_name), off(d.budgetUnpaid), stringResource(R.string.sum_budget))
        Fact(stringResource(R.string.sum_installments_name), off(d.installments), stringResource(R.string.sum_installments))
        if (d.loans.signum() != 0) Fact(stringResource(R.string.loan_payments), off(d.loans), stringResource(R.string.sum_loans))
        Fact(stringResource(R.string.donation_left), off(d.donation))
        Fact(stringResource(R.string.free_to_spend), Money.amount(d.discretionary), strong = true, color = shades.left(d.discretionary))
    }
    Gap(4)
}

/** Every item is unpaid again: now, or by itself on a day of each month. */
@Composable
private fun NewMonth(onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val shown = known<BudgetSettings>(Paths.BUDGET_SETTINGS)
    val settings = shown.value
    var asked by rememberSaveable { mutableStateOf("") }
    if (asked == "sure") return Sure(stringResource(R.string.mark_all_ask), stringResource(R.string.mark_all_text), stringResource(R.string.mark_all), doing, onClose, stringResource(R.string.not_now)) {
        doing.go({ wallet.change("POST", "/api/budget/reset") }) { voice.say(res.getString(R.string.all_unpaid)); onClose() }
    }
    if (asked == "day") return OneOf(stringResource(R.string.reset_day), stringResource(R.string.reset_day_text), listOf(0 to stringResource(R.string.off)) + (1..31).map { it to "$it" }, settings?.autoResetDay ?: 0, { asked = "" }) { day ->
        doing.go({ wallet.change("POST", "/api/budget/auto-reset-day", body("day" to day)) }) { voice.say(if (day == 0) res.getString(R.string.turned_off) else res.getString(R.string.reset_on, day)) }
    }
    Sheet(onClose, stringResource(R.string.new_month), stringResource(R.string.new_month_text)) {
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        Pick(stringResource(R.string.reset_day), settings?.let { if (it.autoResetDay == 0) stringResource(R.string.off) else stringResource(R.string.day_of_month, it.autoResetDay) }.orEmpty(), { if (online) asked = "day" }, hint = "–",
            small = settings?.lastResetDate?.let { stringResource(R.string.last_done, days.short(it, wallet.today())) }.orEmpty())
        Gap(12)
        MainButton(stringResource(R.string.mark_all), { asked = "sure" }, enabled = online)
    }
}

/** A budget item: paid, in full or in part, and what else can be done with it. [sub]: when it is due. */
@Composable
fun BudgetBill(item: BudgetItem, sub: String, onClose: () -> Unit, onTick: (Boolean) -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val doing = rememberDoing()
    val online by wallet.online.collectAsStateWithLifecycle()
    var asked by rememberSaveable { mutableStateOf("") }
    if (asked == "part") {
        val sum = rememberSum(accepts = Accepts(min = BigDecimal("0.01")))
        val rest = sum.value.ready()?.let { item.left - it }
        val line = when (rest?.signum()) { null -> ""; 1 -> stringResource(R.string.leaves_to_pay, Money.egp(rest)); 0 -> stringResource(R.string.pays_item); else -> stringResource(R.string.more_than_planned, Money.egp(rest.negate())) }
        return AmountSheet(stringResource(R.string.pay_part), stringResource(R.string.name_left, item.name, Money.egp(item.left)), sum, stringResource(R.string.save), doing, onClose, line) { amount ->
            doing.go({ wallet.change("POST", "/api/budget/${item.id}/pay", body("amount" to amount)) }) { answer ->
                voice.say(res.getString(if (answer.json.word("completed") == "true") R.string.is_paid else R.string.part_saved, item.name)); onClose()
            }
        }
    }
    if (asked == "delete") return Sure(stringResource(R.string.delete_name, item.name), stringResource(R.string.delete_item_text), stringResource(R.string.delete), doing, onClose) {
        doing.go({ wallet.change("DELETE", "/api/budget/${item.id}") }) { voice.say(res.getString(R.string.deleted)); onClose() }
    }
    Sheet(onClose, LocalResources.current.called(item.name), listOf(item.category.takeIf { it != item.name }?.let { categoryName(it) }.orEmpty(), price(item).orEmpty(), sub).filter { it.isNotEmpty() }.joinToString(", ")) {
        Words(Money.egp(if (item.isChecked) item.amount else item.left), 30, 800, tight = -3f, line = 38)
        Gap(16)
        if (item.isChecked) MainButton(stringResource(R.string.not_paid_after_all), { onTick(false); onClose() })
        else {
            MainButton(stringResource(R.string.i_paid_it), { onTick(true); onClose() })
            Gap(8)
            QuietButton(stringResource(R.string.pay_part), { asked = "part" }, Modifier.fillMaxWidth())
        }
        Gap(8)
        Abreast {
            QuietButton(stringResource(R.string.edit), { onClose(); go(Place.Item(item.id)) }, icon = Icons.edit)
            QuietButton(stringResource(R.string.delete), { asked = "delete" }, icon = Icons.trash, enabled = online)
        }
    }
}

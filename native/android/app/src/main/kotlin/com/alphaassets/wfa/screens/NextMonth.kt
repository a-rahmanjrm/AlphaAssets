package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Category
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.NextMonth
import com.alphaassets.core.Owing
import com.alphaassets.core.Paths
import com.alphaassets.core.PlannedItem
import com.alphaassets.core.Split
import com.alphaassets.core.Standing
import com.alphaassets.core.body
import com.alphaassets.core.byCategory
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Keys
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Typed
import com.alphaassets.wfa.design.UpTo
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the next month asks for, and the paycheck that covers it. */
@Composable
fun NextMonthPage(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val work = LocalWork.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val shown = known<NextMonth>(Paths.NEXT_MONTH)
    val categories = known<List<Category>>(Paths.CATEGORIES).value.orEmpty()
    var asked by rememberSaveable { mutableStateOf("") }
    var turned by rememberSaveable { mutableStateOf(emptySet<String>()) }
    /** Switched, while the list on the screen is still the one from before. */
    var turning by remember { mutableStateOf(emptyMap<Int, Boolean>()) }
    LaunchedEffect(shown.value) { turning = turning.filter { (id, to) -> shown.value?.items?.find { it.id == id }?.let { it.isIncluded != to } == true } }
    fun include(item: PlannedItem, to: Boolean) {
        turning = turning + (item.id to to)
        work.launch { try { wallet.change("POST", "/api/next-month/${item.id}/toggle", body("to" to to)) } catch (e: Failure) { turning = turning - item.id; voice.say(e.sentence(res)) } }
    }
    fun copy() = doing.go({ wallet.change("POST", "/api/next-month/copy-budget") }) { answer ->
        val count = answer.json.word("count").toIntOrNull() ?: 0
        voice.say(if (count > 0) res.getQuantityString(R.plurals.copied_items, count, count) else res.getString(R.string.budget_is_empty)); asked = ""
    }
    val items = shown.value?.items.orEmpty().map { item -> turning[item.id]?.let { item.copy(isIncluded = it) } ?: item }
    val add = stringResource(R.string.add_to_next_month)
    val hide = balanceHidden()
    ListPage(stringResource(R.string.next_month), shown, listOf(Paths.NEXT_MONTH, Paths.CATEGORIES), onBack, { Plus(add) { go(Place.Item(next = true)) } }) {
        val n = shown.value ?: return@ListPage
        if (hide) item("hidden") { HiddenNote() }
        else item("card") {
            BigCard(stringResource(R.string.paycheck_needed), Icons.nextMonth, n.needed, listOf(monthOf(n), covers(n)).filter { it.isNotEmpty() }.joinToString("\n"), listOf(Act(stringResource(R.string.try_salary)) { asked = "try" }))
        }
        if (n.items.isEmpty()) item("none") {
            Refusal(doing, Modifier.padding(top = 4.dp))
            Empty(stringResource(R.string.nothing_planned), stringResource(R.string.copy_budget), ::copy, enabled = online && !doing.busy)
        }
        if (!hide) item("story") {
            Panel(Modifier.fillMaxWidth()) {
                Words(story(n), 15, 500, line = 22)
                if (n.expected.signum() > 0) Words(if (n.newDisc.signum() >= 0) stringResource(R.string.to_enjoy, Money.egp(n.newDisc)) else stringResource(R.string.short_next, Money.egp(n.newDisc.negate())), 15, 800, shades.left(n.newDisc), modifier = Modifier.padding(top = 6.dp), line = 22)
            }
        }
        item("expected") {
            Pick(stringResource(R.string.paycheck_expected), if (n.expected.signum() > 0) Money.amount(n.expected) else "", { if (online) asked = "expected" }, hint = stringResource(R.string.not_set),
                small = if (n.expectedSource == "last_paycheck" && n.expected.signum() > 0) stringResource(R.string.your_last_paycheck) else "")
        }
        if (!hide) item("then") {
            Panel(Modifier.fillMaxWidth()) { Fact(stringResource(R.string.free_then), if (n.expected.signum() > 0) Money.amount(n.newDisc) else "–", stringResource(if (n.expected.signum() > 0) R.string.after_everything else R.string.set_paycheck_first), strong = true, color = if (n.expected.signum() > 0) shades.left(n.newDisc) else Color.Unspecified) }
        }
        n.split?.takeUnless { hide }?.let { s ->
            item("split title") { Title(stringResource(R.string.where_it_goes)) }
            item("split") { WhereItGoes(n, s) }
        }
        if (!hide) item("carried title") { Title(stringResource(R.string.carried_over)) }
        if (!hide) item("carried") {
            val over = n.disc.signum() >= 0
            Item(stringResource(if (over) R.string.left_over else R.string.short_now), stringResource(if (over) R.string.left_over_text else R.string.short_now_text), plus(n.disc))
        }
        if (!hide && n.debts.later.signum() > 0) item("later") { Item(stringResource(R.string.debts_wait), stringResource(R.string.debts_wait_text), plus(n.debts.later)) }
        if (!hide && n.cards.later.signum() > 0) item("cards later") { Item(stringResource(R.string.cards_wait), stringResource(R.string.debts_wait_text), plus(n.cards.later)) }
        if (!hide && n.debts.rows.isNotEmpty()) {
            item("debts title") { Title(stringResource(R.string.debts_back)) }
            item("debts ways") { DebtWays(n, online && !doing.busy) { mode -> doing.go({ wallet.change("PUT", PLAN_DEBTS, body("mode" to mode)) }) { } } }
            if (n.items.isNotEmpty()) item("debts refused") { Refusal(doing) }
            items(n.debts.rows, key = { "debt ${it.uid}" }) { one -> OneDebt(one, n.debts.inParts, Modifier.animateItem()) { if (online) asked = "debt ${one.uid}" } }
        }
        if (!hide && n.cards.rows.isNotEmpty()) {
            item("cards title") { Title(stringResource(R.string.your_cards)) }
            items(n.cards.rows, key = { "card ${it.id}" }) { one -> OneCard(one, Modifier.animateItem()) { if (online) asked = "card ${one.id}" } }
        }
        if (!hide) {
            item("usual title") { Title(stringResource(R.string.usually_spend)) }
            item("usual") { Usually(n, online && !doing.busy) { months -> doing.go({ wallet.change("PUT", PLAN_DEBTS, body("mode" to Owing.PARTS, "months" to months)) }) { voice.say(res.getString(R.string.saved)) } } }
        }
        if (n.coming.any) {
            item("coming title") { Title(stringResource(R.string.coming_interest)) }
            item("coming") { ComingIn(n.coming) { if (n.coming.total.signum() > 0) Fact(stringResource(R.string.total), plus(n.coming.total), strong = true, color = shades.plus) } }
        }
        if (n.loans.isNotEmpty()) {
            item("loans title") { Title(stringResource(R.string.loan_payments)) }
            item("loans") { Panel(Modifier.fillMaxWidth()) { n.loans.forEach { Fact(it.name, Money.amount(it.amount)) }; Added(n.loansTotal) } }
        }
        if (n.installments.isNotEmpty()) {
            item("plans title") { Title(stringResource(R.string.installments)) }
            item("plans") {
                Panel(Modifier.fillMaxWidth()) {
                    n.installments.forEach { Fact(it.product, Money.amount(it.amount), if (it.onCard) stringResource(R.string.on_statement, it.cardName) else stringResource(R.string.paid_directly)) }
                    Added(n.installmentsTotal)
                }
            }
        }
        if (items.isEmpty()) return@ListPage
        item("items title") { Title(stringResource(R.string.what_you_planned)) }
        items(items.byCategory(categories) { it.category }, key = { "group ${it.first.name}" }) { (category, some) ->
            val counted = some.filter { it.counts }
            Fold(category.name !in turned, { turned = if (category.name in turned) turned - category.name else turned + category.name }, Modifier.animateItem(), { CategoryMark(category.name) }, categoryName(category.name),
                stringResource(R.string.kind_included, needName(category.need), counted.size, some.size), Money.amount(counted.sumOf { it.amount })) {
                some.forEach { item ->
                    val sub = when { item.replacedBySplit -> stringResource(R.string.covered_by_donation); item.replacedByAuto -> stringResource(R.string.added_by_itself); !item.isIncluded -> stringResource(R.string.skipped_next); else -> "" }
                    Switched(item.name, sub, Money.amount(item.amount), item.isIncluded, stringResource(R.string.include_item, item.name), { to: Boolean -> include(item, to) }.takeUnless { item.replaced }, quiet = !item.counts, can = online) { asked = "item ${item.id}" }
                }
            }
        }
        item("copy") { QuietButton(stringResource(R.string.copy_budget), { asked = "copy" }, Modifier.fillMaxWidth().padding(top = 8.dp), Icons.bills, enabled = online) }
    }
    val close = { asked = "" }
    val n = shown.value ?: return
    when (asked.substringBefore(' ')) {
        "try" -> TrySalary(close)
        "expected" -> {
            val sum = rememberSum(n.expected.takeIf { it.signum() > 0 }, Accepts(min = BigDecimal.ZERO))
            AmountSheet(stringResource(R.string.paycheck_expected), monthOf(n), sum, stringResource(R.string.save), doing, close) { amount ->
                doing.go({ wallet.change("POST", "/api/next-month/expected", body("amount" to amount)) }) { voice.say(res.getString(R.string.saved)); close() }
            }
        }
        "copy" -> Sure(stringResource(R.string.copy_budget_ask), stringResource(R.string.copy_budget_text), stringResource(R.string.replace), doing, close) { copy() }
        "debt" -> n.debts.rows.find { "debt ${it.uid}" == asked }?.let { DebtSheet(it, close) }
        "card" -> n.cards.rows.find { "card ${it.id}" == asked }?.let { CardSheet(it, close) }
        "item" -> items.find { "item ${it.id}" == asked }?.let { OpenItem(it, close) }
    }
}

@Composable
private fun monthOf(n: NextMonth): String = n.period?.let { days.month(it, LocalWallet.current.today()) }.orEmpty()

/** What the paycheck that is needed pays for. */
@Composable
private fun covers(n: NextMonth): String = when {
    n.planned.signum() <= 0 && n.carried.signum() >= 0 -> stringResource(R.string.covers_nothing)
    n.expensesNeeded.signum() < 0 -> stringResource(if (n.coming.total.signum() > 0) R.string.covers_spare_interest else R.string.covers_spare, Money.egp(n.expensesNeeded.negate()))
    n.expensesNeeded.signum() == 0 -> stringResource(R.string.covers_exactly)
    n.split == null -> stringResource(R.string.covers_expenses)
    else -> stringResource(when { n.donationPercent.signum() > 0 && n.lifePlan -> R.string.covers_all; n.donationPercent.signum() > 0 -> R.string.covers_donation; n.lifePlan -> R.string.covers_life; else -> R.string.covers_expenses })
}

/** The whole plan in a few sentences. */
@Composable
private fun story(n: NextMonth): String = listOfNotNull(
    if (n.expected.signum() > 0) stringResource(R.string.story_expect, monthOf(n), Money.egp(n.expected)) else stringResource(R.string.story_set, monthOf(n)),
    stringResource(R.string.story_bills, Money.egp(n.itemsTotal)),
    if (n.installmentsTotal.signum() > 0) stringResource(R.string.story_installments, Money.egp(n.installmentsTotal)) else null,
    if (n.loansTotal.signum() > 0) stringResource(R.string.story_loans, Money.egp(n.loansTotal)) else null,
    when (n.disc.signum()) { 1 -> stringResource(R.string.story_left, Money.egp(n.disc)); -1 -> stringResource(R.string.story_short, Money.egp(n.disc.negate())); else -> null },
    if (n.debts.later.signum() > 0) stringResource(R.string.story_later, Money.egp(n.debts.later)) else null,
    if (n.debts.cost.signum() > 0) stringResource(R.string.story_cost, Money.egp(n.debts.cost)) else null,
    if (n.cards.later.signum() > 0) stringResource(R.string.story_cards_later, Money.egp(n.cards.later)) else null,
    if (n.cards.cost.signum() > 0) stringResource(R.string.story_cards_cost, Money.egp(n.cards.cost)) else null,
    if (n.coming.total.signum() > 0) stringResource(R.string.story_interest, Money.egp(n.coming.total)) else null,
    n.split?.let { s ->
        val first = s.donation + s.life
        val need = stringResource(R.string.story_needed, Money.egp(n.needed))
        if (first.signum() <= 0) "$need." else "$need: " + stringResource(when { s.donation.signum() > 0 && s.life.signum() > 0 -> R.string.story_both_first; s.donation.signum() > 0 -> R.string.story_donation_first; else -> R.string.story_life_first }, Money.egp(first))
    }).joinToString(" ")

/** +120.00 or −120.00 */
private fun plus(amount: BigDecimal) = if (amount.signum() > 0) "+" + Money.amount(amount) else Money.amount(amount)

/** The total of a list that the app fills in by itself. */
@Composable
private fun Added(total: BigDecimal) = Fact(stringResource(R.string.total), Money.amount(total), stringResource(R.string.added_for_you), strong = true)

/** The paycheck that is needed, split the way a real one is. */
@Composable
private fun WhereItGoes(n: NextMonth, s: Split) = Panel(Modifier.fillMaxWidth()) {
    fun minus(amount: BigDecimal) = Money.amount(if (amount.signum() == 0) amount else amount.negate())
    val filling = when (s.before.stage) { Standing.FIRST -> 1; Standing.SECOND -> 2; else -> 3 }
    @Composable fun bucket(no: Int, name: String, amount: BigDecimal) = Fact("→ $name", Money.amount(amount), if (amount.signum() > 0) "" else stringResource(if (no < filling) R.string.already_full else R.string.not_reached))
    Fact(stringResource(R.string.needed_paycheck), Money.amount(s.paycheck), stringResource(R.string.whole), strong = true)
    if (s.donationPercent.signum() > 0) Fact(stringResource(R.string.donation), minus(s.donation), stringResource(R.string.of_the_paycheck, Money.plain(s.donationPercent)))
    if (s.lifePlan) {
        Fact(stringResource(R.string.life), minus(s.life), stringResource(R.string.of_the_rest, Money.plain(s.lifePercent)))
        bucket(1, stringResource(R.string.bucket_backup, 1, Money.plain(s.before.minMultiple) + "×"), s.toBackupMin)
        bucket(2, stringResource(R.string.bucket_backup, 2, Money.plain(s.before.maxMultiple) + "×"), s.toBackupMax)
        bucket(3, stringResource(R.string.bucket_savings), s.toSavings)
    }
    val (over, comes) = (n.carried.signum() >= 0) to (n.coming.total.signum() > 0)
    val parts = listOf(n.planned, n.carried.abs()) + if (comes) listOf(n.coming.total) else emptyList()
    Fact(stringResource(R.string.expenses), Money.amount(n.expensesNeeded), stringResource(when { over && comes -> R.string.planned_less_interest; over -> R.string.planned_less; comes -> R.string.planned_more_interest; else -> R.string.planned_more },
        *parts.map(Money::amount).toTypedArray()), strong = true)
}

/** What another salary would leave. Nothing is saved. */
@Composable
private fun TrySalary(onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val sum = rememberSum(accepts = Accepts(min = BigDecimal("0.01")))
    var split by remember { mutableStateOf<Split?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val salary = sum.value.value?.takeIf { it.signum() > 0 }
    LaunchedEffect(salary, online) {
        if (salary == null) { split = null; return@LaunchedEffect }
        delay(250)                                               // the person is still typing
        try { split = wallet.ask(Paths.split(salary)).read(); failure = null } catch (e: Failure) { failure = e.sentence(res) }
    }
    val typed = @Composable { Typed(sum.value, fit(42, 48), fit(22, 24), Modifier.fillMaxWidth()) }
    Sheet(onClose, stringResource(R.string.try_salary), stringResource(R.string.nothing_saved), foot = {
        if (far) UpTo(1.2f, typed)
        Keys(sum, high = 48.dp, onEnter = onClose)
        Gap(10)
        MainButton(stringResource(R.string.done), onClose)
    }) {
        if (!far) { typed(); Gap(10) }
        val s = split?.takeIf { salary != null && it.paycheck.compareTo(salary) == 0 }
        if (s == null) Problem(failure) else Panel(Modifier.fillMaxWidth()) {
            if (s.donationPercent.signum() > 0) Fact(stringResource(R.string.donation), Money.amount(s.donation.negate()), stringResource(R.string.of_the_salary, Money.plain(s.donationPercent)))
            if (s.lifePlan) Fact(stringResource(R.string.life_plan), Money.amount(s.life.negate()), stringResource(R.string.of_the_rest, Money.plain(s.lifePercent)))
            Fact(stringResource(R.string.left_for_expenses), Money.amount(s.expenses), strong = true)
        }
        Gap(12)
    }
}

@Composable
private fun OpenItem(item: PlannedItem, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var sure by rememberSaveable { mutableStateOf(false) }
    if (sure) return Sure(stringResource(R.string.delete_name, item.name), stringResource(R.string.delete_planned_text), stringResource(R.string.delete), doing, onClose) {
        doing.go({ wallet.change("DELETE", "/api/next-month/${item.id}") }) { voice.say(res.getString(R.string.deleted)); onClose() }
    }
    Sheet(onClose, item.name, item.category.takeIf { it != item.name }?.let { categoryName(it) }.orEmpty()) {
        Words(Money.egp(item.amount), 30, 800, tight = -3f, line = 38)
        Gap(16)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        Abreast {
            if (!item.replaced) QuietButton(stringResource(R.string.edit), { onClose(); go(Place.Item(item.id, next = true)) }, icon = Icons.edit)
            QuietButton(stringResource(R.string.delete), { sure = true }, icon = Icons.trash, enabled = online)
        }
    }
}

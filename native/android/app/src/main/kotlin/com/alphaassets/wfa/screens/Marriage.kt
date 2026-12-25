package com.alphaassets.wfa.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Marriage
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Wallet
import com.alphaassets.core.WeddingMonth
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.YearMonth
import kotlinx.serialization.json.JsonObject

// The three parts of the page.
private const val PLAN = "plan"
private const val LIST = "list"
private const val MONTHS = "months"
// Which things of the checklist are shown.
private const val TO_BUY = "to buy"
private const val GOT = "got"
/** The fold with what has no month yet. No category is called that: a name can't start with a space. */
private const val LOOSE = " loose"

/** The wedding planner. It is apart from the daily money, and only there for who turned it on. */
@Composable
fun MarriagePage(onBack: () -> Unit) {
    val dashboard = known<Dashboard>(Paths.DASHBOARD)
    val d = dashboard.value
    if (d == null) Page(stringResource(R.string.marriage_planner), onBack) { Nothing(dashboard) } else if (d.overview.marriage == null) TurnOn(onBack) else Planner(onBack)
}

@Composable
private fun TurnOn(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    Page(stringResource(R.string.planning_a_marriage), onBack) {
        Words(stringResource(R.string.planning_text), 16, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 23)
        Gap(18)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.turn_on_marriage), { doing.go({ wallet.change("POST", "${Paths.MARRIAGE}/plan", body("enabled" to true)) }) }, enabled = online, busy = doing.busy)
    }
}

@Composable
private fun Planner(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val shown = known<Marriage>(Paths.MARRIAGE)
    val plan = shown.value
    val doing = rememberDoing()
    val flips = rememberFlips(plan)
    var tab by rememberSaveable { mutableStateOf(PLAN) }
    var part by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var asked by rememberSaveable { mutableStateOf("") }
    /** The thing whose sheet is open, and what the sheet starts with. */
    var item by rememberSaveable { mutableStateOf<Int?>(null) }
    var step by rememberSaveable { mutableStateOf("") }
    var month by rememberSaveable { mutableStateOf("") }
    fun turn(fold: String) { open = if (fold in open) open - fold else open + fold }
    val row = @Composable { one: Marriage.Item, overdue: Boolean ->
        Switched(one.name, about(one, overdue), if (one.cost.signum() > 0 || one.bought) Money.amount(one.cost) else "", one.bought, stringResource(R.string.bought_switch, one.name), { step = if (it) BUY else BACK; item = one.id }, quiet = one.bought, can = online) { step = ""; item = one.id }
    }
    ListPage(stringResource(R.string.marriage_planner), shown, listOf(Paths.MARRIAGE), onBack, { Plus(stringResource(R.string.add_item)) { go(Place.ToBuy()) } },
        head = { Strip(listOf(PLAN to stringResource(R.string.planner), LIST to stringResource(R.string.checklist), MONTHS to stringResource(R.string.schedule)), tab) { tab = it } }) {
        if (plan == null) return@ListPage
        if (!online) item("offline") { Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(horizontal = 4.dp)) }
        when (tab) {
            LIST -> checklist(plan, part, open, { part = it }, ::turn, row) { go(Place.ToBuy()) }
            MONTHS -> schedule(plan, open, ::turn, online, { month = "$it" }, row)
            else -> planner(plan, flips, online, { asked = it }, { where -> tab = where; if (where == LIST) part = TO_BUY else if (LOOSE !in open) open = open + LOOSE }) { gift, to ->
                flips.turn("${gift.id}", to) { wallet.change("POST", "${Paths.MARRIAGE}/contributions/${gift.id}/toggle", body("to" to to)) }
            }
        }
    }
    if (plan == null) return
    plan.purchases.find { it.id == item }?.let { one -> key(one.id, step) { OpenItem(one, plan, step) { item = null } } }
    plan.months.find { "${it.month}" == month }?.let { SavedThen(it, plan.settings.monthlySaving) { month = "" } }
    val close = { asked = ""; doing.problem = null }
    fun set(vararg fields: Pair<String, Any?>) = doing.go({ wallet.change("POST", "${Paths.MARRIAGE}/settings", body(*fields)) }) { voice.say(res.getString(R.string.details_saved)); close() }
    val s = plan.settings
    when (asked) {
        TARGET -> plan.now(wallet).let { now -> MonthSheet(stringResource(R.string.wedding_month), s.target, now, YearMonth.of(now.year + 20, 12), close, stringResource(R.string.not_set_yet), doing) { set("target" to (it?.toString() ?: "")) } }
        BUDGET -> AskNumber(stringResource(R.string.total_budget), s.budget.some(), close, doing = doing) { set("budget" to it) }
        FUND -> AskNumber(stringResource(R.string.own_savings), s.fundBalance.some(), close, doing = doing) { set("fund_balance" to it) }
        MONTHLY -> AskNumber(stringResource(R.string.saving_a_month), s.monthlySaving.some(), close, doing = doing) { set("monthly_saving" to it) }
        HIDE -> Sure(stringResource(R.string.hide_marriage_ask), stringResource(R.string.hide_marriage_text), stringResource(R.string.hide_it), doing, close, stringResource(R.string.not_now)) {
            doing.go({ wallet.change("POST", "${Paths.MARRIAGE}/plan", body("enabled" to false)) }) { onBack() }
        }
    }
}

private fun BigDecimal.some() = takeIf { it.signum() > 0 }
/** The server's month. */
private fun Marriage.now(wallet: Wallet): YearMonth = summary.currentMonth ?: YearMonth.from(wallet.today())

// What can be asked on the page.
private const val TARGET = "target"
private const val BUDGET = "budget"
private const val FUND = "fund"
private const val MONTHLY = "monthly"
private const val HIDE = "hide"

/** The fund, what still needs a look, what it all adds up to, and what it is worked out from. */
private fun LazyListScope.planner(plan: Marriage, flips: Flips, online: Boolean, onAsk: (String) -> Unit, onTab: (String) -> Unit, onReceived: (Marriage.Gift, Boolean) -> Unit) {
    val s = plan.summary
    item("card") { BigCard(stringResource(R.string.wedding_fund), Icons.marriage, s.currentFund, stringResource(R.string.items_bought, s.itemsBought, s.itemsTotal), done = if (s.itemsTotal > 0) s.itemsBought.toFloat() / s.itemsTotal else null) }
    if (plan.settings.target == null) item("no month") { Notice(stringResource(R.string.set_wedding_month), Icons.clock, { onAsk(TARGET) }) }
    val short = s.shortfallMonths.filterNotNull()
    if (short.isNotEmpty()) item("short") { Notice(stringResource(R.string.runs_out_in, short.take(4).joinToString(", ") { days.short(it) }), Icons.info, { onTab(MONTHS) }, more = (short.size - 4).coerceAtLeast(0)) }
    if (s.fundingGap.signum() > 0) item("gap") { Notice(stringResource(R.string.short_of_the_rest, Money.egp(s.fundingGap)), Icons.info, null) }
    if (s.unscheduledCount > 0) item("loose") {
        Notice(if (s.unscheduledTotal.signum() == 0) pluralStringResource(R.plurals.without_month_or_price, s.unscheduledCount, s.unscheduledCount) else pluralStringResource(R.plurals.without_month, s.unscheduledCount, s.unscheduledCount, Money.egp(s.unscheduledTotal)), Icons.info, { onTab(MONTHS) })
    }
    if (s.itemsUnpriced > 0) item("unpriced") { Notice(pluralStringResource(R.plurals.without_price, s.itemsUnpriced, s.itemsUnpriced), Icons.info, { onTab(LIST) }) }
    item("budget") {
        Panel(Modifier.fillMaxWidth()) {
            val set = s.budget.signum() > 0
            Fact(stringResource(R.string.total_budget), if (set) Money.amount(s.budget) else stringResource(R.string.not_set))
            Fact(stringResource(R.string.planned_cost), Money.amount(s.totalPlanned))
            if (set) { Gap(4); Progress(s.totalPlanned.toFloat() / s.budget.toFloat()); Gap(4); Fact(stringResource(R.string.budget_remaining), Money.amount(s.budgetRemaining), strong = true) }
        }
    }
    item("sums") {
        Panel(Modifier.fillMaxWidth()) {
            Fact(stringResource(R.string.spent_so_far), Money.amount(s.spent))
            Fact(stringResource(R.string.left_to_buy), Money.amount(s.leftToBuy))
            Fact(stringResource(R.string.expected_contributions), Money.amount(s.expectedTotal))
            Fact(stringResource(R.string.projected_funds), Money.amount(s.projectedFunds), stringResource(R.string.projected_from), strong = true)
        }
    }
    item("details") { Title(stringResource(R.string.plan_details)) }
    item("boxes") {
        val set = plan.settings
        Column(Modifier.fillMaxWidth()) {
            Two({ Pick(stringResource(R.string.wedding_month), set.target?.let { days.short(it) }.orEmpty(), { onAsk(TARGET) }, it, stringResource(R.string.not_set_yet)) }, { Pick(stringResource(R.string.total_budget), set.budget.some()?.let(Money::amount).orEmpty(), { onAsk(BUDGET) }, it, "0.00") })
            Two({ Pick(stringResource(R.string.own_savings), set.fundBalance.some()?.let(Money::amount).orEmpty(), { onAsk(FUND) }, it, "0.00") }, { Pick(stringResource(R.string.saving_a_month), set.monthlySaving.some()?.let(Money::amount).orEmpty(), { onAsk(MONTHLY) }, it, "0.00") })
            Words(stringResource(R.string.savings_not_used, Money.egp(s.savingsAccount)), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20)
        }
    }
    item("gifts") { Title(stringResource(R.string.contributions)) }
    item("gift list") {
        val go = LocalGo.current
        Column(Modifier.fillMaxWidth()) {
            if (plan.contributions.isEmpty()) Words(stringResource(R.string.no_contributions), 15, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 21)
            else Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
                plan.contributions.forEach { gift ->
                    val got = flips.on("${gift.id}", gift.isReceived)
                    Switched(gift.name, about(gift, got), Money.amount(gift.amount), got, stringResource(R.string.received_from, gift.name), { onReceived(gift, it) }, quiet = got, can = online) { go(Place.Gift(gift.id)) }
                }
            }
            Gap(8)
            QuietButton(stringResource(R.string.add_contribution), { go(Place.Gift()) }, Modifier.fillMaxWidth(), Icons.plus)
        }
    }
    item("hide") { QuietButton(stringResource(R.string.hide_marriage), { onAsk(HIDE) }, Modifier.fillMaxWidth().padding(top = 18.dp), enabled = online) }
}

/** "Received", "Overdue, expected Oct 2026", "Expected Apr 2027" */
@Composable
private fun about(gift: Marriage.Gift, received: Boolean): String {
    val month = gift.expectedMonth?.let { days.short(it) }.orEmpty()
    return if (received) stringResource(R.string.received) else stringResource(if (gift.overdue) R.string.overdue_expected else R.string.expected_in_month, month)
}

/** "No price, not scheduled", "Overdue, Nov 2026", "Paid". [dated]: the month is said too, where the page doesn't say it already. */
@Composable
private fun about(item: Marriage.Item, dated: Boolean): String = if (item.bought) stringResource(R.string.paid) else listOfNotNull(
    stringResource(R.string.no_price).takeIf { item.estimate.signum() == 0 },
    stringResource(R.string.overdue_word).takeIf { item.overdue },
    item.plannedMonth?.takeIf { dated || item.overdue }?.let { days.short(it) }, stringResource(R.string.not_scheduled).takeIf { dated && item.plannedMonth == null })
    .mapIndexed { i, one -> if (i == 0 || one.last().isDigit()) one else one.replaceFirstChar(Char::lowercase) }.joinToString(", ")

/** What the home needs, in the person's own categories and rooms. */
private fun LazyListScope.checklist(plan: Marriage, part: String, open: List<String>, onPart: (String) -> Unit, onTurn: (String) -> Unit, row: @Composable (Marriage.Item, Boolean) -> Unit, onAdd: () -> Unit) {
    if (plan.purchases.isEmpty()) { item("none") { Empty(stringResource(R.string.no_items_yet), stringResource(R.string.add_item), onAdd) }; return }
    fun seen(item: Marriage.Item) = part.isEmpty() || (part == GOT) == item.bought
    item("parts") { Strip(listOf("" to stringResource(R.string.all), TO_BUY to stringResource(R.string.to_buy), GOT to stringResource(R.string.bought)), part, onPick = onPart) }
    val groups = plan.purchases.groupBy { it.category }.toList().filter { (_, all) -> all.any(::seen) }
    if (groups.isEmpty()) item("nothing") { Words(stringResource(R.string.nothing_here), 16, 500, shades.sub, Modifier.padding(4.dp, 10.dp), line = 23) }
    items(groups, key = { "group ${it.first}" }) { (category, all) ->
        Fold(category in open, { onTurn(category) }, Modifier.animateItem(), null, category, stringResource(R.string.n_of_bought, all.count { it.bought }, all.size), if (all.all { !it.bought && it.cost.signum() == 0 }) "–" else Money.amount(all.sumOf { it.cost })) {
            Column {
                for ((room, some) in all.filter(::seen).groupBy { it.room }) {
                    if (room.isNotEmpty()) Words(room, 13, 700, shades.sub, Modifier.padding(start = 14.dp, top = 6.dp), line = 18)
                    some.forEach { row(it, true) }
                }
            }
        }
    }
}

/** What every month until the wedding brings and takes. */
private fun LazyListScope.schedule(plan: Marriage, open: List<String>, onTurn: (String) -> Unit, online: Boolean, onSaved: (YearMonth?) -> Unit, row: @Composable (Marriage.Item, Boolean) -> Unit) {
    val loose = plan.unscheduled
    if (loose.isNotEmpty()) item("loose") {
        Fold(LOOSE in open, { onTurn(LOOSE) }, Modifier, null, stringResource(R.string.not_scheduled), pluralStringResource(R.plurals.items_count, loose.size, loose.size), plan.summary.unscheduledTotal.let { if (it.signum() == 0) "–" else Money.amount(it) }) { Column { loose.forEach { row(it, false) } } }
    }
    items(plan.months, key = { "${it.month}" }) { m ->
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 10.dp)) {
            val sides = Modifier.padding(horizontal = 14.dp)
            Beside({
                if (m.shortfall) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { Sign(Icons.info, 18, shades.word); Words(stringResource(R.string.shortfall), 14, 700, shades.word, line = 24, lines = 1) }
            }, sides.fillMaxWidth(), middle = true) { Words(m.month?.let { days.short(it) }.orEmpty(), 17, 800, tight = -1f, line = 24) }
            Column(sides) { Fact(stringResource(R.string.opening_balance), Money.amount(m.opening)) }
            Row(Modifier.fillMaxWidth().clickable(online, role = Role.Button) { onSaved(m.month) }.heightIn(48.dp).then(sides), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Beside({ Words(Money.amount(m.saved), 15, 600, line = 20) }, Modifier.weight(1f), middle = true) { Words(stringResource(if (m.savedCustom) R.string.saved_only_then else R.string.saved), 15, 500, line = 20) }
                Sign(Icons.edit, 18, shades.sub)
            }
            if (m.contributions.isNotEmpty()) Column(sides) { m.contributions.forEach { Fact(it.name, "+${Money.amount(it.amount)}", if (it.overdue) stringResource(R.string.overdue_expected, it.expectedMonth?.let { month -> days.short(month) }.orEmpty()) else "") } }
            m.purchases.forEach { row(it, false) }
            Column(sides) { Fact(stringResource(R.string.closing_balance), Money.amount(m.closing), strong = true) }
        }
    }
}

/** What is saved in one month, when it isn't the usual amount. */
@Composable
private fun SavedThen(m: WeddingMonth, usual: BigDecimal, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val saved = stringResource(R.string.saved)
    val name = m.month?.let { days.short(it) }.orEmpty()
    fun save(amount: BigDecimal?) = doing.go({ wallet.change("PUT", "${Paths.MARRIAGE}/savings/${m.month}", body("amount" to amount)) }) { voice.say(saved); onClose() }
    AmountSheet(stringResource(R.string.saved_in, name), stringResource(R.string.only_that_month, Money.egp(usual)), rememberSum(m.saved, Accepts(min = BigDecimal.ZERO)), stringResource(R.string.save), doing, onClose, extras = {
        if (m.savedCustom) { QuietButton(stringResource(R.string.usual_again), { save(null) }, Modifier.fillMaxWidth(), Icons.undo, enabled = !doing.busy, high = 46.dp); Gap(12) }
    }) { save(it) }
}

// What can be done with a thing of the checklist.
private const val BUY = "buy"
private const val BACK = "back"
private const val WHEN = "when"
private const val DELETE = "delete"

/** One thing of the checklist, and what can be done with it. [first]: what was pressed already. */
@Composable
private fun OpenItem(item: Marriage.Item, plan: Marriage, first: String, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val (doing, undoing) = rememberDoing() to rememberDoing()
    val path = "${Paths.MARRIAGE}/purchases/${item.id}"
    var step by rememberSaveable { mutableStateOf(first) }
    when (step) {
        BUY -> return AmountSheet(stringResource(R.string.bought_name, item.name), stringResource(R.string.price_paid), rememberSum(item.estimate.some(), Accepts(min = BigDecimal.ZERO)), stringResource(R.string.mark_bought), doing, onClose) { paid ->
            doing.go({ wallet.change("POST", "$path/purchase", body("actual" to paid)) }) {
                voice.say(res.getString(R.string.marked_bought), res.getString(R.string.undo)) { undoing.go({ wallet.change("POST", "$path/unpurchase"); voice.say(res.getString(R.string.undone)) }) }
                onClose()
            }
        }
        BACK -> return Sure(stringResource(R.string.not_bought_ask, item.name), stringResource(R.string.not_bought_text), stringResource(R.string.mark_not_bought), doing, onClose, stringResource(R.string.not_now)) { doing.go({ wallet.change("POST", "$path/unpurchase") }) { onClose() } }
        WHEN -> return plan.now(wallet).let { now ->
            MonthSheet(stringResource(R.string.buy_in), item.plannedMonth, now, plan.last ?: now.plusMonths(11), onClose, stringResource(R.string.not_scheduled), doing) { month -> doing.go({ wallet.change("PUT", path, body("planned_month" to (month?.toString() ?: ""))) }) { voice.say(res.getString(R.string.saved)); onClose() } }
        }
        DELETE -> return Sure(stringResource(R.string.delete_name, item.name), stringResource(R.string.delete_to_buy_text), stringResource(R.string.delete), doing, onClose) { doing.go({ wallet.change("DELETE", path) }) { voice.say(res.getString(R.string.deleted)); onClose() } }
    }
    Sheet(onClose, item.name, listOf(item.category, item.room).filter { it.isNotEmpty() }.joinToString(", ")) {
        Words(if (item.bought || item.cost.signum() > 0) Money.egp(item.cost) else stringResource(R.string.no_price), 20, 800, tight = -1f, line = 27)
        Words(stringResource(if (item.bought) R.string.price_paid else R.string.estimated_price) + if (item.bought) "" else ", " + (item.plannedMonth?.let { days.short(it) } ?: stringResource(R.string.not_scheduled).replaceFirstChar(Char::lowercase)), 14, 500, shades.sub, line = 20)
        Gap(14)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        @Composable fun act(name: Int, icon: ImageVector, onClick: () -> Unit) = QuietButton(stringResource(name), onClick, Modifier.fillMaxWidth().padding(bottom = 8.dp), icon, enabled = online, high = 54.dp)
        if (item.bought) act(R.string.mark_not_bought, Icons.undo) { step = BACK }
        else {
            MainButton(stringResource(R.string.bought_it), { step = BUY }, enabled = online)
            Gap(8)
            act(R.string.when_to_buy, Icons.clock) { step = WHEN }
        }
        act(R.string.edit, Icons.edit) { onClose(); go(Place.ToBuy(item.id)) }
        act(R.string.delete, Icons.trash) { step = DELETE }
    }
}

/** Adds something to the checklist, or changes the thing with [id]. */
@Composable
fun ToBuyForm(id: Int?, onBack: () -> Unit) {
    val shown = known<Marriage>(Paths.MARRIAGE)
    val plan = shown.value
    val item = plan?.purchases?.find { it.id == id }
    if (plan == null || id != null && item == null) Page(stringResource(if (id == null) R.string.add_item else R.string.edit_item), onBack) { Nothing(shown) } else Filling(item, plan, onBack)
}

@Composable
private fun Filling(item: Marriage.Item?, plan: Marriage, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val name = rememberTextFieldState(item?.name.orEmpty())
    val category = rememberTextFieldState(item?.category.orEmpty())
    val room = rememberTextFieldState(item?.room.orEmpty())
    var estimate by rememberSaveable { mutableStateOf(item?.estimate?.some()) }
    var paid by rememberSaveable { mutableStateOf(item?.actual) }
    var month by rememberSaveable { mutableStateOf(item?.plannedMonth) }
    var asked by rememberSaveable { mutableStateOf("") }
    val bought = item?.bought == true
    fun TextFieldState.said() = text.toString().trim()
    val changed = name.said() != item?.name.orEmpty() || category.said() != item?.category.orEmpty() || room.said() != item?.room.orEmpty() || estimate != item?.estimate?.some() || month != item?.plannedMonth || paid != item?.actual
    Page(stringResource(if (item == null) R.string.add_item else R.string.edit_item), leaving(changed, onBack), Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            val fields = body("name" to name.said(), "category" to category.said(), "room" to room.said(), "estimate" to (estimate ?: BigDecimal.ZERO), "planned_month" to (month?.toString() ?: ""))
            doing.go({ if (item == null) wallet.change("POST", "${Paths.MARRIAGE}/purchases", fields) else wallet.change("PUT", "${Paths.MARRIAGE}/purchases/${item.id}", JsonObject(fields + if (bought) body("actual" to paid) else emptyMap())) }) {
                voice.say(res.getString(if (item == null) R.string.item_added else R.string.saved)); onBack()
            }
        }, enabled = online && name.said().isNotEmpty() && category.said().isNotEmpty() && (!bought || paid != null), busy = doing.busy)
        Gap(12)
    }) {
        val words = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)
        Field(name, stringResource(R.string.what_is_it), keyboard = words, limit = 80, hint = stringResource(R.string.fridge))
        Gap(8)
        Known(category, stringResource(R.string.category), stringResource(R.string.furniture), plan.categories, words)
        Known(room, stringResource(R.string.room_optional), stringResource(R.string.kitchen), plan.rooms, words.copy(imeAction = ImeAction.Done))
        Two({ Pick(stringResource(R.string.estimated_price), estimate?.let(Money::amount).orEmpty(), { asked = "estimate" }, it, "0.00") }, { Pick(stringResource(R.string.buy_in), month?.let { m -> days.short(m) }.orEmpty(), { asked = "month" }, it, stringResource(R.string.not_scheduled)) })
        if (bought) Pick(stringResource(R.string.price_paid), paid?.let(Money::amount).orEmpty(), { asked = "paid" }, hint = "0.00")
        Gap(16)
    }
    val close = { asked = "" }
    val now = plan.now(wallet)
    when (asked) {
        "estimate" -> AskNumber(stringResource(R.string.estimated_price), estimate, close) { estimate = it.some() }
        "paid" -> AskNumber(stringResource(R.string.price_paid), paid, close) { paid = it }
        "month" -> MonthSheet(stringResource(R.string.buy_in), month, now, plan.last ?: now.plusMonths(11), close, stringResource(R.string.not_scheduled)) { month = it }
    }
}

/** A field with the words that were used before under it. */
@Composable
private fun Known(text: TextFieldState, label: String, hint: String, known: List<String>, keyboard: KeyboardOptions) {
    Field(text, label, keyboard = keyboard, limit = 80, hint = hint)
    Gap(8)
    if (known.isNotEmpty()) { Strip(known.map { it to it }, text.text.toString().trim()) { text.setTextAndPlaceCursorAtEnd(it) }; Gap(12) }
}

/** Adds what somebody is going to give, or changes the contribution with [id]. */
@Composable
fun GiftForm(id: Int?, onBack: () -> Unit) {
    val shown = known<Marriage>(Paths.MARRIAGE)
    val plan = shown.value
    val gift = plan?.contributions?.find { it.id == id }
    if (plan == null || id != null && gift == null) Page(stringResource(if (id == null) R.string.add_contribution else R.string.edit_contribution), onBack) { Nothing(shown) } else Giving(gift, plan, onBack)
}

@Composable
private fun Giving(gift: Marriage.Gift?, plan: Marriage, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val (doing, deleting) = rememberDoing() to rememberDoing()
    val from = rememberTextFieldState(gift?.name.orEmpty())
    var amount by rememberSaveable { mutableStateOf(gift?.amount) }
    var month by rememberSaveable { mutableStateOf(if (gift != null) gift.expectedMonth else plan.settings.target) }
    var asked by rememberSaveable { mutableStateOf("") }
    val name = from.text.toString().trim()
    val changed = name != gift?.name.orEmpty() || amount != gift?.amount || gift != null && month != gift.expectedMonth
    Page(stringResource(if (gift == null) R.string.add_contribution else R.string.edit_contribution), leaving(changed, onBack), Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            val fields = body("name" to name, "amount" to amount, "expected_month" to month)
            doing.go({ if (gift == null) wallet.change("POST", "${Paths.MARRIAGE}/contributions", fields) else wallet.change("PUT", "${Paths.MARRIAGE}/contributions/${gift.id}", fields) }) { voice.say(res.getString(R.string.contribution_saved)); onBack() }
        }, enabled = online && name.isNotEmpty() && amount != null && month != null, busy = doing.busy)
        if (gift != null) { Gap(8); QuietButton(stringResource(R.string.delete), { asked = "delete" }, Modifier.fillMaxWidth(), Icons.trash, enabled = online) }
        Gap(12)
    }) {
        Field(from, stringResource(R.string.gift_from), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), limit = 80, hint = stringResource(R.string.parents))
        Gap(8)
        Two({ Pick(stringResource(R.string.amount), amount?.let(Money::amount).orEmpty(), { asked = "amount" }, it, "0.00") }, { Pick(stringResource(R.string.expected_in), month?.let { m -> days.short(m) }.orEmpty(), { asked = "month" }, it, stringResource(R.string.which_month)) })
        Gap(16)
    }
    val close = { asked = ""; deleting.problem = null }
    val now = plan.now(wallet)
    when (asked) {
        "amount" -> AskNumber(stringResource(R.string.amount), amount, close, Accepts(min = BigDecimal("0.01"))) { amount = it }
        "month" -> MonthSheet(stringResource(R.string.expected_in), month, minOf(now, gift?.expectedMonth ?: now), YearMonth.of(now.year + 20, 12), close) { month = it }
        "delete" -> if (gift != null) Sure(stringResource(R.string.delete_name, gift.name), stringResource(R.string.delete_gift_text), stringResource(R.string.delete), deleting, close) {
            deleting.go({ wallet.change("DELETE", "${Paths.MARRIAGE}/contributions/${gift.id}") }) { voice.say(res.getString(R.string.deleted)); onBack() }
        }
    }
}

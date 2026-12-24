package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Emergency
import com.alphaassets.core.Goal
import com.alphaassets.core.Goals
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Sum
import com.alphaassets.core.body
import com.alphaassets.core.offers
import com.alphaassets.core.room
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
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
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.LocalDate

/** The four kinds, in the web page's order: what one of them is called, and several of them. */
private val TYPES = listOf(Triple(Goal.GOAL, R.string.a_goal, R.string.goals), Triple(Goal.TREAT, R.string.a_treat, R.string.treats), Triple(Goal.NEEDED, R.string.a_needed, R.string.needed), Triple(Goal.EMERGENCY, R.string.emergency_fund, R.string.emergency))
private fun picture(type: String): ImageVector = when (type) { Goal.TREAT -> Icons.category("Gifts & Occasions"); Goal.NEEDED -> Icons.category("Groceries"); Goal.EMERGENCY -> Icons.shield; else -> Icons.goal }
@Composable private fun typeName(type: String) = stringResource((TYPES.find { it.first == type } ?: TYPES[0]).second)

/** What the person saves for: how much of the savings has a purpose already, and how far each goal is. */
@Composable
fun GoalsPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Goals>(Paths.GOALS)
    var type by rememberSaveable { mutableStateOf("") }
    var folded by rememberSaveable { mutableStateOf(true) }
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val g = shown.value
    ListPage(stringResource(R.string.goals), shown, listOf(Paths.GOALS), onBack, { Plus(stringResource(R.string.add_a_goal)) { go(Place.GoalForm()) } }) {
        if (g == null) return@ListPage
        val (done, now) = g.goals.partition { it.done }
        val there = TYPES.filter { (key) -> now.any { it.type == key } }
        val some = now.filter { type.isEmpty() || there.none { (key) -> key == type } || it.type == type }
        item("card") {
            BigCard(stringResource(R.string.not_set_aside), Icons.category("Savings"), g.free.max(BigDecimal.ZERO), stringResource(R.string.savings_and_aside, Money.amount(g.savings), Money.amount(g.setAside)),
                listOf(Act(stringResource(R.string.new_balance)) { saving = true }), if (g.savings.signum() > 0) g.setAside.toFloat() / g.savings.toFloat() else null)
        }
        item("label") { Words(stringResource(R.string.aside_is_a_label), 14, 500, shades.sub, Modifier.padding(4.dp, 2.dp, 4.dp, 6.dp), line = 20) }
        if (g.free.signum() < 0) item("short") { Notice(stringResource(R.string.savings_short, Money.egp(g.free.negate())), Icons.info, null) }
        if (now.isEmpty() && done.isEmpty()) item("none") { Empty(stringResource(R.string.no_goals), stringResource(R.string.add_a_goal), { go(Place.GoalForm()) }) }
        if (there.size > 1) item("types") { Strip(listOf("" to stringResource(R.string.all)) + there.map { (key, _, several) -> key to stringResource(several) }, type.takeIf { t -> there.any { it.first == t } }.orEmpty()) { type = it } }
        items(some, key = { it.id }) { goal -> OneGoal(goal, g.today ?: LocalWallet.current.today(), Modifier.animateItem()) { open = goal.id } }
        if (g.emergency.enough || now.none { it.type == Goal.EMERGENCY }) item("emergency") { Aid(g.emergency, now.none { it.type == Goal.EMERGENCY }) }
        if (done.isNotEmpty()) item("done") {
            Fold(!folded, { folded = !folded }, Modifier.padding(top = 6.dp), { CategoryMark("", done = true) }, stringResource(R.string.done), "", "${done.size}") {
                done.forEach { goal -> Item(goal.name, bought(goal), onClick = { open = goal.id }) }
            }
        }
    }
    if (saving && g != null) SavingsBalance(g.savings) { saving = false }
    g?.goals?.find { it.id == open }?.let { OpenGoal(it, g) { open = null } }
}

/** "Treat, bought 25 Dec for EGP 6,800.00" */
@Composable
private fun bought(goal: Goal): String {
    val name = typeName(goal.type)
    val b = goal.bought ?: return if (goal.target.signum() > 0) "$name, ${Money.egp(goal.target)}" else name
    return stringResource(R.string.type_bought, name, b.day?.let { days.short(it, LocalWallet.current.today()) } ?: "–", Money.egp(b.amount))
}

/** What to do next for this goal, in the web page's own sentences. */
@Composable
private fun advice(goal: Goal, today: LocalDate): String {
    val left = Money.egp(goal.left ?: BigDecimal.ZERO)
    val (day, monthly) = goal.plannedDate to goal.monthly
    return when {
        goal.state == Goal.READY -> stringResource(if (goal.type == Goal.EMERGENCY) R.string.fully_covered else R.string.money_is_there)
        goal.target.signum() <= 0 -> stringResource(R.string.add_a_cost)
        day == null -> stringResource(R.string.to_go_add_date, left)
        day <= today -> stringResource(R.string.to_go_date_passed, left)
        monthly == null -> ""
        else -> (goal.monthsLeft ?: 1).let { pluralStringResource(R.plurals.gets_you_there, it, Money.egp(monthly), it) }
    }
}

@Composable
private fun state(goal: Goal): String = when (goal.state) { Goal.READY -> stringResource(R.string.ready); Goal.ON_TRACK -> stringResource(R.string.on_track); Goal.BEHIND -> stringResource(R.string.behind); else -> "" }

/** "Treat, 4 Mar 2027, high priority" */
@Composable
private fun about(goal: Goal): String =
    listOfNotNull(typeName(goal.type).takeIf { it != goal.name }, goal.plannedDate?.let { days.short(it, LocalWallet.current.today()) }, if (goal.priority == 1) stringResource(R.string.high_priority) else null).joinToString(", ").replaceFirstChar(Char::uppercase)

@Composable
private fun OneGoal(goal: Goal, today: LocalDate, modifier: Modifier, onOpen: () -> Unit) = Panel(modifier.fillMaxWidth(), PaddingValues(14.dp, 12.dp), onOpen) {
    val state = state(goal)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Sign(picture(goal.type), 24, shades.word)
        Beside({ if (state.isNotEmpty()) Words(state, 13, 700, shades.word, line = 18, lines = 1) }, Modifier.weight(1f), middle = true) {
            Column { Words(goal.name, 16, 700, line = 22, lines = 3); about(goal).let { if (it.isNotEmpty()) Words(it, 13, 500, shades.sub, line = 18) } }
        }
    }
    Gap(8)
    if (goal.target.signum() > 0) { Progress(goal.saved.toFloat() / goal.target.toFloat()); Gap(6) }
    Beside({ if (goal.target.signum() > 0) Words(stringResource(R.string.of_amount, Money.amount(goal.target)), 14, 600, shades.sub, line = 19) }, Modifier.fillMaxWidth()) { Words(stringResource(R.string.set_aside, Money.amount(goal.saved)), 14, 700, line = 19) }
    val advice = advice(goal, today)
    if (advice.isNotEmpty()) Words(advice, 14, 500, line = 20, modifier = Modifier.padding(top = 4.dp))
    if (goal.note.isNotEmpty()) Words(goal.note, 13, 500, shades.sub, Modifier.padding(top = 2.dp), line = 18, lines = 4)
}

/** Three months of what the person's needs cost, and a goal for it when there is none yet. */
@Composable
private fun Aid(e: Emergency, start: Boolean) = Panel(Modifier.fillMaxWidth().padding(top = 6.dp)) {
    val go = LocalGo.current
    Words(stringResource(R.string.emergency_fund), 16, 800, line = 22)
    val amount = e.amount
    if (e.enough && amount != null) {
        Words(stringResource(R.string.needs_cost, Money.egp(e.monthlyNeeds ?: BigDecimal.ZERO), e.months, Money.egp(amount)), 15, 500, line = 21)
        val open = e.monthlyUnsorted?.takeIf { it.signum() > 0 }
        if (open != null) Words(stringResource(R.string.unsorted_too, Money.egp(open)), 14, 500, shades.sub, Modifier.padding(top = 4.dp), line = 20)
        if (open != null || start) Gap(10)
        if (start) QuietButton(stringResource(R.string.start_it), { go(Place.GoalForm(emergency = true)) }, Modifier.fillMaxWidth(), Icons.plus, fill = shades.up)
        if (open != null && start) Gap(8)
        if (open != null) QuietButton(stringResource(R.string.sort_it), { go(Place.Spending(need = "unsorted")) }, Modifier.fillMaxWidth(), fill = shades.up)
    } else {
        Words(stringResource(if (e.reason == "months") R.string.no_data_yet else R.string.not_sorted_enough), 15, 500, shades.sub, line = 21)
        Gap(10)
        QuietButton(stringResource(R.string.see_spending), { go(Place.Spending()) }, Modifier.fillMaxWidth(), fill = shades.up)
    }
}

private const val ASIDE = "aside"
private const val DELETE = "delete"
private const val BACK = "back"

/** One goal, and what can be done with it. */
@Composable
private fun OpenGoal(goal: Goal, all: Goals, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var step by rememberSaveable { mutableStateOf("") }
    when (step) {
        ASIDE -> return SetAside(goal, all, onClose)
        DELETE -> return Sure(stringResource(R.string.delete_name, goal.name), stringResource(if (goal.bought != null) R.string.spent_stays else if (goal.saved.signum() > 0) R.string.aside_stays else R.string.no_way_back), stringResource(R.string.delete), doing, onClose) {
            doing.go({ wallet.change("DELETE", "${Paths.GOALS}/${goal.id}") }) { voice.say(res.getString(R.string.deleted)); onClose() }
        }
        BACK -> return Sure(stringResource(R.string.put_back_ask, goal.name), if (goal.bought != null) stringResource(R.string.put_back_text) else "", stringResource(R.string.put_it_back), doing, onClose, stringResource(R.string.not_now)) {
            doing.go({ wallet.change("POST", "${Paths.GOALS}/${goal.id}/unbuy") }) { voice.say(it.json.word("note").ifEmpty { res.getString(R.string.back_on_list) }); onClose() }
        }
    }
    Sheet(onClose, goal.name, if (goal.done) bought(goal) else about(goal)) {
        if (goal.note.isNotEmpty()) { Words(goal.note, 15, 500, line = 21); Gap(12) }
        if (!goal.done) {
            Words(stringResource(R.string.set_aside, Money.egp(goal.saved)), 18, 800, tight = -1f, line = 25)
            Words(advice(goal, all.today ?: wallet.today()), 14, 500, shades.sub, line = 20)
            Gap(12)
        }
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        @Composable fun act(name: Int, icon: ImageVector, onClick: () -> Unit) = QuietButton(stringResource(name), onClick, Modifier.fillMaxWidth().padding(bottom = 8.dp), icon, enabled = online, high = 54.dp)
        if (goal.done) act(R.string.not_done_yet, Icons.undo) { step = BACK }
        else {
            val nothing = all.room(goal).signum() == 0 && goal.saved.signum() == 0
            MainButton(stringResource(R.string.set_money_aside), { step = ASIDE }, enabled = online && !nothing)
            if (nothing) Words(stringResource(if (all.savings.signum() > 0) R.string.all_set_aside else R.string.add_savings_first), 14, 600, shades.sub, Modifier.padding(4.dp, 6.dp, 4.dp, 0.dp), line = 20)
            Gap(8)
            if (goal.type != Goal.EMERGENCY) act(R.string.bought_it, Icons.check) { onClose(); go(Place.BuyGoal(goal.id)) }
            act(R.string.edit, Icons.edit) { onClose(); go(Place.GoalForm(goal.id)) }
        }
        act(R.string.delete, Icons.trash) { step = DELETE }
    }
}

/** How much of the savings is meant for this goal. */
@Composable
private fun SetAside(goal: Goal, all: Goals, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val saved = stringResource(R.string.saved)
    val room = all.room(goal)
    val most = room.max(goal.saved)
    val sum = rememberSum(goal.saved, Accepts(BigDecimal.ZERO, most))
    val value = sum.value.value
    val (month, whole) = all.offers(goal)
    val line = when {
        value == null || value.signum() < 0 -> ""
        value > most -> stringResource(R.string.savings_have, Money.egp(room))
        goal.target.signum() <= 0 -> ""
        goal.target > value -> stringResource(R.string.amount_to_go, Money.egp(goal.target - value))
        else -> stringResource(R.string.covers_it)
    }
    AmountSheet(stringResource(R.string.set_money_aside), stringResource(R.string.name_up_to, goal.name, Money.egp(room)), sum, stringResource(R.string.save), doing, onClose, line, small = month != null || whole != null, extras = {
        val offers = listOfNotNull(month?.let { it to stringResource(R.string.add_this_month, Money.amount(it)) }, whole?.let { it to stringResource(R.string.all_of_it, Money.amount(it)) })
        if (offers.isNotEmpty()) Choices("", offers, offers.find { (much) -> value?.compareTo(much) == 0 }?.first, row = true) { sum.value = Sum.of(it, sum.value.accepts) }
    }) { amount -> doing.go({ wallet.change("POST", "${Paths.GOALS}/${goal.id}/set-aside", body("amount" to amount)) }) { voice.say(saved); onClose() } }
}

/** Adds a goal, or changes the one with [id]. [emergency]: it starts as the fund the app worked out. */
@Composable
fun GoalForm(id: Int?, emergency: Boolean, onBack: () -> Unit) {
    val shown = known<Goals>(Paths.GOALS)
    val goal = shown.value?.goals?.find { it.id == id }
    val all = shown.value
    if (all == null || id != null && goal == null) Page(stringResource(if (id == null) R.string.add_a_goal else R.string.edit_goal), onBack) { Nothing(shown) }
    else Filling(goal, all.emergency.amount.takeIf { emergency }, emergency, onBack)
}

@Composable
private fun Filling(goal: Goal?, amount: BigDecimal?, emergency: Boolean, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val saved = stringResource(R.string.saved)
    val fund = stringResource(R.string.emergency_fund)
    val name = rememberTextFieldState(goal?.name ?: if (emergency) fund else "")
    val note = rememberTextFieldState(goal?.note.orEmpty())
    var type by rememberSaveable { mutableStateOf(goal?.type ?: if (emergency) Goal.EMERGENCY else Goal.GOAL) }
    var priority by rememberSaveable { mutableStateOf(goal?.priority ?: if (emergency) 1 else 2) }
    var cost by rememberSaveable { mutableStateOf((goal?.target ?: amount)?.takeIf { it.signum() > 0 }) }
    var day by rememberSaveable { mutableStateOf(goal?.plannedDate) }
    var asked by rememberSaveable { mutableStateOf("") }
    val what = name.text.toString().trim()
    val more = note.text.toString().trim()
    val changed = if (goal == null) what.isNotEmpty() && !emergency || cost != null && !emergency || day != null || more.isNotEmpty()
        else what != goal.name || type != goal.type || priority != goal.priority || (cost ?: BigDecimal.ZERO).compareTo(goal.target) != 0 || day != goal.plannedDate || more != goal.note
    val leave = leaving(changed, onBack)
    Page(stringResource(if (goal == null) R.string.add_a_goal else R.string.edit_goal), leave, Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            val fields = body("name" to what, "type" to type, "priority" to priority, "target" to (cost ?: BigDecimal.ZERO), "planned_date" to (day?.toString() ?: ""), "note" to more)
            doing.go({ if (goal == null) wallet.change("POST", Paths.GOALS, fields) else wallet.change("PUT", "${Paths.GOALS}/${goal.id}", fields) }) { voice.say(saved); onBack() }
        }, enabled = online && what.isNotEmpty(), busy = doing.busy)
        Gap(12)
    }) {
        Field(name, stringResource(R.string.name), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), limit = 80, hint = stringResource(R.string.goal_hint))
        Gap(14)
        Choices(stringResource(R.string.goal_type), TYPES.map { (key, one) -> key to stringResource(one) }, type) { type = it }
        Choices(stringResource(R.string.priority), listOf(1 to stringResource(R.string.high), 2 to stringResource(R.string.normal), 3 to stringResource(R.string.low)), priority) { priority = it }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Pick(stringResource(R.string.cost), cost?.let(Money::amount).orEmpty(), { asked = "cost" }, Modifier.weight(1f).fillMaxHeight(), stringResource(R.string.not_known))
            Pick(stringResource(R.string.planned_for), day?.let { days.short(it, wallet.today()) }.orEmpty(), { asked = "day" }, Modifier.weight(1f).fillMaxHeight(), stringResource(R.string.no_day))
        }
        Gap(8)
        Field(note, stringResource(R.string.note), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), lines = 2, limit = 500)
        Gap(16)
    }
    val close = { asked = "" }
    when (asked) {
        "cost" -> AskNumber(stringResource(R.string.cost), cost, close) { cost = it.takeIf { much -> much.signum() > 0 } }
        "day" -> DaySheet(day, close, later = true, onNone = { day = null }) { day = it }
    }
}

private const val SAVINGS = "savings"
private const val CARD = "card"
private const val CASH = "cash"

/** It was bought: what it cost, when, and what it was paid from. */
@Composable
fun BuyGoal(id: Int, onBack: () -> Unit) {
    val shown = known<Goals>(Paths.GOALS)
    val all = shown.value
    val goal = all?.goals?.find { it.id == id }
    if (goal == null) Page(stringResource(R.string.bought_it), onBack) { Nothing(shown) } else Buying(goal, all, onBack)
}

@Composable
private fun Buying(goal: Goal, all: Goals, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val work = rememberDoing()
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var amount by rememberSaveable { mutableStateOf(goal.target.takeIf { it.signum() > 0 }) }
    var day by rememberSaveable { mutableStateOf(wallet.today()) }
    /** Where the money came from: one of the three words, or a bank's number. Nothing is picked before the person says so. */
    var from by rememberSaveable { mutableStateOf("") }
    var off by rememberSaveable(from) { mutableStateOf(true) }
    var category by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    val bank = all.banks.find { it.id.toString() == from }
    val leave = leaving(from.isNotEmpty() || category.isNotEmpty() || day != wallet.today() || (amount ?: BigDecimal.ZERO).compareTo(goal.target) != 0, onBack)
    // The page is gone by then, so what the server says about it has to be said here.
    fun undo() = work.go({ voice.say(wallet.change("POST", "${Paths.GOALS}/${goal.id}/unbuy").json.word("note").ifEmpty { res.getString(R.string.back_on_list) }) })
    fun save() = doing.go({
        wallet.change("POST", "${Paths.GOALS}/${goal.id}/buy", body("amount" to amount, "day" to day, "paid_from" to if (bank != null) "bank" else from, "account_id" to bank?.id, "take_off" to (bank != null && off), "category" to category))
    }) { answer ->
        onBack()
        if (answer.json.word("recount_cash") == "true") voice.say(res.getString(R.string.enjoy_recount), res.getString(R.string.count_cash)) { go(Place.Count) }
        else voice.say(res.getString(R.string.enjoy_it), res.getString(R.string.undo), ::undo)
    }
    Page(stringResource(R.string.bought_name, goal.name), leave, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), ::save, enabled = online && amount != null && from.isNotEmpty(), busy = doing.busy)
        Gap(12)
    }) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Pick(stringResource(R.string.what_it_cost), amount?.let(Money::amount).orEmpty(), { asked = "amount" }, Modifier.weight(1f).fillMaxHeight(), "0.00")
            Pick(stringResource(R.string.day), dayName(day), { asked = "day" }, Modifier.weight(1f).fillMaxHeight())
        }
        Gap(14)
        val payers = listOfNotNull((SAVINGS to stringResource(R.string.savings_amount, Money.amount(all.savings))).takeIf { all.savings.signum() > 0 }) + all.banks.map { it.id.toString() to it.name } +
            listOf(CARD to stringResource(R.string.credit_card), CASH to stringResource(R.string.cash))
        Choices(stringResource(R.string.paid_from), payers, from) { from = it }
        if (from.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            if (bank != null) ToggleRow(stringResource(R.string.take_off_bank, bank.name, Money.egp(bank.balance)), off, { off = it })
            Words(stringResource(if (bank != null) R.string.untick_if_there else when (from) { SAVINGS -> R.string.savings_go_down; CARD -> R.string.charge_is_matched; else -> R.string.recount_cash }), 14, 500, shades.sub, line = 20)
            Gap(12)
        }
        Pick(stringResource(R.string.category), category, { asked = "category" }, hint = stringResource(R.string.work_it_out))
        Gap(16)
    }
    val close = { asked = "" }
    when (asked) {
        "amount" -> AskNumber(stringResource(R.string.what_it_cost), amount, close, Accepts(min = BigDecimal("0.01"))) { amount = it }
        "day" -> DaySheet(day, close) { day = it }
        "category" -> OneOf(stringResource(R.string.category), "", listOf("" to stringResource(R.string.work_it_out)) + all.categories.map { it.name to it.name }, category, close) { category = it }
    }
}

package com.alphaassets.wfa.screens

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Charge
import com.alphaassets.core.Charges
import com.alphaassets.core.Days
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Share
import com.alphaassets.core.Spending
import com.alphaassets.core.Spent
import com.alphaassets.core.Stretch
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.core.net
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.time.LocalDate
import java.time.YearMonth

/** What a category is called on the screen. What has none isn't sorted yet. */
@Composable
fun categoryName(name: String): String = if (name.isEmpty() || name == Spent.NO_CATEGORY) stringResource(R.string.not_sorted) else LocalResources.current.called(name)

/** 27 Nov to 26 Dec, or December when it is a month of the calendar. */
@Composable
private fun nameOf(month: Stretch): String {
    val today = LocalWallet.current.today()
    val (from, until) = (month.from ?: return "") to (month.until ?: return "")
    return if (month.whole) days.month(YearMonth.from(from), today) else stringResource(R.string.from_to, days.short(from, today), days.short(until, today))
}

/** Everything that was spent in a month: how much, on what, and every entry of it. [start]: a month of the calendar, as 2026-11; without it the person's own months, which can go from one paycheck to the next. [first]: only needs, only wants, or what isn't sorted. */
@Composable
fun SpendingPage(start: String, first: String, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val today = wallet.today()
    val now = YearMonth.from(today)
    var picked by rememberSaveable { mutableStateOf(start) }
    /** The first month there is something in, from whichever answer came last: turning to another month keeps the arrows. */
    var oldest by rememberSaveable { mutableStateOf("") }
    var need by rememberSaveable { mutableStateOf(first) }
    var category by rememberSaveable { mutableStateOf("") }
    var opened by rememberSaveable { mutableStateOf<Int?>(null) }
    var back by remember { mutableStateOf<Spent?>(null) }
    val (skipped, counts) = rememberSaveable { mutableStateOf(false) } to rememberSaveable { mutableStateOf(false) }
    val mine = start.isEmpty()
    val current = if (mine) known<Spending>(Paths.SPENDING_NOW) else null
    val months = current?.value?.mine?.months.orEmpty()
    /** Which of the person's months: the first is the one that runs. A month that isn't in the list any more, because the answer to how they are paid changed, falls back to it. */
    val at = months.indexOfFirst { it.from.toString() == picked }.coerceAtLeast(0)
    val month = if (mine) months.getOrNull(at)?.from?.let(YearMonth::from) ?: now else (Days.month(picked) ?: now).coerceAtMost(now)
    val open = if (mine) at == 0 else month == now
    val path = if (!mine) Paths.spending(month, now) else if (at == 0) Paths.SPENDING_NOW else Paths.spending(months[at])
    val shown = if (current != null && at == 0) current else known<Spending>(path)
    val s = shown.value
    LaunchedEffect(s) { s?.firstDay?.let { oldest = YearMonth.from(it).toString() } }
    val before = if (mine) months.getOrNull(at + 1)?.let { nameOf(it) } ?: days.month(month.minusMonths(1), today) else days.month(month.minusMonths(1), today)
    val unsent = unsent(Waiting.SPENDING).takeIf { open && need.isEmpty() && category.isEmpty() }.orEmpty()
    ListPage(stringResource(R.string.spending), shown, listOf(path), onBack, { Plus(stringResource(R.string.add_spending)) { go(Place.Add()) } }, head = {
        if (mine) Pager(months.getOrNull(at)?.let { nameOf(it) } ?: days.month(now, today), months.size > at + 1, at > 0, { picked = months[at + 1].from.toString() }, { picked = months[at - 1].from.toString() })
        else Pager(days.month(month, today), month > (Days.month(oldest) ?: month), month < now, { picked = month.minusMonths(1).toString() }, { picked = month.plusMonths(1).toString() })
    }) {
        if (s == null) return@ListPage
        val only = category.takeIf { it in s.byCategory }.orEmpty()
        val some = s.items.filter { (need.isEmpty() || it.need == need) && (only.isEmpty() || it.category == only) }
        if (s.pay?.ask == true) item("ask") { AskHowPaid(online) }
        item("total") {
            Panel(Modifier.fillMaxWidth()) {
                Words(stringResource(if (open) R.string.spent_so_far else R.string.spent), 14, 600, shades.sub, line = 19)
                Figure(s.total, 38, 22, tight = -3f)
                s.prevTotal?.takeIf { it.signum() > 0 }?.let { Words(stringResource(if (open) R.string.before_whole_month else R.string.before_month, before, Money.egp(it)), 14, 600, shades.sub, line = 19) }
                s.mine?.since?.let { since -> since.day?.let { Words(stringResource(R.string.since_paycheck, days.short(it, today), Money.egp(since.total)), 14, 600, line = 19) } }
            }
        }
        s.mine?.due?.let { due -> item("due") { Notice(stringResource(R.string.paycheck_due, days.short(due, today)), Icons.paycheck, { go(Place.Paycheck()) }, loud = false) } }
        if (s.byNeed.values.any { it.signum() > 0 }) item("needs") { Needs(listOf("need", "want", Spent.UNSORTED).mapNotNull { key -> s.byNeed[key]?.let { Share(key, it) } }) }
        if (s.byCategory.isNotEmpty()) item("categories") {
            LazyRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                items(s.byCategory.entries.sortedByDescending { it.value }, key = { it.key }) { (name, amount) ->
                    val (called, much) = categoryName(name) to Money.amount(amount)
                    Square(brief(name), name == only, { category = if (name == only) "" else name }, "$called, $much", much) { Sign(Icons.category(name), 26, it) }
                }
            }
        }
        if (s.items.isNotEmpty() || unsent.isNotEmpty()) item("title") {
            Beside({ if (need.isNotEmpty() || only.isNotEmpty()) Words(Money.amount(some.net()), 16, 800, line = 25, modifier = Modifier.padding(top = 16.dp, end = 14.dp)) }, Modifier.fillMaxWidth()) { Title(stringResource(R.string.everything_spent)) }
        }
        if (s.items.isNotEmpty()) item("filter") {
            Strip(listOf("" to stringResource(R.string.all), "need" to stringResource(R.string.needs), "want" to stringResource(R.string.wants), Spent.UNSORTED to stringResource(R.string.not_sorted)), need) { need = it }
        }
        items(unsent, key = { it.key }) { Unsaved(it, Modifier.animateItem()) }
        if (some.isEmpty() && unsent.isEmpty()) item("none") {
            if (s.items.isNotEmpty()) Words(stringResource(R.string.none_with_filter), 16, 500, shades.sub, Modifier.padding(4.dp, 8.dp), line = 23)
            else if (open) Empty(stringResource(R.string.nothing_spent_yet), stringResource(R.string.add_spending), { go(Place.Add()) })
            else Words(stringResource(R.string.nothing_spent), 16, 500, shades.sub, Modifier.padding(4.dp, 8.dp), line = 23)
        }
        var day: LocalDate? = null
        for (one in some) {
            val that = one.day
            if (that != null && that != day) { day = that; item("day $that") { Words(dayName(that), 14, 700, shades.sub, Modifier.padding(start = 4.dp, top = 8.dp)) } }
            item(one.id ?: one.refId) { OneSpent(one, Modifier.animateItem()) { opened = one.id } }
        }
        if (s.skipped.isNotEmpty()) item("skipped") {
            Fold(skipped.value, { skipped.value = !skipped.value }, Modifier.padding(top = 10.dp), null, stringResource(R.string.not_counted), "", "${s.skipped.size}") {
                s.skipped.forEach { one -> Item(one.label, listOf(categoryName(one.category), reason(one)).filter { it.isNotEmpty() }.joinToString(", "), plain(one), onClick = { back = one }) }
            }
        }
        item("counts") {
            Fold(counts.value, { counts.value = !counts.value }, Modifier.padding(top = if (s.skipped.isEmpty()) 10.dp else 0.dp), null, stringResource(R.string.what_counts), "", "") {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    Words(stringResource(R.string.what_counts_text), 14, 500, line = 20)
                    Words(stringResource(R.string.what_doesnt_text), 14, 500, shades.sub, Modifier.padding(top = 8.dp, bottom = 6.dp), line = 20)
                }
            }
        }
    }
    s?.items?.find { it.id == opened && opened != null }?.let { SpentSheet(it) { opened = null } }
    back?.let { one -> CountIt(one, online) { back = null } }
}

/** Asked once: whether the month should start with the paycheck. */
@Composable
private fun AskHowPaid(online: Boolean) = Panel(Modifier.fillMaxWidth()) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val doing = rememberDoing()
    Words(stringResource(R.string.ask_paid), 16, 700, line = 22)
    Words(stringResource(R.string.ask_paid_text), 14, 500, shades.sub, Modifier.padding(top = 2.dp, bottom = 10.dp), line = 20)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    Abreast {
        QuietButton(stringResource(R.string.not_now), { doing.go({ wallet.change("POST", "${Paths.PAYDAYS}/later") }) { } }, fill = shades.up, enabled = online && !doing.busy)
        QuietButton(stringResource(R.string.say_how), { go(Place.PayDays) }, fill = shades.accent, ink = shades.onAccent)
    }
}

private val NAMES = mapOf(
    "Housing & Rent" to R.string.category_housing, "Utility Bills" to R.string.category_utilities, "Phone & Internet" to R.string.category_phone,
    "Groceries" to R.string.category_groceries, "Household" to R.string.category_household, "Transport & Fuel" to R.string.category_transport,
    "Health" to R.string.category_health, "Education" to R.string.category_education, "Family & Kids" to R.string.category_family,
    "Personal Care" to R.string.category_personal, "Clothing" to R.string.category_clothing, "Eating Out & Fun" to R.string.category_eating_out,
    "Subscriptions" to R.string.category_subscriptions, "Gifts & Occasions" to R.string.category_gifts, "Fees & Obligations" to R.string.category_fees,
    "Savings" to R.string.category_savings, "Other" to R.string.category_other,
)

/** What the app's own categories are called in the person's language. One they made keeps the name they gave it. */
fun Resources.called(category: String): String = NAMES[category]?.let(::getString) ?: category

private val AND = Regex(" (& |y |e |و)")

/** Housing for Housing & Rent: next to its picture the first half of the app's own names is enough. */
@Composable
fun brief(category: String): String = categoryName(category).let { if (Icons.knows(category)) it.split(AND, 2)[0] else it }

/** 125.00, or +90.00 for money that came back. */
private fun plain(one: Spent): String = (if (one.refund) "+" else "") + Money.amount(one.amount)

@Composable
private fun reason(one: Spent): String = when (one.reason) { "opening" -> stringResource(R.string.owed_before); "user" -> stringResource(R.string.marked_not_spending); else -> "" }

/** Where an entry was recorded, as part of a sentence. */
@Composable
private fun source(name: String): String = when (name) {
    "card" -> stringResource(R.string.by_card); "sms" -> stringResource(R.string.by_message); "budget" -> stringResource(R.string.by_budget); "cash" -> stringResource(R.string.by_cash)
    "manual" -> stringResource(R.string.by_you); "loan" -> stringResource(R.string.by_loan); else -> ""
}

/** One entry of a list. */
@Composable
private fun OneSpent(one: Spent, modifier: Modifier, onOpen: () -> Unit) {
    val sub = listOf(categoryName(one.category), one.account.ifEmpty { source(one.source) }, if (one.covers.any { it.source == "budget" }) stringResource(R.string.budget_item) else "").filter { it.isNotEmpty() }.joinToString(", ")
    Item(one.label, sub, plain(one), modifier, onOpen) { Sign(Icons.category(one.category), 22, shades.word) }
}

private const val SAME = "same"
private const val GONE = "gone"

/** One entry: what it counts as, and whether it counts at all. */
@Composable
fun SpentSheet(entry: Spent, onClose: () -> Unit) {
    val id = entry.id ?: return
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val categories = known<Spending>(Paths.SPENDING).value?.categories.orEmpty()
    val was = entry.category.takeIf { it != Spent.NO_CATEGORY }.orEmpty()
    var step by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(was) }
    var always by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val note = rememberTextFieldState(entry.note)
    val words = note.text.toString().trim()
    when (step) { SAME -> return WhichCharge(id, onClose); GONE -> return DeleteSpent(entry, onClose) }
    fun save() = doing.go({ wallet.change("PUT", "${Paths.SPENDING}/$id", body("category" to category, "always" to (always && category.isNotEmpty()), "note" to words)) }) { answer ->
        val also = answer.json.word("also").toIntOrNull() ?: 0
        voice.say(if (also > 0) res.getQuantityString(R.plurals.saved_and_more, also, also) else res.getString(R.string.saved)); onClose()
    }
    val much = Money.egp(entry.amount)
    val facts = listOf(if (entry.refund) stringResource(R.string.refund_of, much) else much, entry.day?.let(days::weekday).orEmpty(), if (entry.source == "card" && entry.account.isNotEmpty()) "" else source(entry.source), entry.account).filter { it.isNotEmpty() }.joinToString(", ")
    Sheet(onClose, entry.label, facts, foot = {
        Refusal(doing)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(vertical = 6.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), ::save, enabled = online && (category != was || always || words != entry.note), busy = doing.busy)
    }, stays = true) {
        for (cover in entry.covers) Panel(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Words(stringResource(R.string.also_pays, cover.label, source(cover.source)), 15, 600, line = 21)
            Gap(8)
            QuietButton(stringResource(R.string.count_both), { doing.go({ wallet.change("POST", "${Paths.SPENDING}/separate", body("kind" to cover.kind, "ref" to cover.ref)) }) { voice.say(res.getString(R.string.both_count)); onClose() } },
                Modifier.fillMaxWidth(), fill = shades.up, enabled = online && !doing.busy)
        }
        Pick(stringResource(R.string.category), if (category.isEmpty()) "" else categoryName(category), { picking = true }, hint = stringResource(R.string.not_sorted))
        if (entry.canLearn && category.isNotEmpty()) Column(Modifier.padding(horizontal = 4.dp)) { ToggleRow(stringResource(R.string.always_use, entry.merchant.ifEmpty { entry.label }), always, { always = it }) }
        Gap(8)
        Field(note, stringResource(R.string.note), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), lines = 2, limit = 500)
        Gap(12)
        @Composable fun act(name: Int, icon: ImageVector, onClick: () -> Unit) = QuietButton(stringResource(name), onClick, Modifier.fillMaxWidth().padding(bottom = 8.dp), icon, enabled = online && !doing.busy)
        if (!entry.refund && !entry.charge) act(R.string.same_as_charge, Icons.wallet) { step = SAME }
        act(R.string.not_spending, Icons.close) {
            doing.go({ wallet.change("POST", "${Paths.SPENDING}/$id/skip") }) {
                voice.say(res.getString(R.string.moved_out), res.getString(R.string.undo)) { doing.go({ wallet.change("POST", "${Paths.SPENDING}/restore", body("kind" to entry.refKind, "ref" to entry.refId)); voice.say(res.getString(R.string.counted_again)) }) }
                onClose()
            }
        }
        if (entry.byHand) act(R.string.delete, Icons.trash) { step = GONE }
    }
    if (picking) OneOf(stringResource(R.string.category), "", listOf("" to stringResource(R.string.not_sorted)) + categories.map { it.name to res.called(it.name) }, category, { picking = false }) { category = it }
}

/** The same money was recorded twice: by the person or the budget, and by the card or the bank. */
@Composable
private fun WhichCharge(id: Int, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val done = stringResource(R.string.counts_once)
    var charges by remember { mutableStateOf<List<Charge>?>(null) }
    LaunchedEffect(id) { doing.go({ wallet.ask(Paths.charges(id)).read<Charges>() }) { charges = it.charges } }
    Sheet(onClose, stringResource(R.string.which_charge), stringResource(R.string.which_charge_text)) {
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        val all = charges
        if (all == null) { if (doing.problem == null) Words(stringResource(R.string.loading), 16, 500, shades.sub, line = 23) }
        else if (all.isEmpty()) Words(stringResource(R.string.no_charge_near), 16, 500, shades.sub, line = 23)
        else all.forEach { one ->
            Item(one.label.ifEmpty { stringResource(R.string.a_charge) }, one.day?.let { dayName(it) }.orEmpty(), Money.amount(one.amount), Modifier.padding(bottom = 6.dp), { doing.go({ wallet.change("POST", "${Paths.SPENDING}/$id/same-as", body("id" to one.id)) }) { voice.say(done); onClose() } })
        }
    }
}

/** An entry the person added themselves. What it took off a bank's balance goes back with it, unless that balance was checked since. */
@Composable
private fun DeleteSpent(entry: Spent, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val done = stringResource(R.string.deleted)
    val back = entry.bankMoved && entry.putBack
    Sure(if (back) stringResource(R.string.put_amount_back, Money.egp(entry.amount), entry.account) else stringResource(R.string.delete_entry),
        if (back) stringResource(R.string.came_off_balance) else if (entry.bankMoved) stringResource(R.string.balance_checked_since, entry.account) else "",
        stringResource(if (back) R.string.put_back_and_delete else R.string.delete), doing, onClose) {
        doing.go({ wallet.change("DELETE", "${Paths.SPENDING}/${entry.id}", body("put_back" to back)) }) { voice.say(done); onClose() }
    }
}

/** Something that was left out counts again. */
@Composable
private fun CountIt(one: Spent, online: Boolean, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val done = stringResource(R.string.counted_again)
    Sheet(onClose, stringResource(R.string.count_it_ask), "${one.label}, ${Money.egp(one.amount)}") {
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.count_it), { doing.go({ wallet.change("POST", "${Paths.SPENDING}/restore", body("kind" to one.refKind, "ref" to one.refId)) }) { voice.say(done); onClose() } }, enabled = online, busy = doing.busy)
        Gap(8)
        QuietButton(stringResource(R.string.not_now), onClose, Modifier.fillMaxWidth())
    }
}

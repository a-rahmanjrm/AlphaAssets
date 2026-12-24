package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Alert
import com.alphaassets.core.Alerts
import com.alphaassets.core.CanBuy
import com.alphaassets.core.Days
import com.alphaassets.core.Failure
import com.alphaassets.core.Guard
import com.alphaassets.core.Idea
import com.alphaassets.core.Limit
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Reply
import com.alphaassets.core.Wait
import com.alphaassets.core.body
import com.alphaassets.core.warnsFrom
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// The parts of the page, by the names the web page has for them in its addresses.
private const val NOW = "now"
private const val BUY = "buy"
private const val LIMITS = "limits"
private const val HISTORY = "history"
private val TABS = listOf(NOW to R.string.now, BUY to R.string.can_i_buy, LIMITS to R.string.limits, HISTORY to R.string.history)

/** What the server noticed, whether something can be bought, and what the person wants to hear about. */
@Composable
fun AlertsPage(first: String, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val shown = known<Alerts>(Paths.ALERTS)
    val a = shown.value
    var tab by rememberSaveable { mutableStateOf(first.takeIf { name -> TABS.any { it.first == name } } ?: NOW) }
    val doing = rememberDoing()
    val flips = rememberFlips(a)
    val buying = rememberBuying()
    var later by rememberSaveable { mutableStateOf<Int?>(null) }
    var early by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(shown.at) { if (shown.failure == null) shown.value?.let { wallet.unread(it.alerts.count { one -> !one.read }) } }
    ListPage(stringResource(R.string.alerts), shown, listOf(Paths.ALERTS), onBack, { if (tab == LIMITS && a != null) Plus(stringResource(R.string.add_a_limit)) { go(Place.LimitForm()) } },
        head = { Strip(TABS.map { (key, name) -> key to stringResource(name) }, tab) { tab = it } }) {
        if (a == null) return@ListPage
        if (doing.problem != null) item("refusal") { Refusal(doing) }
        if (!online && tab != HISTORY) item("offline") { Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(horizontal = 4.dp)) }
        when (tab) {
            NOW -> now(a, online, { what -> doing.go(what) }, { doing.problem = null; later = it }) { tab = it }
            BUY -> buy(a, buying, online)
            LIMITS -> limits(a, flips, online, { what -> doing.go(what) }) { early = true }
            else -> history(a)
        }
    }
    later?.let { id ->
        Sheet({ later = null }, stringResource(R.string.remind_later), stringResource(R.string.remind_later_text)) {
            Refusal(doing, Modifier.padding(bottom = 10.dp))
            for ((days, name) in listOf(1 to R.string.tomorrow, 3 to R.string.in_three_days, 7 to R.string.in_a_week))
                QuietButton(stringResource(name), { doing.go({ wallet.change("POST", "${Paths.ALERTS}/$id/snooze", body("days" to days)) }) { voice.say(res.getString(R.string.will_remind)); later = null } }, Modifier.fillMaxWidth().padding(bottom = 8.dp), enabled = online && !doing.busy, high = 54.dp)
        }
    }
    if (early && a != null) OneOf(stringResource(R.string.bills_this_early), "", (1..14).map { it to pluralStringResource(R.plurals.days_count, it, it) }, a.dueDays ?: 0, { early = false }) { days ->
        doing.go({ wallet.change("POST", "${Paths.ALERTS}/prefs", body("due_days" to days)) })
    }
}

/** Switches that move under the finger. Each goes back when the server says no. */
private class Flips(private val moved: Map<String, Boolean>, private val set: (String, Boolean, suspend () -> Unit) -> Unit) {
    fun on(key: String, now: Boolean) = moved[key] ?: now
    fun turn(key: String, to: Boolean, what: suspend () -> Unit) = set(key, to, what)
}

@Composable
private fun rememberFlips(from: Any?): Flips {
    val (work, voice, res) = Triple(LocalWork.current, LocalVoice.current, LocalResources.current)
    var moved by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    LaunchedEffect(from) { moved = emptyMap() }
    return Flips(moved) { key, to, what ->
        moved = moved + (key to to)
        work.launch(Dispatchers.Main.immediate) { try { what() } catch (e: Failure) { moved = moved - key; voice.say(e.sentence(res)) } }
    }
}

// ── now ──

private fun LazyListScope.now(a: Alerts, can: Boolean, act: (suspend () -> Unit) -> Unit, onLater: (Int) -> Unit, onTab: (String) -> Unit) {
    if (a.alerts.isEmpty()) item("clear") { Words(stringResource(R.string.all_clear), 16, 600, shades.sub, Modifier.padding(4.dp, 10.dp), line = 23) }
    items(a.alerts, key = { it.id }) { OneAlert(it, can, Modifier.animateItem(), act, onLater, onTab) }
    if (a.alerts.count { !it.read } > 1) item("all") {
        val wallet = LocalWallet.current
        QuietButton(stringResource(R.string.mark_all_read), { act { wallet.change("POST", "${Paths.ALERTS}/read-all") } }, Modifier.fillMaxWidth(), Icons.check, enabled = can)
    }
    if (a.snoozed.isNotEmpty()) {
        item("snoozed") { Title(stringResource(R.string.snoozed)) }
        items(a.snoozed, key = { it.id }) { one ->
            val wallet = LocalWallet.current
            Item(one.title, one.snoozedUntil?.let { stringResource(R.string.back_on, short(it)) }.orEmpty(), stringResource(R.string.show_now), Modifier.animateItem(), if (can) ({ act { wallet.change("POST", "${Paths.ALERTS}/${one.id}/snooze", body("days" to 0)) } }) else null)
        }
    }
    item("balance") { Title(stringResource(R.string.staying_in_balance)) }
    item("guard") { Balance(a.guard) }
}

@Composable
private fun short(day: LocalDate): String = days.short(day, LocalWallet.current.today())

/** One thing the server says. A tap leads to where it can be settled. What was read already steps back a little. */
@Composable
private fun OneAlert(one: Alert, can: Boolean, modifier: Modifier, act: (suspend () -> Unit) -> Unit, onLater: (Int) -> Unit, onTab: (String) -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val work = LocalWork.current
    val place = if (one.href == "/alerts") null else lead(one.href)
    suspend fun read() { wallet.change("POST", "${Paths.ALERTS}/${one.id}/read") }
    fun open() {
        if (!one.read) work.launch { try { read() } catch (_: Failure) { /* then it stays unread */ } }
        if (place is Place.Alerts) onTab(place.tab) else go(place!!)
    }
    Panel(modifier.fillMaxWidth(), onClick = if (place != null) ({ open() }) else null) {
        Words(stringResource(when (one.level) { Alert.EXCEEDED -> R.string.needs_you; Alert.WARNING -> R.string.heads_up; else -> R.string.a_note }), 13, 700, if (one.read) shades.sub else shades.word, line = 18)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Words(one.title, 16, 700, if (one.read) shades.sub else shades.ink, Modifier.weight(1f), line = 22)
            if (place != null) Sign(Icons.right, 18, shades.sub)
        }
        if (one.text.isNotEmpty()) Words(one.text, 15, 500, if (one.read) shades.sub else shades.ink, line = 21)
        Gap(10)
        Abreast {
            QuietButton(stringResource(R.string.later), { onLater(one.id) }, fill = shades.up, enabled = can)
            if (!one.read) QuietButton(stringResource(R.string.mark_read), { act { read() } }, fill = shades.up, enabled = can)
        }
    }
}

/** What went on wants, next to the person's own limit or their own usual. */
@Composable
private fun Balance(g: Guard) = Panel(Modifier.fillMaxWidth()) {
    val go = LocalGo.current
    val open = rememberBrowser()
    val (limit, left) = g.limit to g.left
    if (limit != null && left != null) {
        Words(stringResource(if (left.signum() >= 0) R.string.brief_left else R.string.brief_over, Money.brief(left.abs())), 24, 800, tight = -2f, line = 32)
        g.until?.let { Words(stringResource(R.string.for_wants_until, short(it)), 14, 600, shades.sub, line = 19) }
        Gap(8)
        if (limit.signum() > 0) { Progress(g.spent.toFloat() / limit.toFloat()); Gap(6) }
        Words(stringResource(R.string.of_your, Money.brief(g.spent), Money.brief(limit)), 14, 600, shades.sub, line = 19)
    } else {
        Words(Money.brief(g.spent), 24, 800, tight = -2f, line = 32)
        g.from?.let { Words(stringResource(R.string.on_wants_since, short(it)), 14, 600, shades.sub, line = 19) }
    }
    if (g.tip.isNotEmpty()) Words(g.tip, 15, 500, modifier = Modifier.padding(top = 8.dp), line = 21)
    val pace = g.pace
    Words(if (pace == null) stringResource(R.string.no_usual_yet) else stringResource(R.string.your_usual, Money.brief(pace.usualSoFar), Money.brief(pace.usualMonth)) +
        if (limit != null && g.period == "week") " " + stringResource(R.string.this_month_so_far, Money.brief(pace.spent)) else "", 14, 500, shades.sub, Modifier.padding(top = 8.dp), line = 20)
    if (g.unsorted.signum() > 0) {
        Words(stringResource(R.string.not_sorted_not_counted, Money.brief(g.unsorted)), 14, 500, shades.sub, Modifier.padding(top = 8.dp, bottom = 8.dp), line = 20)
        QuietButton(stringResource(R.string.sort_it), { go(Place.Spending(need = "unsorted")) }, Modifier.fillMaxWidth(), fill = shades.up)
    }
    if (limit == null) { Gap(10); QuietButton(stringResource(R.string.set_my_limit), { go(Place.LimitForm(kind = WANTS)) }, Modifier.fillMaxWidth(), Icons.plus, fill = shades.up) }
    if (g.ayah) {
        Words(stringResource(R.string.praised_way), 14, 600, modifier = Modifier.padding(top = 12.dp), line = 20)
        QuietButton(stringResource(R.string.ayah_source), { open("https://quran.com/25/67") }, Modifier.padding(top = 6.dp), fill = shades.up)
    }
}

// ── can I buy this? ──

/** The question as it is typed, and the answer to the one that was asked. A change of the question takes the answer off the screen. */
private class Buying(val price: MutableState<BigDecimal?>, val category: MutableState<String>, val what: TextFieldState, val answer: MutableState<String>)

@Composable
private fun rememberBuying() = Buying(rememberSaveable { mutableStateOf(null) }, rememberSaveable { mutableStateOf("") }, rememberTextFieldState(), rememberSaveable { mutableStateOf("") })

private fun LazyListScope.buy(a: Alerts, b: Buying, online: Boolean) {
    item("form") { Asking(a, b, online) }
    if (a.waits.isNotEmpty()) {
        item("waiting") { Title(stringResource(R.string.waiting_a_day)) }
        items(a.waits, key = { it.id }) { OneWait(it, it.remindAt <= a.now, online, Modifier.animateItem()) }
    }
    if (a.letGo.count > 0) item("skipped") { Words(pluralStringResource(R.plurals.you_skipped, a.letGo.count, a.letGo.count, Money.brief(a.letGo.amount)), 14, 600, shades.sub, Modifier.padding(4.dp, 10.dp), line = 20) }
}

@Composable
private fun Asking(a: Alerts, b: Buying, online: Boolean) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val later = stringResource(R.string.ask_you_tomorrow)
    var asked by rememberSaveable { mutableStateOf("") }
    val view = remember { BringIntoViewRequester() }
    val got = remember(b.answer.value) { b.answer.value.takeIf { it.isNotEmpty() }?.let { runCatching { Reply(it, null, null).read<CanBuy>() }.getOrNull() } }
    LaunchedEffect(got) { if (got != null) { withFrameNanos { }; view.bringIntoView() } }
    val question = body("amount" to b.price.value, "category" to b.category.value, "what" to b.what.text.toString().trim())
    Column(Modifier.fillMaxWidth()) {
        Words(stringResource(R.string.can_i_buy_text), 15, 500, shades.sub, Modifier.padding(4.dp, 4.dp, 4.dp, 10.dp), line = 21)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Pick(stringResource(R.string.price), b.price.value?.let(Money::amount).orEmpty(), { asked = "price" }, Modifier.weight(1f).fillMaxHeight(), "0.00")
            Pick(stringResource(R.string.category), b.category.value, { asked = "category" }, Modifier.weight(1f).fillMaxHeight(), stringResource(R.string.choose))
        }
        Gap(8)
        Field(b.what, stringResource(R.string.what_optional), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), limit = 80, hint = stringResource(R.string.headphones))
        Gap(10)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        MainButton(stringResource(R.string.check_it), { doing.go({ wallet.question("${Paths.ALERTS}/can-buy", question).also { it.read<CanBuy>() } }) { b.answer.value = it.text } }, enabled = online && b.price.value != null && b.category.value.isNotEmpty(), busy = doing.busy)
        if (got != null) Panel(Modifier.fillMaxWidth().padding(top = 12.dp).bringIntoViewRequester(view).semantics { liveRegion = LiveRegionMode.Polite }) {
            Answer(got, Days.read(a.now) ?: wallet.today())
            Gap(12)
            QuietButton(stringResource(R.string.wait_a_day), { doing.go({ wallet.change("POST", "${Paths.ALERTS}/waits", question) }) { voice.say(later); b.answer.value = ""; b.price.value = null; b.category.value = ""; b.what.clearText() } },
                Modifier.fillMaxWidth(), Icons.clock, fill = shades.up, enabled = online && !doing.busy)
        }
    }
    val close = { asked = "" }
    when (asked) {
        "price" -> AskNumber(stringResource(R.string.price), b.price.value, close, Accepts(min = BigDecimal("0.01"))) { b.price.value = it; b.answer.value = "" }
        "category" -> OneOf(stringResource(R.string.category), "", a.categories.map { it.name to it.name }, b.category.value, close) { b.category.value = it; b.answer.value = "" }
    }
}

/** What the server makes of it, in the web page's sentences. */
@Composable
private fun ColumnScope.Answer(got: CanBuy, today: LocalDate) {
    val (yes, no) = (got.verdict == "yes") to (got.verdict == "no")
    Words(stringResource(if (yes) R.string.yes_it_fits else if (!no) R.string.it_is_close else if (got.want) R.string.not_right_now else R.string.money_is_tight), 20, 800, tight = -1f, line = 28)
    Gap(6)
    Fact(stringResource(R.string.free_now), Money.amount(got.freeBefore))
    Fact(stringResource(R.string.this_purchase), Money.amount(got.amount.negate()))
    Fact(stringResource(R.string.left_until, got.payDay?.let { short(it) } ?: "–"), Money.amount(got.freeAfter), strong = true)
    val safe = got.safe
    @Composable fun say(text: String) = Words(text, 15, 500, modifier = Modifier.padding(top = 6.dp), line = 21)
    if (yes && safe != null && safe < got.freeBefore) say(stringResource(R.string.not_meant_for_else, Money.brief(safe)))
    if (no && (got.fitsUpTo.signum() > 0 || got.freeAfter.signum() < 0)) say(if (got.fitsUpTo.signum() > 0) stringResource(R.string.up_to_fits, Money.brief(got.fitsUpTo)) else stringResource(if (got.want) R.string.no_room_for_extras else R.string.look_for_a_bill))
    got.checks.forEach { say(it.text) }
    if (got.bills.isNotEmpty()) {
        Words(stringResource(R.string.next_bills), 15, 800, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp), line = 21)
        got.bills.take(4).forEach { bill ->
            val due = bill.due
            val at = when { due == null -> stringResource(R.string.this_month_small); due < today -> stringResource(R.string.was_due_small, short(due)); else -> short(due) }
            Fact(bill.name, Money.amount(bill.amount), if (bill.waits) stringResource(R.string.after_pay_day, at) else at)
        }
        if (got.billsSetAside.signum() > 0) Words(stringResource(R.string.bills_taken_off, Money.brief(got.billsSetAside)), 13, 500, shades.sub, Modifier.padding(top = 6.dp), line = 18)
    }
    got.treat?.let { t ->
        val plan = t.plannedDate?.let { stringResource(R.string.treat_on, t.name, short(it)) } ?: t.name
        Words(if (t.cost.signum() > 0) stringResource(R.string.planned_treat_saved, plan, Money.brief(t.saved), Money.brief(t.cost)) else stringResource(R.string.planned_treat, plan), 15, 600, modifier = Modifier.padding(top = 12.dp), line = 21)
    }
}

/** Something that was given a day. [ready]: the day has passed. */
@Composable
private fun OneWait(wait: Wait, ready: Boolean, online: Boolean, modifier: Modifier) = Panel(modifier.fillMaxWidth()) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val go = LocalGo.current
    val res = LocalResources.current
    val doing = rememberDoing()
    fun decide(status: String, then: () -> Unit) = doing.go({ wallet.change("POST", "${Paths.ALERTS}/waits/${wait.id}", body("status" to status)); then() })
    Fact(wait.what, Money.brief(wait.amount), if (ready) stringResource(R.string.still_want_it) else stringResource(R.string.ask_you_on, Days.read(wait.remindAt)?.let { short(it) }.orEmpty(), Days.clock(wait.remindAt)), strong = true)
    Refusal(doing, Modifier.padding(vertical = 8.dp))
    Gap(8)
    Abreast {
        QuietButton(stringResource(R.string.skip_it), { decide("skipped") { voice.say(res.getString(R.string.good_choice)) } }, fill = shades.up, enabled = online && !doing.busy)
        QuietButton(stringResource(R.string.i_bought_it), { decide("bought") { voice.say(res.getString(R.string.enjoy_and_add), res.getString(R.string.add_it)) { go(Place.Add()) } } }, fill = shades.up, enabled = online && !doing.busy)
    }
}

// ── limits ──

private const val WANTS = "wants_spend"

/** 70% or EGP 4,000 */
private fun figure(unit: String, value: BigDecimal): String = if (unit == "%") "${Money.plain(value)}%" else Money.brief(value)

private fun LazyListScope.limits(a: Alerts, flips: Flips, online: Boolean, act: (suspend () -> Unit) -> Unit, onEarly: () -> Unit) {
    item("mine") { Title(stringResource(R.string.your_limits)) }
    if (a.limits.isEmpty()) item("none") { val go = LocalGo.current; Empty(stringResource(R.string.no_limits), stringResource(R.string.add_a_limit), { go(Place.LimitForm()) }) }
    items(a.limits, key = { it.id }) { OneLimit(it, flips, online, Modifier.animateItem()) }
    if (a.suggestions.isNotEmpty()) {
        item("ideas") { Column { Title(stringResource(R.string.ideas)); Words(stringResource(R.string.ideas_text), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 2.dp), line = 20) } }
        items(a.suggestions, key = { it.key }) { OneIdea(it, online, Modifier.animateItem(), act) }
    }
    item("auto") {
        Column {
            Title(stringResource(R.string.always_on)); Gap(4)
            Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
                val wallet = LocalWallet.current
                @Composable fun one(key: String, label: String) = ToggleRow(label, flips.on(key, a.on(key)), { to -> if (online) flips.turn(key, to) { wallet.change("POST", "${Paths.ALERTS}/prefs", body(key to to)) } })
                a.auto.forEach { one(it.key, it.label) }
                one("ayah", stringResource(R.string.show_ayah))
            }
            Gap(8)
            Pick(stringResource(R.string.bills_this_early), a.dueDays?.let { pluralStringResource(R.plurals.days_count, it, it) }.orEmpty(), { if (online) onEarly() })
        }
    }
}

@Composable
private fun OneLimit(limit: Limit, flips: Flips, online: Boolean, modifier: Modifier) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val on = flips.on("limit ${limit.id}", limit.on)
    val (value, line) = limit.value to limit.line
    val note = when {
        limit.gone -> stringResource(R.string.limit_gone)
        limit.way == Limit.PURCHASE -> stringResource(R.string.limit_purchase)
        value == null -> ""
        else -> listOfNotNull(when { limit.way == Limit.FLOOR -> stringResource(R.string.limit_now, figure(limit.unit, value)); limit.until != null -> stringResource(R.string.limit_used_until, figure(limit.unit, value), short(limit.until!!)); else -> stringResource(R.string.limit_used, figure(limit.unit, value)) },
            if (limit.warnAt < 100 && limit.amount.signum() > 0 && line != null) stringResource(R.string.limit_warns, figure(limit.unit, line)) else null).joinToString(", ")
    }
    Panel(modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 10.dp), { go(Place.LimitForm(limit.id)) }) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Words("${limit.label}: ${figure(limit.unit, limit.amount)}", 15, 700, if (on) shades.ink else shades.sub, line = 21)
                if (note.isNotEmpty()) Words(note, 13, 500, shades.sub, line = 18)
            }
            Toggle(on, { to -> flips.turn("limit ${limit.id}", to) { wallet.change("PUT", "${Paths.ALERTS}/limits/${limit.id}", body("on" to to)) } }, limit.label, enabled = online)
        }
        if (limit.way == Limit.CEILING && value != null && limit.amount.signum() > 0) Progress(value.toFloat() / limit.amount.toFloat(), Modifier.padding(top = 6.dp, end = 10.dp))
    }
}

/** A figure from the person's own numbers. A tap takes it into the form, where it can still be changed. */
@Composable
private fun OneIdea(idea: Idea, online: Boolean, modifier: Modifier, act: (suspend () -> Unit) -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    Panel(modifier.fillMaxWidth(), PaddingValues(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), { go(Place.LimitForm(idea = idea.key)) }) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Sign(Icons.plus, 22, shades.word)
            Column(Modifier.weight(1f)) {
                Words("${idea.label}: ${Money.brief(idea.amount)}", 15, 700, line = 21)
                if (idea.why.isNotEmpty()) Words(idea.why, 13, 500, shades.sub, line = 18)
            }
            IconButton(Icons.close, stringResource(R.string.hide_idea), { act { wallet.change("POST", "${Paths.ALERTS}/suggestions/dismiss", body("key" to idea.key)) } }, size = 20, color = shades.sub, enabled = online)
        }
    }
}

// ── history ──

private fun LazyListScope.history(a: Alerts) {
    item("over") { Words(stringResource(if (a.history.isEmpty()) R.string.nothing_here_yet else R.string.alerts_over), 15, 500, shades.sub, Modifier.padding(4.dp, 6.dp), line = 21) }
    items(a.history, key = { it.id }) { one ->
        val (from, until) = Days.read(one.createdAt) to one.resolvedAt
        Item(one.title, if (from != null && from == until) stringResource(R.string.over_the_same_day, short(from)) else listOfNotNull(from?.let { short(it) }, until?.let { stringResource(R.string.over_on, short(it)) }).joinToString(", "))
    }
}

// ── one limit ──

/** Sets a figure the person wants to hear about, or changes the one with [id]. [kind]: what it watches, when that is known. [idea]: it starts from one of the app's ideas. */
@Composable
fun LimitForm(id: Int?, kind: String, idea: String, onBack: () -> Unit) {
    val shown = known<Alerts>(Paths.ALERTS)
    val a = shown.value
    val limit = a?.limits?.find { it.id == id }
    if (a == null || id != null && limit == null) Page(stringResource(if (id == null) R.string.add_a_limit else R.string.edit), onBack) { Nothing(shown) }
    else Filling(a, limit, remember { a.suggestions.find { it.key == idea } }, kind, onBack)
}

@Composable
private fun Filling(a: Alerts, limit: Limit?, idea: Idea?, first: String, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val deleting = rememberDoing()
    val kinds = a.kinds.filter { it.target !in listOf("bank", "card") || a.targets(it).isNotEmpty() }
    var key by rememberSaveable { mutableStateOf(limit?.kind ?: idea?.kind ?: first.ifEmpty { WANTS }) }
    val kind = a.kinds.find { it.key == key } ?: a.kinds.first()
    var target by rememberSaveable { mutableStateOf(limit?.target ?: idea?.target ?: "") }
    var period by rememberSaveable { mutableStateOf(limit?.period ?: idea?.period ?: "") }
    var amount by rememberSaveable { mutableStateOf(limit?.amount ?: idea?.amount) }
    var warn by rememberSaveable { mutableStateOf(limit?.warnAt ?: 80) }
    var asked by rememberSaveable { mutableStateOf("") }
    var sure by rememberSaveable { mutableStateOf(false) }
    val targets = a.targets(kind)
    // What was picked for another kind doesn't fit this one. With a single bank or card there is nothing to pick.
    val which = target.takeIf { t -> targets.any { it.id == t } } ?: targets.singleOrNull()?.id.orEmpty()
    val every = period.takeIf { it in kind.periods } ?: kind.periods.firstOrNull().orEmpty()
    val percent = kind.unit == "%"
    val changed = if (limit == null) amount?.compareTo(idea?.amount ?: BigDecimal.ONE.negate()) != 0 && amount != null else amount?.compareTo(limit.amount) != 0 || warn != limit.warnAt
    val leave = leaving(changed, onBack)
    fun save() {
        val fields = if (limit != null) body("amount" to amount, "warn_at" to warn) else body("kind" to key, "target" to which, "period" to every, "amount" to amount, "warn_at" to warn)
        doing.go({ if (limit == null) wallet.change("POST", "${Paths.ALERTS}/limits", fields) else wallet.change("PUT", "${Paths.ALERTS}/limits/${limit.id}", fields) }) { voice.say(res.getString(R.string.limit_saved)); onBack() }
    }
    Page(limit?.label ?: stringResource(R.string.add_a_limit), leave, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), ::save, enabled = online && amount != null && (targets.isEmpty() || which.isNotEmpty()), busy = doing.busy)
        if (limit != null) { Gap(8); QuietButton(stringResource(R.string.delete), { sure = true }, Modifier.fillMaxWidth(), Icons.trash, enabled = online) }
        Gap(12)
    }) {
        if (limit == null) {
            Pick(stringResource(R.string.watch), kind.label, { asked = "kind" })
            Gap(14)
            when {
                kind.target == "category" -> { Pick(stringResource(R.string.which_one), which, { asked = "target" }, hint = stringResource(R.string.choose)); Gap(14) }
                targets.isNotEmpty() -> Choices(stringResource(R.string.which_one), targets.map { it.id to it.name }, which) { target = it }
            }
            if (kind.periods.isNotEmpty()) Choices(stringResource(R.string.starts_again_every), kind.periods.map { it to everyName(it) }, every) { period = it }
        }
        Pick(stringResource(if (percent) R.string.percent_of_card else R.string.amount), amount?.let { if (percent) "${Money.plain(it)}%" else Money.amount(it) }.orEmpty(), { asked = "amount" }, hint = if (percent) "0%" else "0.00")
        Gap(14)
        if (kind.way == Limit.PURCHASE) Words(stringResource(R.string.not_counted_there), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20)
        else {
            val steps = (listOf(50, 60, 70, 80, 90, 95, 100) + listOfNotNull(limit?.warnAt)).distinct().sorted()
            Choices(stringResource(R.string.early_warning), steps.map { it to if (it == 100) stringResource(R.string.none) else stringResource(R.string.at_percent, it) }, warn) { warn = it }
            amount?.let { warnsFrom(kind.way, it, warn) }?.let { Words(stringResource(if (kind.way == Limit.FLOOR) R.string.warns_when_falls else R.string.warns_at, figure(kind.unit, it)), 14, 600, modifier = Modifier.padding(horizontal = 4.dp), line = 20) }
        }
        Gap(16)
    }
    val close = { asked = "" }
    when (asked) {
        "kind" -> OneOf(stringResource(R.string.watch), "", kinds.map { it.key to it.label }, key, close) { if ((a.kinds.find { k -> k.key == it }?.unit == "%") != percent) amount = null; key = it }
        "target" -> OneOf(stringResource(R.string.which_one), "", targets.map { it.id to it.name }, which, close) { target = it }
        "amount" -> AskNumber(stringResource(if (percent) R.string.percent_of_card else R.string.amount), amount, close, Accepts(if (key == "free_below") BigDecimal.ZERO else BigDecimal("0.01"), if (percent) BigDecimal(100) else null), if (percent) "%" else "") { amount = it }
    }
    if (sure && limit != null) Sure(stringResource(R.string.delete_limit), limit.label, stringResource(R.string.delete), deleting, { sure = false }) {
        deleting.go({ wallet.change("DELETE", "${Paths.ALERTS}/limits/${limit.id}") }) { voice.say(res.getString(R.string.deleted)); onBack() }
    }
}

@Composable
private fun everyName(period: String): String = when (period) { "month" -> stringResource(R.string.every_month); "week" -> stringResource(R.string.every_week); "cycle" -> stringResource(R.string.every_cycle); else -> period }

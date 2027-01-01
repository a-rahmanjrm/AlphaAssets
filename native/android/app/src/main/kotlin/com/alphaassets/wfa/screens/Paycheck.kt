package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.BankAccount
import com.alphaassets.core.Check
import com.alphaassets.core.Checked
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Days
import com.alphaassets.core.Due
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.PayDays
import com.alphaassets.core.Readiness
import com.alphaassets.core.Split
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.low
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.Json

private val checkedSaver = Saver<Checked, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
private val readySaver = Saver<Readiness?, String>({ now -> now?.let { Json.encodeToString(it) } }, { Json.decodeFromString<Readiness>(it) })

/** A paycheck that arrived: the amount, what the bank shows after it, and whatever has to be right on that day. [first]: the bank it went to. */
@Composable
fun PaycheckPage(first: Int?, onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Dashboard>(Paths.DASHBOARD)
    val d = shown.value
    val banks = d?.banks.orEmpty().filterNot { it.unused || it.foreign }
    // The balance after it can't be known yet.
    if (d != null && balanceHidden()) Page(stringResource(R.string.add_paycheck), onBack) { HiddenNote() }
    else if (d != null && banks.isNotEmpty()) Arrived(d, banks, first, onBack)
    else Page(stringResource(R.string.add_paycheck), onBack) { if (d == null) Nothing(shown) else Empty(stringResource(R.string.paycheck_needs_bank), stringResource(R.string.add_bank_account), { go(Place.Account(false)) }) }
}

@Composable
private fun Arrived(d: Dashboard, banks: List<BankAccount>, first: Int?, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val ticks = rememberTicks(null)
    var bankId by rememberSaveable { mutableStateOf(first ?: d.paycheckAccountId) }
    val bank = banks.find { it.id == bankId } ?: banks[0]
    var paycheck by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var after by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    var checked by rememberSaveable(stateSaver = checkedSaver) { mutableStateOf(Checked()) }
    var asked by rememberSaveable { mutableStateOf("") }
    /** Which of the person's paychecks it is. Null: the likeliest one, which the server picks. */
    var source by rememberSaveable { mutableStateOf<Int?>(null) }
    /** What the server said last. It is asked again whenever the page comes back or something changed, and nothing is saved before it answered: a paycheck is added on the figures of this minute. */
    var ready by rememberSaveable(bank.id, stateSaver = readySaver) { mutableStateOf<Readiness?>(null) }
    var fresh by remember(bank.id) { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableStateOf(0) }
    val life = LocalLifecycleOwner.current
    LaunchedEffect(bank.id, source, online, again) {
        life.repeatOnLifecycle(Lifecycle.State.STARTED) {
            wallet.changes.collectLatest { try { wallet.send(atOnce = true); ready = wallet.ask(Paths.readiness(bank.id, source)).read(); fresh = true; failure = null }
                // The one that was picked isn't in the list any more: the likeliest one is picked again.
                catch (e: Failure) { if (e is Failure.Refused && source != null) source = null else failure = e.sentence(res) } }
        }
    }
    val now = ready
    val rows = now?.rows.orEmpty()
    val open = checked.open(rows)
    val (pay, left) = paycheck to after
    val leave = leaving(pay != null || left != null || note.isNotEmpty() || checked != Checked(), onBack)

    fun save(anyway: Boolean = false) {
        if (pay == null || left == null) return
        if (now?.recordedToday == true && !anyway) { asked = "same"; return }
        doing.go({
            try {
                wallet.change("POST", "/api/dashboard/payroll", body("mode" to "paycheck", "account_id" to bank.id, "paycheck_amount" to pay, "balance_after" to left, "description" to note,
                    "precheck" to if (rows.isEmpty()) null else checked.body(rows), "source" to now?.source, "confirm_same_day" to anyway))
            } catch (e: Failure.Refused) { if (e.answer.word("same_day") == "true") null else { again++; throw e } }                // what is still missing shows up in the list
        }) { answer -> if (answer == null) asked = "same" else { onBack(); go(Place.Split(answer.json.word("run_id").toInt(), pay.toPlainString(), bank.name)) } }
    }

    Page(stringResource(R.string.add_paycheck), leave, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(if (open > 0) pluralStringResource(R.plurals.to_check, open, open) else stringResource(R.string.save), ::save, enabled = online && fresh && open == 0 && pay != null && left != null, busy = doing.busy)
        Gap(12)
    }) {
        if (banks.size > 1) Choices(stringResource(R.string.paycheck_into), banks.map { it.id to it.name }, bank.id) { if (it != bank.id) { bankId = it; after = null } }
        if (now != null && now.sources.isNotEmpty()) Choices(stringResource(R.string.which_paycheck), now.sources.map { it.id to it.name }, source ?: now.source) { if (it != now.source) { fresh = false; source = it } }
        if (now != null && now.sources.isNotEmpty()) { QuietButton(stringResource(R.string.edit_or_add), { go(Place.PayDays) }, Modifier.fillMaxWidth(), Icons.edit); Gap(12) }
        now?.let { Words(joins(it, d.life != null), 15, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 12.dp), line = 21) }
        Pick(stringResource(R.string.paycheck_amount), pay?.let(Money::amount).orEmpty(), { asked = "paycheck" }, hint = "0.00", small = stringResource(if (d.life != null) R.string.paycheck_base else R.string.paycheck_base_donation))
        Gap(8)
        Pick(stringResource(R.string.balance_after_paycheck), left?.let(Money::amount).orEmpty(), { asked = "after" }, hint = "0.00", small = if (now == null || pay != null) "" else stringResource(R.string.type_what_bank_shows, Money.egp(now.balance)))
        val sum = if (now == null || pay == null) null else now.balance + pay
        if (sum != null && left?.compareTo(sum) != 0) {
            Gap(8)
            Panel(Modifier.fillMaxWidth()) {
                Words(stringResource(R.string.suggestion, Money.amount(now!!.balance), Money.amount(pay!!), Money.amount(sum)), 15, 700, line = 21)
                Words(stringResource(R.string.suggestion_text), 13, 500, shades.sub, Modifier.padding(top = 2.dp), line = 18)
                Gap(10)
                QuietButton(stringResource(R.string.use_it), { after = sum }, Modifier.fillMaxWidth(), fill = shades.up)
            }
        }
        Gap(8)
        QuietButton(note.ifEmpty { stringResource(R.string.add_note) }, { asked = "note" }, Modifier.fillMaxWidth(), Icons.edit)
        if (now != null && now.times != PayDays.MANY) { Gap(8); QuietButton(stringResource(R.string.paid_more_often), { go(Place.PayDays) }, Modifier.fillMaxWidth(), Icons.paycheck) }
        failure?.takeIf { now == null }?.let {
            Gap(12)
            Problem(it)
            Gap(8)
            QuietButton(stringResource(R.string.try_again), { again++ }, Modifier.fillMaxWidth())
        }
        if (rows.isNotEmpty()) {
            Title(stringResource(R.string.before_paycheck))
            Words(pluralStringResource(R.plurals.before_paycheck_text, now!!.freshDays, now.freshDays), 14, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp), line = 20)
            val (sure, unsure) = rows.partition { it.status == "ok" || it.status == "info" }
            for (row in unsure) { ToCheck(row, checked, ticks, { checked = it }) { asked = it }; Gap(8) }
            if (sure.isNotEmpty()) Panel(Modifier.fillMaxWidth()) { sure.forEach { Fact(it.label, Money.amount(it.amount), fine(it)) } }
        }
        Gap(16)
    }

    val close = { asked = "" }
    when (asked) {
        "paycheck" -> AskNumber(stringResource(R.string.paycheck_amount), pay, close, Accepts(min = BigDecimal("0.01"))) { paycheck = it }
        "after" -> AskNumber(stringResource(R.string.balance_after_paycheck), left, close) { after = it }
        "note" -> NoteSheet(stringResource(R.string.add_note), note, close) { note = it }
        "same" -> Sure(stringResource(R.string.another_one), stringResource(R.string.paycheck_today), stringResource(R.string.add_it_too), doing, close, stringResource(R.string.it_is_the_same)) { asked = ""; save(anyway = true) }
        "donation" -> rows.find { it.kind == Check.DONATION }?.let { PaySimple(Due(Due.DONATION, null, stringResource(R.string.donation), it.amount), close) }
        else -> rows.find { it.key == asked }?.let { row -> AskNumber(row.label, checked.typed(row) ?: row.amount, close) { checked = checked.type(row, it) } }
    }
}

/** Which budget month a paycheck joins, and what splitting it will do. */
@Composable
private fun joins(ready: Readiness, life: Boolean): String {
    val c = ready.cycle
    if (!c.first && ready.sources.find { it.id == ready.source }?.shares == false) return stringResource(R.string.only_adds)
    val month = c.period?.let { days.month(it, LocalWallet.current.today()) }.orEmpty()
    return if (c.first) stringResource(R.string.paycheck_first, month) else stringResource(if (life) R.string.paycheck_later else R.string.paycheck_later_donation, c.count + 1, month, Money.egp(c.total))
}

@Composable
private fun whenChecked(row: Check): String = row.verified?.let { stringResource(R.string.checked, near(it)) } ?: stringResource(R.string.never_checked)

/** Why nobody has to look at this one. */
@Composable
private fun fine(row: Check): String = when {
    row.status == "info" -> stringResource(R.string.by_itself)
    row.kind == Check.BUDGET -> stringResource(R.string.all_items_paid)
    row.kind == Check.DONATION -> stringResource(R.string.donation_given)
    else -> stringResource(R.string.up_to_date, near(row.verified))
}

/** One figure that needs a yes or a correction before the paycheck. [onAsk]: opens the keypad for it, or the donation. */
@Composable
private fun ToCheck(row: Check, checked: Checked, ticks: Ticks, onChange: (Checked) -> Unit, onAsk: (String) -> Unit) = Panel(Modifier.fillMaxWidth()) {
    val go = LocalGo.current
    val done = checked.done(row)
    val typed = checked.typed(row)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(11.dp)).background(if (done) shades.up else shades.accent), Alignment.Center) { Sign(if (done) Icons.check else Icons.look, 20, if (done) shades.word else shades.onAccent, says = stringResource(if (done) R.string.done else R.string.needs_a_look)) }
        Beside({ Words(Money.amount(typed ?: row.amount), 16, 800, line = 22, lines = 1) }, Modifier.weight(1f)) {
            Column {
                Words(row.label, 15, 700, line = 22)
                val sub = when (row.kind) { Check.BUDGET -> stringResource(R.string.tick_paid); Check.DONATION -> ""; Check.DEBTS -> whenChecked(row) + ". " + stringResource(R.string.debts_complete); else -> if (typed != null) stringResource(R.string.the_app_had, Money.amount(row.amount)) else whenChecked(row) }
                if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18)
            }
        }
    }
    if (row.kind == Check.BUDGET) row.items.filter { ticks.all[it.id] != true }.forEach { item ->
        Row(Modifier.fillMaxWidth().heightIn(48.dp).padding(top = 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Beside({ Words(Money.amount(item.amount), 15, 600, line = 20, lines = 1) }, Modifier.weight(1f), middle = true) {
                Column { Words(item.name, 15, 600, line = 20, lines = 2); if (item.category != item.name) Words(categoryName(item.category), 13, 500, shades.sub, line = 18) }
            }
            Toggle(false, { ticks.set(item.id, item.name, true) }, stringResource(R.string.paid_switch, item.name))
        }
    }
    Gap(10)
    Abreast {
        val yes = row.key in checked.ticks
        QuietButton(stringResource(when (row.kind) { Check.BUDGET -> R.string.rest_unpaid; Check.DONATION -> R.string.not_given_yet; else -> R.string.still_correct }), { onChange(checked.tick(row, !yes)) }, Modifier.semantics { selected = yes },
            if (yes) Icons.check else null, if (yes) shades.accent else shades.up, if (yes) shades.onAccent else Color.Unspecified)
        when (row.kind) {
            Check.CASH -> Other(R.string.count_cash) { go(Place.Count) }
            Check.DEBTS -> Other(R.string.open_debts) { go(Place.Debts) }
            Check.DONATION -> Other(R.string.i_gave_it) { onAsk("donation") }
            Check.BUDGET -> Unit
            else -> Other(R.string.type_amount) { onAsk(row.key) }
        }
    }
}

@Composable
private fun Other(name: Int, onClick: () -> Unit) = QuietButton(stringResource(name), onClick, fill = shades.up)

/** Where a paycheck goes. Nothing moves before the person says so; until then it waits on the Life page. [run]: which one. [into]: the bank it was just added to. */
@Composable
fun SplitPage(run: Int, amount: BigDecimal, into: String, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var paycheck by rememberSaveable { mutableStateOf(amount) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var shown by remember { mutableStateOf<Split?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableStateOf(0) }
    val life = LocalLifecycleOwner.current
    LaunchedEffect(paycheck, online, again) {
        life.repeatOnLifecycle(Lifecycle.State.STARTED) { wallet.changes.collectLatest { try { shown = wallet.ask(Paths.split(paycheck, run)).read(); failure = null } catch (e: Failure) { failure = e.sentence(res) } } }
    }
    val split = shown?.takeIf { it.paycheck.compareTo(paycheck) == 0 }
    val today = wallet.today()
    Page(stringResource(R.string.split_paycheck), onBack, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        val apply: @Composable (Modifier) -> Unit = { modifier ->
            MainButton(stringResource(R.string.apply_split), {
                doing.go({ wallet.change("POST", "/api/paycheck/apply", body("run_id" to run, "amount" to paycheck)) }) { answer ->
                    val month = Days.month(answer.json.word("period"))?.let { days.month(it, today) }.orEmpty()
                    voice.say(res.getString(if (answer.json.word("additional") == "true") R.string.split_added else R.string.split_started, month)); onBack()
                }
            }, modifier, enabled = online && split != null, busy = doing.busy)
        }
        // What is being applied has to be in sight, so on a low screen the two buttons share a line.
        if (low) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { QuietButton(stringResource(R.string.not_now), onBack, Modifier.weight(1f), high = 52.dp); apply(Modifier.weight(1f)) }
        else { apply(Modifier); Gap(8); QuietButton(stringResource(R.string.not_now), onBack, Modifier.fillMaxWidth()) }
        Gap(12)
    }) {
        Gap(4)
        BigCard(stringResource(R.string.one_paycheck), Icons.paycheck, paycheck, if (into.isEmpty()) "" else stringResource(R.string.added_to, into), listOf(Act(stringResource(R.string.change_amount)) { typing = true }))
        Gap(12)
        failure?.takeIf { split == null }?.let { Problem(it); Gap(8); QuietButton(stringResource(R.string.try_again), { again++ }, Modifier.fillMaxWidth()) }
        if (split != null) Shares(split)
        Gap(16)
    }
    if (typing) AskNumber(stringResource(R.string.paycheck_amount), paycheck, { typing = false }, Accepts(min = BigDecimal("0.01"))) { paycheck = it }
}

/** What becomes of the paycheck, line by line. */
@Composable
private fun ColumnScope.Shares(s: Split) {
    val gives = s.donationPercent.signum() > 0
    val plan = s.lifePlan && s.shares
    fun minus(amount: BigDecimal) = Money.amount(if (amount.signum() == 0) amount else amount.negate())
    val intro = if (s.later) listOfNotNull(stringResource(R.string.split_number, s.cycle!!.count + 1),
        when { gives && plan -> stringResource(R.string.split_later_both); gives -> stringResource(R.string.split_later_donation); plan -> stringResource(R.string.split_later_life); else -> null },
        stringResource(R.string.split_later_end)).joinToString(" ")
    else stringResource(when { gives && plan -> R.string.split_first_both; gives -> R.string.split_first_donation; plan -> R.string.split_first_life; else -> R.string.split_first })
    Words(intro, 15, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 12.dp), line = 21)
    Panel(Modifier.fillMaxWidth()) {
        Fact(stringResource(R.string.one_paycheck), Money.amount(s.paycheck), stringResource(R.string.whole), strong = true)
        if (gives) Fact(stringResource(R.string.donation), minus(s.donation), stringResource(if (s.later) R.string.donation_joins else R.string.donation_opens, Money.plain(s.donationPercent)))
        if (plan) {
            Fact(stringResource(R.string.the_rest), Money.amount(s.rest), stringResource(R.string.new_whole))
            Fact(stringResource(R.string.life), minus(s.life), stringResource(R.string.life_share, Money.plain(s.lifePercent)))
            if (s.toBackup.signum() > 0) Fact(stringResource(R.string.to_backup), Money.amount(s.toBackup), stringResource(R.string.off_record))
            if (s.toSavings.signum() > 0) Fact(stringResource(R.string.to_savings), Money.amount(s.toSavings))
        }
        Fact(stringResource(R.string.expenses_budget), Money.amount(s.expenses), stringResource(R.string.for_monthly_items), strong = true)
    }
    if (plan) Words(stringResource(R.string.after_paycheck, stageText(s.after)) + if (s.later) " " + stringResource(R.string.targets_together, Money.amount(s.income)) else "", 14, 500, shades.sub, Modifier.padding(4.dp, 12.dp, 4.dp, 0.dp), line = 20)
    Words(stringResource(if (s.lifePlan) R.string.not_now_life else R.string.not_now_savings), 14, 500, shades.sub, Modifier.padding(4.dp, 12.dp, 4.dp, 0.dp), line = 20)
}

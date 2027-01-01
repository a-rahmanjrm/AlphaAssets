package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Asset
import com.alphaassets.core.Balance
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Days
import com.alphaassets.core.Life
import com.alphaassets.core.LifeSettings
import com.alphaassets.core.Metals
import com.alphaassets.core.Money
import com.alphaassets.core.PayDays
import com.alphaassets.core.Paths
import com.alphaassets.core.Run
import com.alphaassets.core.Standing
import com.alphaassets.core.Waterfall
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Heading
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.serialization.json.JsonObject

/** 0.65×, 3× */
private fun times(multiple: BigDecimal) = Money.plain(multiple) + "×"

/** Where the money that each paycheck sets aside stands. */
@Composable
fun stageText(p: Standing): String = when {
    p.paycheck.signum() <= 0 -> stringResource(R.string.stage_none)
    p.readyToInvest -> stringResource(R.string.stage_invest)
    p.stage == Standing.THIRD -> stringResource(R.string.stage_full, times(p.maxMultiple))
    else -> stringResource(R.string.stage_filling, times(p.multiple), times(if (p.stage == Standing.FIRST) p.minMultiple else p.maxMultiple))
}

/** The same in a few words. */
@Composable
fun stageShort(p: Standing): String = when {
    p.paycheck.signum() <= 0 -> stringResource(R.string.waiting_paycheck)
    p.readyToInvest -> stringResource(R.string.ready_to_invest)
    p.stage == Standing.THIRD -> stringResource(R.string.filling_savings)
    else -> stringResource(R.string.filling_backup, times(p.multiple), times(if (p.stage == Standing.FIRST) p.minMultiple else p.maxMultiple))
}

private fun part(filled: BigDecimal, target: BigDecimal) = if (target.signum() > 0) (filled.toFloat() / target.toFloat()).coerceIn(0f, 1f) else 0f

/** What every paycheck sets aside: the backup fund and the savings, the paychecks themselves, and what else the person owns. Without the Life plan it is about savings only. */
@Composable
fun LifePage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Life>(Paths.LIFE)
    val plan = shown.value?.lifePlan ?: (known<Dashboard>(Paths.DASHBOARD).value?.life != null)
    var asked by rememberSaveable { mutableStateOf("") }
    val today = LocalWallet.current.today()
    val (addPaycheck, addAsset) = stringResource(R.string.add_paycheck) to stringResource(R.string.add_asset)
    val hide = balanceHidden()
    val hidden = stringResource(R.string.hidden)
    ListPage(stringResource(if (plan) R.string.life else R.string.savings), shown, listOf(Paths.LIFE), onBack, { Plus(addPaycheck) { go(Place.Paycheck()) } }) {
        val l = shown.value ?: return@ListPage
        val p = l.position
        if (l.lifePlan) {
            item("card") { BigCard(stringResource(R.string.backup_fund), Icons.shield, p.backup, stageText(p), listOf(Act(stringResource(R.string.update_balance)) { asked = "backup" }, Act(stringResource(R.string.history)) { asked = "backup history" }), part(p.backup, p.backupMax)) }
            item("about") { Words(stringResource(R.string.backup_text), 14, 500, shades.sub, Modifier.padding(4.dp, 4.dp), line = 20) }
            item("waterfall") { Title(stringResource(R.string.your_waterfall)) }
            item("buckets") { Buckets(p, l.settings) }
            item("savings") { Title(stringResource(R.string.savings)) }
            item("saved") {
                Panel(Modifier.fillMaxWidth()) {
                    Beside({ Words(Money.amount(p.savings), 18, 800, tight = -1f, line = 25, lines = 1) }, Modifier.fillMaxWidth()) { Words(stringResource(R.string.balance), 15, 600, line = 25) }
                    Gap(10)
                    Abreast {
                        QuietButton(stringResource(R.string.new_balance), { asked = "savings" }, fill = shades.up)
                        QuietButton(stringResource(R.string.history), { asked = "savings history" }, fill = shades.up)
                    }
                }
            }
        } else item("card") {
            BigCard(stringResource(R.string.savings), Icons.category("Savings"), p.savings, stringResource(R.string.kept_apart), listOf(Act(stringResource(R.string.new_balance)) { asked = "savings" }, Act(stringResource(R.string.history)) { asked = "savings history" }))
        }
        if (l.savingsAccounts.isNotEmpty()) item("savings accounts") { Title(stringResource(R.string.savings_accounts)) }
        items(l.savingsAccounts, key = { "account ${it.id}" }) { a ->
            Item(a.name, listOf(if (hide) "" else worth(a.currency, a.inMain), stringResource(if (a.countsInDisc) R.string.in_free else R.string.not_in_free)).filter { it.isNotEmpty() }.joinToString(". "), if (hide) hidden else Money.of(a.currency.ifEmpty { Money.main }, a.balance), Modifier.animateItem(), { go(Place.Bank(a.id)) }) { Sign(Icons.bank, 22, shades.word) }
        }
        item("goals") { QuietButton(stringResource(R.string.for_your_goals), { go(Place.Goals) }, Modifier.fillMaxWidth(), Icons.goal) }
        item("paychecks") { Headed(stringResource(R.string.paychecks_title), addPaycheck) { go(Place.Paycheck()) } }
        item("paychecks text") { Words(stringResource(if (l.runs.isEmpty()) R.string.no_paychecks else R.string.paychecks_text), 14, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 4.dp), line = 20) }
        if (l.runs.isEmpty()) item("first paycheck") { QuietButton(addPaycheck, { go(Place.Paycheck()) }, Modifier.fillMaxWidth(), Icons.paycheck) }
        items(l.runs, key = { "run ${it.id}" }) { run -> OneRun(run, Modifier.animateItem()) { asked = "run ${run.id}" } }
        item("assets") { Headed(stringResource(R.string.assets), addAsset) { go(Place.AddAsset) } }
        if (l.assets.isEmpty()) item("no assets") { Words(stringResource(R.string.no_assets), 16, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 23) }
        items(l.assets, key = { "asset ${it.id}" }) { asset ->
            Item(asset.assetName, listOfNotNull("${amountOf(asset)} ${asset.unit}".trim(), asset.dateAdded?.let { days.short(it, today) }, asset.metal?.now?.let { stringResource(R.string.worth_now, Money.amount(it)) }).joinToString(", "), Money.amount(asset.estimatedValueEgp), Modifier.animateItem(), { asked = "asset ${asset.id}" })
        }
        if (l.assets.size > 1) item("assets total") { Panel(Modifier.fillMaxWidth(), PaddingValues(14.dp, 8.dp)) { Fact(stringResource(R.string.total), Money.amount(l.totalAssets), strong = true) } }
        item("settings") {
            Panel(Modifier.fillMaxWidth().padding(top = 16.dp), PaddingValues(vertical = 4.dp)) { MenuRow(Icons.edit, stringResource(if (l.lifePlan) R.string.plan_settings else R.string.paycheck_settings), stringResource(R.string.plan_settings_text), { go(Place.LifeSettings) }) }
        }
    }
    val l = shown.value ?: return
    val close = { asked = "" }
    when (asked.substringBefore(' ')) {
        "backup" -> if (asked == "backup") KeptBalance(stringResource(R.string.backup_fund), l.position.backup, "/api/life/backup", stringResource(R.string.backup_updated), close) else History(stringResource(R.string.backup_fund), l.backupHistory, close)
        "savings" -> if (asked == "savings") SavingsBalance(l.position.savings, close) else History(stringResource(R.string.savings), l.savingsHistory, close)
        "run" -> l.runs.find { "run ${it.id}" == asked }?.let { OpenRun(it, it.id == l.undoRunId, it == l.runs.first(), close) }
        "asset" -> l.assets.find { "asset ${it.id}" == asked }?.let {
            Recorded(it.assetName, Money.egp(it.estimatedValueEgp), "/api/assets/${it.id}", stringResource(R.string.delete), stringResource(R.string.delete_name, it.assetName), stringResource(R.string.delete_asset_text), stringResource(R.string.deleted),
                more = it.metal?.let { { QuietButton(stringResource(R.string.metals), { close(); go(Place.Metals) }, Modifier.fillMaxWidth().padding(bottom = 8.dp), Icons.gold, high = 54.dp) } }, onClose = close)
        }
    }
}

/** The name of a part of a page, with its own +. */
@Composable
private fun Headed(title: String, says: String, onAdd: () -> Unit) = Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Heading(title, 18, Modifier.weight(1f).padding(start = 4.dp), 25)
    IconButton(Icons.plus, says, onAdd, color = shades.word)
}

/** 12.5, and not 12.50: how much there is of something isn't money. */
fun amountOf(asset: Asset) = asset.quantity.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()

/** Each paycheck fills the first of these that isn't full. */
@Composable
private fun Buckets(p: Waterfall, s: LifeSettings) = Panel(Modifier.fillMaxWidth()) {
    Words(stringResource(R.string.waterfall_text, Money.plain(s.paycheckDonationPercent), Money.plain(s.paycheckLifePercent)), 14, 500, shades.sub, line = 20)
    val second = (p.backupMax - p.backupMin).max(BigDecimal.ZERO)
    Bucket(stringResource(R.string.bucket_backup, 1, times(p.minMultiple)), p.backup, p.backupMin, p.stage == Standing.FIRST, stringResource(R.string.safety_floor))
    Bucket(stringResource(R.string.bucket_backup, 2, times(p.maxMultiple)), (p.backup - p.backupMin).max(BigDecimal.ZERO), second, p.stage == Standing.SECOND, if (p.backupMax.signum() > 0) stringResource(R.string.backup_full_at, Money.amount(p.backupMax)) else "")
    Bucket(stringResource(R.string.bucket_savings), p.savings, p.investTarget, p.stage == Standing.THIRD && !p.readyToInvest, if (p.investTarget.signum() > 0) "" else stringResource(R.string.set_invest_target))
}

@Composable
private fun Bucket(name: String, filled: BigDecimal, target: BigDecimal, now: Boolean, note: String) = Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
    Beside({ Words(if (target.signum() > 0) stringResource(R.string.x_of_y, Money.amount(filled.min(target)), Money.amount(target)) else stringResource(R.string.no_target_yet), 14, 600, shades.sub, line = 21) }) { Words(name, 15, 700, line = 21) }
    Gap(6)
    Progress(part(filled, target))
    val says = listOf(if (now) stringResource(R.string.filling_now) else "", note).filter { it.isNotEmpty() }.joinToString(" ")
    if (says.isNotEmpty()) Words(says, 13, 500, shades.sub, Modifier.padding(top = 4.dp), line = 18)
}

/** The month it opened or joined. */
@Composable
private fun joined(run: Run): String = run.split.cycle?.takeIf { run.applied }?.let { c ->
    val month = c.period?.let { days.month(it, LocalWallet.current.today()) }.orEmpty()
    if (c.additional) stringResource(R.string.paycheck_n_for, c.number, month) else stringResource(R.string.started_month, month)
}.orEmpty()

@Composable
private fun status(run: Run): String = when (run.status) { Run.PENDING -> stringResource(R.string.not_split_yet); Run.APPLIED -> stringResource(R.string.is_split); Run.SKIPPED -> stringResource(R.string.is_skipped); Run.UNDONE -> stringResource(R.string.undone); else -> run.status }

/** What was free to spend before it landed, and what the split left. A month's first paycheck shows what remained of the last month. Which one it is, is only known once it was split. */
@Composable
private fun change(run: Run): String {
    val (before, after) = (run.discBefore ?: return "").let(Money::amount) to run.discAfter?.takeIf { run.applied }?.let(Money::amount)
    val first = run.split.cycle?.additional == false
    return if (after == null) stringResource(if (first) R.string.left_from_last else R.string.free_before, before) else stringResource(if (first) R.string.left_starts_with else R.string.free_before_after, before, after)
}

@Composable
private fun OneRun(run: Run, modifier: Modifier, onOpen: () -> Unit) = Panel(modifier.fillMaxWidth(), PaddingValues(14.dp, 10.dp), onOpen) {
    Beside({ Words(Money.amount(run.paycheckAmount), 15, 700, line = 21, lines = 1) }, Modifier.fillMaxWidth()) { Words(listOf(Days.read(run.createdAt)?.let { days.short(it, LocalWallet.current.today()) }.orEmpty(), run.source).filter { it.isNotEmpty() }.joinToString(", "), 15, 700, line = 21) }
    Words(listOf(status(run), joined(run)).filter { it.isNotEmpty() }.joinToString(". "), 13, 600, if (run.applied) shades.sub else shades.word, line = 18)
    Words(change(run), 13, 500, shades.sub, line = 18)
}

/** One paycheck: where it went, how the money stood before and after, and what can still be done with it. */
@Composable
private fun OpenRun(run: Run, canUndo: Boolean, latest: Boolean, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var sure by rememberSaveable { mutableStateOf(false) }
    val s = run.split
    if (sure) return Sure(stringResource(R.string.undo_split_ask), stringResource(if (s.hadLife) R.string.undo_split_life else R.string.undo_split_donation), stringResource(R.string.undo_split), doing, onClose) {
        doing.go({ wallet.change("POST", "/api/paycheck/${run.id}/undo") }) { voice.say(res.getString(R.string.split_undone)); onClose() }
    }
    val day = Days.read(run.createdAt)?.let { days.short(it, wallet.today()) }.orEmpty()
    Sheet(onClose, stringResource(R.string.paycheck_of, day), listOf(status(run), joined(run)).filter { it.isNotEmpty() }.joinToString(". ")) {
        Words(Money.egp(run.paycheckAmount), 30, 800, tight = -3f, line = 38)
        Gap(12)
        if (run.applied) {
            Panel(Modifier.fillMaxWidth()) {
                s.donation?.let { Fact(stringResource(R.string.donation), Money.amount(it), stringResource(if (s.cycle?.additional == true) R.string.added_this_month else R.string.new_month)) }
                if (s.hadLife) {
                    Fact(stringResource(R.string.to_backup), Money.amount(s.toBackup ?: BigDecimal.ZERO))
                    Fact(stringResource(R.string.to_savings), Money.amount(s.toSavings ?: BigDecimal.ZERO))
                }
                s.expenses?.let { Fact(stringResource(R.string.expenses_budget), Money.amount(it), strong = true) }
            }
            Gap(8)
        }
        Panel(Modifier.fillMaxWidth()) {
            Words(stringResource(if (run.applied) R.string.before_and_after else R.string.before_it), 13, 600, shades.sub, Modifier.padding(bottom = 2.dp), line = 18)
            @Composable fun line(name: Int, before: BigDecimal?, after: BigDecimal?, strong: Boolean = false) {
                val then = after.takeIf { run.applied }
                if (before != null || then != null) Fact(stringResource(name), listOfNotNull(before?.let(Money::amount) ?: "–", then?.let(Money::amount)).joinToString(" → "), strong = strong)
            }
            val (b, a) = run.before.toPay to run.after.toPay
            line(R.string.you_have, run.before.have?.total, run.after.have?.total)
            line(R.string.budget_to_pay, b?.budgetTotal, a?.budgetTotal)
            line(R.string.installments, b?.installmentsTotal, a?.installmentsTotal)
            if (b?.loansTotal?.signum() != 0 || a?.loansTotal?.signum() != 0) line(R.string.loan_payments, b?.loansTotal, a?.loansTotal)
            line(R.string.donation_to_give, b?.donation, a?.donation)
            line(R.string.card_statement, b?.cardOwed, a?.cardOwed)
            line(R.string.free_to_spend, run.discBefore, run.discAfter, strong = true)
        }
        if (run.status == Run.UNDONE) Words(stringResource(if (s.hadLife) R.string.was_undone_life else R.string.was_undone_donation), 13, 500, shades.sub, Modifier.padding(4.dp, 8.dp), line = 18)
        val (split, skip) = (latest && !run.applied) to (run.status == Run.PENDING)
        if (canUndo || split || skip) {
            Gap(12)
            Refusal(doing, Modifier.padding(bottom = 10.dp))
            if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        }
        if (split) MainButton(stringResource(R.string.split_now), { onClose(); go(Place.Split(run.id, run.paycheckAmount.toPlainString())) }, enabled = online)
        if (skip) { Gap(8); QuietButton(stringResource(R.string.skip), { doing.go({ wallet.change("POST", "/api/paycheck/${run.id}/skip") }) { voice.say(res.getString(R.string.paycheck_skipped)); onClose() } }, Modifier.fillMaxWidth(), enabled = online && !doing.busy) }
        if (canUndo) QuietButton(stringResource(R.string.undo_split), { sure = true }, Modifier.fillMaxWidth(), Icons.undo, enabled = online)
    }
}

/** What is in the backup fund or in savings now. */
@Composable
private fun KeptBalance(name: String, now: BigDecimal, path: String, done: String, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val sum = rememberSum(now, Accepts(min = BigDecimal.ZERO))
    val change = sum.value.value?.subtract(now)
    val line = when (change?.signum()) { null -> ""; 0 -> if (sum.value.fresh) "" else stringResource(R.string.no_change); 1 -> stringResource(R.string.more_than_now, Money.egp(change)); else -> stringResource(R.string.less_than_now, Money.egp(change.negate())) }
    AmountSheet(stringResource(R.string.new_balance_of, name), "", sum, stringResource(R.string.save), doing, onClose, line) { amount -> doing.go({ wallet.change("POST", path, body("amount" to amount)) }) { voice.say(done); onClose() } }
}

@Composable
fun SavingsBalance(now: BigDecimal, onClose: () -> Unit) = KeptBalance(stringResource(R.string.savings), now, "/api/savings", stringResource(R.string.savings_updated), onClose)

/** The last balances, newest first. */
@Composable
private fun History(name: String, all: List<Balance>, onClose: () -> Unit) = Sheet(onClose, name) {
    val today = LocalWallet.current.today()
    if (all.isEmpty()) Words(stringResource(R.string.no_history), 16, 500, shades.sub, line = 23)
    else Panel(Modifier.fillMaxWidth()) { all.takeLast(24).reversed().forEach { Fact(it.recordDate?.let { day -> days.short(day, today) } ?: "–", Money.amount(it.amount)) } }
    Gap(8)
}

/** Once a month and its day, or how many paychecks there are and the main one. Empty: never said. */
@Composable
fun howPaid(pay: PayDays, between: String = ", "): String {
    val day = stringResource(R.string.day_of_month, pay.day)
    return when (pay.times) {
        PayDays.ONCE -> stringResource(R.string.paid_once) + between + day
        PayDays.MANY -> pluralStringResource(R.plurals.paychecks_count, pay.sources.size, pay.sources.size) + between + (pay.sources.find { it.main }?.let { stringResource(R.string.main_is, it.name) } ?: day)
        else -> if (pay.daySet) day else ""
    }
}

/** How much of each paycheck goes where, and when it comes. Each of them is saved at once. */
@Composable
fun LifeSettingsPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val shown = known<Life>(Paths.LIFE)
    val life = shown.value
    var asked by rememberSaveable { mutableStateOf("") }
    val close = { asked = ""; doing.problem = null }
    fun save(path: String, fields: JsonObject) = doing.go({ wallet.change("POST", path, fields) }) { voice.say(res.getString(R.string.saved)); close() }
    Page(stringResource(if (life?.lifePlan == false) R.string.paycheck_settings else R.string.plan_settings), onBack) {
        if (life == null) return@Page Nothing(shown)
        val s = life.settings
        if (asked.isEmpty()) Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp))
        Panel(Modifier.fillMaxWidth()) {
            ToggleRow(stringResource(R.string.life_plan_switch), life.lifePlan, { if (online) save("/api/account/life-plan", body("enabled" to it)) }, size = 16, weight = 700)
            Words(stringResource(R.string.life_plan_text), 14, 500, shades.sub, Modifier.padding(top = 4.dp), line = 20)
        }
        @Composable fun one(key: String, name: Int, value: String, small: String = "") { Gap(8); Pick(stringResource(name), value, { if (online) asked = key }, hint = "–", small = small) }
        Title(stringResource(R.string.each_paycheck))
        one(DONATION, R.string.set_donation, Money.plain(s.paycheckDonationPercent) + "%")
        if (life.lifePlan) {
            one(LIFE, R.string.set_life, Money.plain(s.paycheckLifePercent) + "%")
            one(LEAST, R.string.set_least, times(s.lifeBackupMinMultiple))
            one(FULL, R.string.set_full, times(s.lifeBackupMaxMultiple))
            one(INVEST, R.string.set_invest, if (s.lifeInvestTarget.signum() == 0) stringResource(R.string.not_set) else Money.amount(s.lifeInvestTarget))
        }
        Title(stringResource(R.string.pay_day))
        Gap(8)
        Pick(stringResource(R.string.how_paid), howPaid(life.pay), { go(Place.PayDays) }, hint = stringResource(R.string.not_set), small = stringResource(R.string.pay_day_text))
        one(FRESH, R.string.set_fresh, pluralStringResource(R.plurals.days_count, s.paycheckFreshDays.toInt(), s.paycheckFreshDays.toInt()), stringResource(R.string.set_fresh_text))
        Gap(24)
    }
    val s = life?.settings ?: return
    fun set(value: BigDecimal) = save("/api/life/settings", body(asked to value))
    val (hundred, tiny) = BigDecimal(100) to BigDecimal("0.01")
    when (asked) {
        DONATION -> AskNumber(stringResource(R.string.set_donation), s.paycheckDonationPercent, close, Accepts(BigDecimal.ZERO, hundred), "%", doing, onDone = ::set)
        LIFE -> AskNumber(stringResource(R.string.set_life), s.paycheckLifePercent, close, Accepts(BigDecimal.ZERO, hundred), "%", doing, onDone = ::set)
        LEAST -> AskNumber(stringResource(R.string.set_least), s.lifeBackupMinMultiple, close, Accepts(tiny, BigDecimal(1000)), "×", doing, onDone = ::set)
        FULL -> AskNumber(stringResource(R.string.set_full), s.lifeBackupMaxMultiple, close, Accepts(tiny, BigDecimal(1000)), "×", doing, onDone = ::set)
        INVEST -> AskNumber(stringResource(R.string.set_invest), s.lifeInvestTarget.takeIf { it.signum() > 0 }, close, doing = doing, onDone = ::set)
        FRESH -> OneOf(stringResource(R.string.set_fresh), stringResource(R.string.set_fresh_text), (0..31).map { it to "$it" }, s.paycheckFreshDays.toInt(), { asked = "" }) { set(it.toBigDecimal()) }
    }
}

private const val DONATION = "paycheck_donation_percent"
private const val LIFE = "paycheck_life_percent"
private const val LEAST = "life_backup_min_multiple"
private const val FULL = "life_backup_max_multiple"
private const val INVEST = "life_invest_target"
private const val FRESH = "paycheck_fresh_days"

/** What people keep, and what each of it is counted in. */
private val ASSETS = listOf("Gold" to "grams", "Silver" to "grams", "USD Cash" to "USD", "EUR Cash" to "EUR", "Real Estate" to "sqm", "Car" to "pieces", "Electronics" to "pieces")
private val UNITS = listOf("pieces", "grams", "oz", "kg", "USD", "EUR", "sqm", "units")

/** Something of value: gold, a car, dollars at home. */
@Composable
fun AddAsset(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val name = rememberTextFieldState()
    val quantity = rememberTextFieldState()
    var unit by rememberSaveable { mutableStateOf(UNITS[0]) }
    var value by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val what = name.text.toString().trim()
    var pure by rememberSaveable { mutableStateOf("") }
    val kinds = Metals.PURE[what.lowercase()]
    val much = Money.read(quantity.text.toString())?.takeIf { it.signum() > 0 }
    val leave = leaving(what.isNotEmpty() || quantity.text.isNotEmpty() || value != null, onBack)
    Page(stringResource(R.string.add_asset), leave, Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            doing.go({ wallet.change("POST", "/api/assets", body("asset_name" to what, "quantity" to much, "unit" to unit, "value" to value, *(if (kinds != null && pure in kinds) arrayOf("purity" to pure) else emptyArray()))) }) { voice.say(res.getString(R.string.asset_added)); onBack() }
        }, enabled = online && what.isNotEmpty() && much != null && value != null, busy = doing.busy)
        Gap(12)
    }) {
        Choices("", ASSETS.map { it to it.first }, ASSETS.find { it.first == what }) { name.setTextAndPlaceCursorAtEnd(it.first); unit = it.second }
        if (kinds != null) Choices(stringResource(R.string.how_pure), kinds.map { it to purity(what.lowercase(), it) }, pure) { pure = it }
        Field(name, stringResource(R.string.what_is_it), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), limit = 80, hint = stringResource(R.string.asset_hint))
        Gap(8)
        Field(quantity, stringResource(R.string.quantity), keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), limit = 16, hint = "1")
        Gap(12)
        Choices(stringResource(R.string.counted_in), UNITS.map { it to it }, unit) { unit = it }
        Pick(stringResource(R.string.estimated_value), value?.let(Money::amount).orEmpty(), { typing = true }, hint = "0.00")
        Gap(16)
    }
    if (typing) AskNumber(stringResource(R.string.estimated_value), value, { typing = false }) { value = it }
}

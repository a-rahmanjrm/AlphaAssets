package com.alphaassets.wfa.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.BankOverview
import com.alphaassets.core.Certificates
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Loans
import com.alphaassets.core.Metals
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.PayDays
import com.alphaassets.core.Session
import com.alphaassets.core.Spending
import com.alphaassets.core.Tongue
import com.alphaassets.core.Waiting
import com.alphaassets.wfa.BuildConfig
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.outbox
import com.alphaassets.wfa.share
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One of the app's pages, and the one thing to know about it. */
private class Tile(val icon: ImageVector, val name: Int, val fact: String, val place: Place)

/** The pages in the web app's groups. What the main screens show already isn't here again. Without figures yet, the names alone are enough. */
@Composable
private fun groups(d: Dashboard?): List<Pair<Int, List<Tile>>> {
    val o = d?.overview
    fun BigDecimal.some() = takeIf { it.signum() != 0 }?.let(Money::amount)
    val people = o?.people?.let { p -> listOfNotNull(p.owedToMe.some()?.let { stringResource(R.string.amount_owed_to_you, it) }, p.iOwe.some()?.let { stringResource(R.string.amount_you_owe, it) }).joinToString("\n").ifEmpty { stringResource(R.string.nothing_open) } }
    val owed = d?.discBreakdown?.toPay?.cardOwed ?: BigDecimal.ZERO
    val none = stringResource(R.string.none_yet)
    val news by LocalWallet.current.unread.collectAsStateWithLifecycle()
    val spent = known<Spending>(Paths.SPENDING_NOW).value?.total
    val loans = known<Loans>(Paths.LOANS).value
    val certificates = known<Certificates>(Paths.CERTIFICATES).value
    val banks = known<BankOverview>(Paths.OVERVIEW_BANKS).value
    val pays = known<PayDays>(Paths.PAYDAYS).value
    val gold = known<Metals>(Paths.METALS).value?.rows?.find { it.metal == Metals.GOLD && it.purity == "21" }?.gram
    val settings by LocalWallet.current.settings.collectAsStateWithLifecycle()
    val bar = settings.tabs()
    val hide = balanceHidden()
    return listOf(
        R.string.money to listOfNotNull(
            Tile(Icons.bank, R.string.my_banks, banks?.let { it.totals.owe.some()?.let { owe -> stringResource(R.string.amount_you_owe, owe) } ?: stringResource(R.string.nothing_due) }.orEmpty(), Place.Banks),
            Tile(Icons.bank, R.string.accounts, if (d != null && d.banks.all { it.unused }) none else if (hide) stringResource(R.string.hidden) else d?.moods?.where?.let { stringResource(R.string.in_banks, Money.amount(it.banks)) }.orEmpty(), Place.Accounts),
            Tile(Icons.wallet, R.string.cards, if (d == null) "" else if (d.cards.all { it.unused }) none else when (owed.signum()) { 1 -> stringResource(R.string.amount_to_pay, Money.amount(owed)); -1 -> stringResource(R.string.amount_credit, Money.amount(owed.negate())); else -> stringResource(R.string.nothing_due) }, Place.Card()),
            Tile(Icons.certificate, R.string.certificates, certificates?.let { it.totals.principal.some()?.let { sum -> stringResource(R.string.amount_in_them, sum) } ?: none }.orEmpty(), Place.Certificates),
            Tile(Icons.debts, R.string.debts, people.orEmpty(), Place.Debts),
            Tile(Icons.installment, R.string.installments, o?.installments?.let { i -> i.monthly.some()?.let { stringResource(R.string.a_month, it) } ?: stringResource(R.string.none_running) }.orEmpty(), Place.Installments),
            Tile(Icons.loan, R.string.loans, loans?.let { if (it.open.isNotEmpty()) stringResource(R.string.brief_left, Money.amount(it.summary.totalOwed)) else if (it.closed.isEmpty()) none else stringResource(R.string.nothing_open) }.orEmpty(), Place.Loans)),
        R.string.plan to listOfNotNull(
            Tile(Icons.bills, R.string.bills, o?.budget?.let { if (it.total == 0) stringResource(R.string.add_your_bills) else stringResource(R.string.n_of_paid, it.paid, it.total) }.orEmpty(), Place.Main(Tab.BILLS)),
            Tile(Icons.nextMonth, R.string.next_month, if (hide) stringResource(R.string.hidden) else o?.nextMonth?.let { if (!it.planned) stringResource(R.string.not_planned_yet) else if (it.needed.signum() > 0) stringResource(R.string.amount_needed, Money.amount(it.needed)) else stringResource(R.string.covered) }.orEmpty(), Place.NextMonth),
            if (d == null || d.life != null) Tile(Icons.shield, R.string.life, d?.life?.let { stageShort(it) }.orEmpty(), Place.Life) else Tile(Icons.category("Savings"), R.string.savings, Money.amount(d.savings ?: BigDecimal.ZERO), Place.Life),
            Tile(Icons.gold, R.string.metals, gold?.let { stringResource(R.string.gram_of_gold, Money.amount(it)) }.orEmpty(), Place.Metals),
            Tile(Icons.paycheck, R.string.paychecks_title, pays?.let { howPaid(it, "\n").ifEmpty { stringResource(R.string.not_set) } }.orEmpty(), Place.PayDays),
            Tile(Icons.goal, R.string.goals, o?.bucket?.let { if (it.total == 0) none else stringResource(R.string.n_of_done, it.done, it.total) }.orEmpty(), Place.Goals),
            Tile(Icons.donation, R.string.donations, o?.donation?.let { if (it.target.signum() > 0) stringResource(R.string.x_of_y, Money.amount(it.given), Money.amount(it.target)) else stringResource(R.string.amount_given, Money.amount(it.given)) }.orEmpty(), Place.Donations),
            o?.marriage?.let { Tile(Icons.marriage, R.string.marriage, if (it.items > 0) stringResource(R.string.n_of_bought, it.bought, it.items) else "", Place.Marriage) }),
        R.string.insights to listOfNotNull(
            Tile(Icons.page, R.string.full_report, stringResource(R.string.all_on_one_page), Place.FullReport),
            // What the person took out of the bar is still a tap away.
            Tile(Icons.messages, R.string.messages, "", Place.Main(Tab.MESSAGES)).takeIf { Tab.MESSAGES !in bar },
            Tile(Icons.reports, R.string.reports, "", Place.Main(Tab.REPORTS)).takeIf { Tab.REPORTS !in bar },
            Tile(Icons.spending, R.string.spending, spent?.let { stringResource(R.string.amount_this_month, Money.amount(it)) }.orEmpty(), Place.Spending()),
            Tile(Icons.bell, R.string.alerts, news?.let { if (it > 0) stringResource(R.string.n_new, it) else stringResource(R.string.nothing_new) }.orEmpty(), Place.Alerts()),
            Tile(Icons.log, R.string.log, o?.let { if (it.logToday > 0) stringResource(R.string.n_today, it.logToday) else stringResource(R.string.nothing_today) }.orEmpty(), Place.Log)))
}

@Composable
private fun OneTile(tile: Tile, modifier: Modifier) {
    val go = LocalGo.current
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(shades.panel).clickable(role = Role.Button) { go(tile.place) }.heightIn(76.dp).padding(14.dp, 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { Sign(tile.icon, 22, shades.word); Words(stringResource(tile.name), 15, 700, modifier = Modifier.weight(1f), line = 22, lines = 1) }
        if (tile.fact.isNotEmpty()) Words(tile.fact, 13, 500, shades.sub, Modifier.padding(top = 4.dp), line = 18, lines = 3)
    }
}

/** Every page there is, and under them everything about the app itself. */
@Composable
fun Menu(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf(false) }
    var tongues by rememberSaveable { mutableStateOf(false) }
    if (tongues) Languages { tongues = false }
    val d = known<Dashboard>(Paths.DASHBOARD).value
    val groups = groups(d)
    val columns = if (LocalDensity.current.fontScale > 1.25f) 1 else 2
    Page(stringResource(R.string.menu), onBack) {
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) { MenuRow(Icons.person, session.user?.username.orEmpty(), stringResource(R.string.account_on, session.server.substringAfter("://")), { go(Place.MyAccount) }) }
        for ((name, tiles) in groups) {
            Title(stringResource(name)); Gap(4)
            tiles.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) { row.forEach { OneTile(it, Modifier.weight(1f).fillMaxHeight()) }; if (row.size < columns) Spacer(Modifier.weight(1f)) }
                Gap(8)
            }
        }
        Title(stringResource(R.string.the_app)); Gap(4)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            unsentWords()?.let { MenuRow(Icons.clock, stringResource(R.string.unsent), it, { go(Place.Unsent) }) }
            MenuRow(Icons.base, stringResource(R.string.database), session.database?.name.orEmpty(), { go(Place.Databases) })
            PhoneMessagesRow()
            RemindersRow()
            MenuRow(Icons.speech, stringResource(R.string.language), Tongue.now.own, { tongues = true })
            MenuRow(Icons.globe, stringResource(R.string.main_currency), d?.mainCurrency ?: Money.main, { go(Place.Currency) })
            MenuRow(Icons.edit, stringResource(R.string.bottom_buttons), settings.tabs().map { stringResource(it.title) }.joinToString(", "), { go(Place.Bar) })
            MenuRow(Icons.drop, stringResource(R.string.colors), stringResource(lookName(settings.look?.set)), { go(Place.Colors) })
        }
        Gap(10)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            if (LocalUnlock.current != null) MenuRow(Icons.lock, stringResource(R.string.app_lock), stringResource(if (settings.lock) R.string.on else R.string.off), { go(Place.AppLock) })
            MenuRow(Icons.save, stringResource(R.string.my_copy), if (settings.copiedAt > 0) stringResource(R.string.copied_at, moment(settings.copiedAt)) else stringResource(R.string.no_copy_yet), { go(Place.MyCopy) })
        }
        Gap(10)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            if (d != null && d.overview.marriage == null) MenuRow(Icons.marriage, stringResource(R.string.planning_a_marriage), onClick = { go(Place.Marriage) })
            MenuRow(Icons.page, stringResource(R.string.privacy), onClick = { go(Place.Text(true)) })
            MenuRow(Icons.page, stringResource(R.string.terms), onClick = { go(Place.Text(false)) })
            MenuRow(Icons.info, stringResource(R.string.about), onClick = { go(Place.About) })
            MenuRow(Icons.out, stringResource(R.string.sign_out), onClick = { leaving = true })
        }
        Gap(24)
    }
    if (leaving) SignOutSheet { leaving = false }
}

/** What was done on this phone and isn't on the server yet. Nothing leaves this list without the person knowing. */
@Composable
fun Unsent(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val changes by wallet.waiting.collectAsStateWithLifecycle()
    val waiting = changes + stuckTexts()
    val doing = rememberDoing()
    var going by remember { mutableStateOf<Waiting?>(null) }
    suspend fun remove(change: Waiting) = if (change.kind == Waiting.SMS) wallet.bank.remove(change) else wallet.remove(change)
    Page(stringResource(R.string.unsent), onBack) {
        Words(stringResource(if (waiting.isEmpty()) R.string.unsent_none else R.string.unsent_text), 16, 500, shades.sub, Modifier.padding(bottom = 14.dp), line = 23)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        for (change in waiting) key(change.key) {
            Panel(Modifier.fillMaxWidth()) {
                Beside({ Words(moment(change.made), 14, 500, shades.sub, line = 22) }, Modifier.fillMaxWidth()) { Words(change.title, 16, 700, line = 22) }
                if (change.detail.isNotEmpty()) Words(change.detail, 14, 500, shades.sub, line = 20, lines = 8)
                val says = when {
                    change.same != null -> already(change.same!!)
                    change.state == Waiting.State.NEEDS_YOU -> change.refusal
                    change.state == Waiting.State.TOO_OLD -> stringResource(R.string.too_old)
                    else -> ""
                }
                if (says.isNotEmpty()) { Gap(8); Problem(says) }
                Gap(10)
                Abreast {
                    if (change.state != Waiting.State.WAITING) QuietButton(stringResource(when { change.same != null -> R.string.add_it_too; change.unsure -> R.string.add_it_again; change.state == Waiting.State.TOO_OLD -> R.string.send_it_now; else -> R.string.try_again }),
                        { doing.go({ if (change.kind == Waiting.SMS) wallet.bank.retry(change) else wallet.retry(change, anyway = change.same != null) }) }, fill = shades.accent, ink = shades.onAccent, enabled = !doing.busy)
                    QuietButton(stringResource(if (change.same != null || change.unsure) R.string.it_is_the_same else R.string.remove),
                        { if (change.same != null || change.unsure) doing.go({ remove(change) }) else going = change }, fill = shades.up, enabled = !doing.busy)
                }
            }
            Gap(8)
        }
        if (waiting.any { it.state == Waiting.State.WAITING }) { Gap(6); MainButton(stringResource(R.string.send_now), { doing.go({ wallet.send(atOnce = true); wallet.bank.send(atOnce = true) }) }, busy = doing.busy) }
        Gap(24)
    }
    going?.let { change ->
        Sheet({ going = null }, stringResource(R.string.remove_it), if (change.kind == Waiting.SMS) stringResource(R.string.remove_message_text) else stringResource(R.string.remove_it_text, change.title)) {
            MainButton(stringResource(R.string.remove), { going = null; doing.go({ remove(change) }) })
            Gap(8)
            QuietButton(stringResource(R.string.keep_it), { going = null }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun AppLock(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val lock = LocalLock.current
    val unlock = LocalUnlock.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    Page(stringResource(R.string.app_lock), onBack) {
        Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)) {
            // Turning it off asks too: whoever holds the open phone must not be able to.
            ToggleRow(stringResource(R.string.lock_switch), settings.lock, { on -> unlock?.invoke { ok -> if (ok) { lock.open(); doing.go({ wallet.set { it.copy(lock = on, lockAsked = true) } }) } } }, 16, 700)
        }
        Words(stringResource(R.string.lock_offer_text), 15, 500, shades.sub, Modifier.padding(4.dp, 12.dp), line = 22)
        Refusal(doing)
        if (settings.lock) {
            Gap(8)
            Choices(stringResource(R.string.lock_after), listOf(1, 5, 15).map { it to pluralStringResource(R.plurals.minutes, it, it) }, settings.lockAfter) { doing.go({ wallet.set { s -> s.copy(lockAfter = it) } }) }
        }
    }
}

@Composable
fun TwoStep(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    val (password, code) = remember { TextFieldState() to TextFieldState() }
    var off by remember { mutableStateOf(false) }
    Page(stringResource(R.string.two_step), onBack) {
        if (!session.twoStep.on) { TwoStepSetup(); Gap(24); return@Page }
        Words(stringResource(R.string.two_step_is_on), 16, 500, line = 23)
        Words(pluralStringResource(R.plurals.codes_left, session.codesLeft, session.codesLeft), 15, 500, shades.sub, Modifier.padding(top = 8.dp), line = 21)
        Gap(18)
        if (!off) { QuietButton(stringResource(R.string.turn_off), { off = true }, Modifier.fillMaxWidth()); return@Page }
        fun go() = doing.go({ wallet.twoStepOff(password.text.toString(), code.text.toString()) }) { onBack() }
        if (session.twoStep.must) { Words(stringResource(R.string.two_step_again), 15, 500, shades.sub, line = 21); Gap(12) }
        Field(password, stringResource(R.string.your_password), keyboard = KeyboardOptions(imeAction = ImeAction.Next), secret = true, fills = ContentType.Password)
        Gap(10)
        Field(code, stringResource(R.string.code_or_recovery), keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done), done = { go() }, limit = 40)
        Gap(12)
        Refusal(doing)
        Gap(12)
        MainButton(stringResource(R.string.turn_off), ::go, enabled = password.text.isNotEmpty() && code.text.isNotBlank(), busy = doing.busy)
        Gap(24)
    }
}

/** The tables the server makes of the open database, and what they are called here. */
private val LISTS = listOf("dashboard" to R.string.list_balances, "budget" to R.string.bills, "cc" to R.string.list_cards, "debts" to R.string.debts, "donations" to R.string.donations, "savings" to R.string.savings, "bucketlist" to R.string.goals,
    "loans" to R.string.loan_payments, "disclog" to R.string.list_log)

/** One table for a spreadsheet program. The person picks which app gets it. */
@Composable
private fun Lists(database: String) {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var asked by remember { mutableStateOf("") }
    Words(stringResource(R.string.lists), 18, 800, tight = -1f, modifier = Modifier.semantics { heading() })
    Words(stringResource(R.string.lists_text, database), 15, 500, shades.sub, line = 22)
    Gap(12)
    Refusal(doing, Modifier.padding(bottom = 8.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp))
    Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
        for ((kind, title) in LISTS) {
            val name = stringResource(title)
            val get = { asked = kind; doing.go({ context.outbox.put("AlphaAssets ${name.lowercase()} ${wallet.today()}.csv", wallet.file("/api/export/$kind")) }) { context.share(it, "text/csv") } }
            MenuRow(Icons.page, name, onClick = get.takeIf { online && !doing.busy }) { if (doing.busy && asked == kind) CircularProgressIndicator(Modifier.size(20.dp), color = shades.mark, strokeWidth = 3.dp) else Sign(Icons.send, 18, if (online) shades.sub else shades.rest) }
        }
    }
}

/** The person's own full copy: on this phone, sealed, and as a file wherever they like. */
@Composable
fun MyCopy(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val context = LocalContext.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val session by wallet.session.collectAsStateWithLifecycle()
    val (doing, saving) = rememberDoing() to rememberDoing()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { place ->
        if (place != null) saving.go({
            val file = wallet.copy()
            file != null && withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(place, "wt")!!.use { it.write(file) } }.isSuccess }
        }) { ok -> if (ok) voice.say(res.getString(R.string.file_saved)) else saving.problem = res.getString(R.string.file_not_saved) }
    }
    Page(stringResource(R.string.my_copy), onBack) {
        Words(stringResource(R.string.my_copy_text), 16, 500, line = 23)
        Gap(16)
        Panel(Modifier.fillMaxWidth()) {
            Words(stringResource(R.string.last_copy), 14, 600, shades.sub, line = 19)
            Words(if (settings.copiedAt > 0) moment(settings.copiedAt) else stringResource(R.string.no_copy_yet), 20, 800, tight = -1f, line = 28)
            Words(stringResource(R.string.every_day), 14, 500, shades.sub, line = 19)
        }
        Gap(12)
        Refusal(doing)
        Gap(8)
        MainButton(stringResource(R.string.copy_now), { doing.go({ wallet.copyNow(Paths.ALL) }) }, busy = doing.busy)
        Gap(26)
        Words(stringResource(R.string.as_a_file), 18, 800, tight = -1f)
        Words(stringResource(R.string.as_a_file_text), 15, 500, shades.sub, line = 22)
        Gap(12)
        Refusal(saving)
        QuietButton(stringResource(R.string.save_file), { pick.launch("AlphaAssets ${LocalDate.now()}.zip") }, Modifier.fillMaxWidth().padding(top = 8.dp), Icons.save, enabled = settings.copiedAt > 0 && !saving.busy, high = 56.dp)
        Gap(26)
        Lists(session?.database?.name.orEmpty())
        Gap(24)
    }
}

@Composable
fun About(session: Session, onBack: () -> Unit) {
    val context = LocalContext.current
    var reading by rememberSaveable { mutableStateOf("") }
    val text = remember(reading) { if (reading.isEmpty()) "" else context.assets.open(reading).use { it.readBytes().decodeToString() }.trim('\n') }
    Page(stringResource(R.string.about), onBack) {
        Panel(Modifier.fillMaxWidth()) {
            Words(stringResource(R.string.app_name), 20, 800, tight = -1f)
            Words(stringResource(R.string.version, BuildConfig.VERSION_NAME), 15, 500, shades.sub, line = 21)
            Words(session.server, 15, 500, shades.sub, line = 21)
        }
        Words(stringResource(R.string.made_with), 15, 500, shades.sub, Modifier.padding(4.dp, 14.dp), line = 22)
        Panel(Modifier.fillMaxWidth(), PaddingValues()) {
            for ((file, title, whose) in listOf(Triple("manrope-license.txt", R.string.font_license, R.string.font_license_text), Triple("apache-license.txt", R.string.parts_license, R.string.parts_license_text)))
                MenuRow(Icons.page, stringResource(title), stringResource(whose), { reading = if (reading == file) "" else file }) { Sign(if (reading == file) Icons.down else Icons.right, 18, shades.sub) }
        }
        if (reading.isNotEmpty()) Words(text, 13, 500, shades.sub, Modifier.padding(4.dp, 12.dp), line = 19)
        Gap(24)
    }
}

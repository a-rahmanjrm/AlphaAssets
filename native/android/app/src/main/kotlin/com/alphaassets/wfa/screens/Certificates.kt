package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Answers
import com.alphaassets.core.BankPick
import com.alphaassets.core.Brings
import com.alphaassets.core.Certificate
import com.alphaassets.core.CertificatePayment
import com.alphaassets.core.CertificatePreview
import com.alphaassets.core.CertificateTerms
import com.alphaassets.core.Certificates
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Drawn
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.JsonObject

/** "27%, then 22%, then 17%" */
@Composable
private fun rates(c: Certificate): String = c.rates.map { "${Money.plain(it)}%" }.reduceOrNull { all, one -> stringResource(R.string.rate_then, all, one) }.orEmpty()

@Composable
private fun aDay(day: LocalDate?): String = day?.let { days.short(it, LocalWallet.current.today()) }.orEmpty()

/** What it is worth in the main currency, when it is in another one. */
@Composable
fun worth(currency: String, inMain: BigDecimal?): String = if (currency == Money.main || currency.isEmpty() || inMain == null) "" else stringResource(R.string.about_amount, Money.egp(inMain))

/** What a month or a year brings, and how much of it is still to come. */
@Composable
private fun brings(b: Brings, say: (BigDecimal) -> String): Pair<String, String> = when {
    b.total.signum() == 0 -> "–" to stringResource(R.string.cd_nothing_due)
    b.toCome.signum() == 0 -> say(b.total) to stringResource(R.string.received)
    b.received.signum() > 0 -> say(b.total) to stringResource(R.string.cd_part_received, say(b.received), say(b.toCome))
    b.days.size == 1 -> say(b.total) to stringResource(R.string.cd_on_day, aDay(b.days[0]))
    else -> say(b.total) to pluralStringResource(R.plurals.cd_to_come, b.days.size, b.days.size)
}

/** This month and this year, each on its own line. */
@Composable
private fun MonthAndYear(month: Brings, year: Brings, say: (BigDecimal) -> String) {
    brings(month, say).let { (sum, note) -> Fact(stringResource(R.string.this_month), sum, note) }
    brings(year, say).let { (sum, note) -> Fact(stringResource(R.string.this_year), sum, note) }
}

/** What can be planned for the money before a certificate ends. */
private val plans = listOf(Certificate.RENEW to R.string.cd_plan_renew, Certificate.INVEST to R.string.cd_plan_invest, Certificate.BACK to R.string.cd_plan_keep)

/** What the person should know or do now. Empty: nothing. */
@Composable
private fun waits(c: Certificate): String {
    val next = c.nextPayment
    return when {
        !c.runs -> ""
        c.matured -> stringResource(R.string.cd_ended_say, aDay(c.maturity))
        c.overdue > 0 && next != null -> pluralStringResource(R.plurals.cd_payments_due, c.overdue, c.overdue, Money.of(c.currency, next.amount), aDay(next.dueOn))
        c.listening -> stringResource(R.string.cd_listening)
        c.endsSoon -> {
            val plan = if (c.atMaturity == Certificate.RENEW_ALL) R.string.cd_plan_renew_with else plans.find { it.first == c.atMaturity }?.second
            if (plan == null) stringResource(R.string.cd_ends_ask, aDay(c.maturity), Money.of(c.currency, c.principal)) else stringResource(R.string.cd_ends_plan, aDay(c.maturity), stringResource(plan))
        }
        else -> ""
    }
}

/** The bank certificates: what is in them, and the interest they still pay. */
@Composable
fun CertificatesPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Certificates>(Paths.CERTIFICATES)
    val add = { go(Place.CertificateForm()) }
    val says = stringResource(R.string.add_certificate)
    ListPage(stringResource(R.string.certificates), shown, listOf(Paths.CERTIFICATES), onBack, { Plus(says, add) }) {
        val all = shown.value ?: return@ListPage
        if (all.certificates.isEmpty()) { item("none") { Empty(stringResource(R.string.no_certificates), says, add) }; return@ListPage }
        val (running, over) = all.certificates.partition { it.runs }
        if (running.isNotEmpty()) item("card") {
            BigCard(stringResource(R.string.in_certificates), Icons.certificate, all.totals.principal, stringResource(R.string.cd_interest_brief, Money.amount(all.totals.interestLeft)) + "\n" + stringResource(R.string.not_in_free))
        }
        if (running.isNotEmpty()) item("brings") { Panel(Modifier.fillMaxWidth()) { MonthAndYear(all.totals.thisMonth, all.totals.thisYear, Money::amount) } }
        items(running, key = { it.id }) { OneCertificate(it, Modifier.animateItem()) { go(Place.Certificate(it.id)) } }
        if (over.isNotEmpty()) item("over") { Title(stringResource(R.string.ended)) }
        items(over, key = { it.id }) { OneCertificate(it, Modifier.animateItem()) { go(Place.Certificate(it.id)) } }
        all.about?.let { item("about") { Interest(it) } }
    }
}

@Composable
private fun OneCertificate(c: Certificate, modifier: Modifier, onOpen: () -> Unit) = Column(modifier) {
    val amount = Money.of(c.currency, c.principal)
    if (!c.runs) Item(c.name, listOf(c.bank, over(c)).filter { it.isNotEmpty() }.joinToString("\n"), amount, onClick = onOpen, small = worth(c.currency, c.inMain), lines = 6) { BankMark(c.mark) }
    else Panel(Modifier.fillMaxWidth(), onClick = onOpen) {
        val main = worth(c.currency, c.inMain)
        Row(Modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            BankMark(c.mark)
            Beside({
                Column(horizontalAlignment = Alignment.End) {
                    Words(amount, 15, 700, line = 20, lines = 1)
                    if (main.isNotEmpty()) Words(main, 13, 500, shades.sub, line = 18, align = TextAlign.End)
                }
            }, Modifier.weight(1f), middle = true) { Words(c.name, 15, 700, line = 20, lines = 2) }
        }
        Gap(6)
        for (line in listOfNotNull(listOf(c.bank, stringResource(R.string.a_year_rate, rates(c)), stringResource(R.string.ends_on, aDay(c.maturity))).filter { it.isNotEmpty() }.joinToString(" · "),
            c.nextPayment?.let { stringResource(R.string.cd_next, Money.of(c.currency, it.amount), aDay(it.dueOn)) }, stringResource(R.string.cd_month_year, Money.of(c.currency, c.thisMonth.total), Money.of(c.currency, c.thisYear.total))))
            Words(line, 13, 500, shades.sub, line = 19)
    }
    val waits = waits(c)
    if (waits.isNotEmpty()) { Gap(6); Notice(waits, Icons.bell, onOpen) }
}

/** "Renewed on 4 Dec. EGP 2,000.00 interest received" */
@Composable
private fun over(c: Certificate): String = stringResource(if (c.renewed) R.string.cd_renewed_on else R.string.cd_ended_on, days.known(c.endedOn)) + ". " + stringResource(R.string.cd_received, Money.of(c.currency, c.interestReceived))

private const val CAME = "came"
private const val ALL_CAME = "all"
private const val GONE = "gone"

/** One certificate: its terms, every payment of interest, and what can be done with it. */
@Composable
fun CertificatePage(id: Int, onBack: () -> Unit) {
    val go = LocalGo.current
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val shown = known<Certificates>(Paths.CERTIFICATES)
    val c = shown.value?.certificates?.find { it.id == id }
    var asked by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(false) }
    val doing = rememberDoing()
    val end = stringResource(if (c?.matured == true) R.string.cd_it_ended else R.string.cd_end_early)
    ListPage(c?.name ?: stringResource(R.string.certificates), shown, listOf(Paths.CERTIFICATES), onBack, {
        if (c != null) More(c.name, listOfNotNull(
            if (c.runs) Option(stringResource(R.string.edit), Icons.edit) { go(Place.CertificateForm(c.id)) } else null,
            if (c.runs) Option(end, Icons.settle) { go(Place.EndCertificate(c.id)) } else null,
            Option(stringResource(R.string.delete), Icons.trash) { asked = GONE }))
    }) {
        if (c == null) { item("gone") { Words(stringResource(R.string.cd_not_there), 16, 500, shades.sub, Modifier.padding(4.dp, 12.dp), line = 23) }; return@ListPage }
        item("card") {
            val acts = if (!c.runs) emptyList() else listOfNotNull(
                Act(stringResource(R.string.cd_interest_came)) { asked = CAME }.takeIf { c.nextPayment != null && online },
                Act(stringResource(R.string.cd_n_came, c.overdue)) { asked = ALL_CAME }.takeIf { c.overdue > 1 && online },
                Act(end) { go(Place.EndCertificate(c.id)) }.takeIf { c.matured && online })
            BigCard(listOf(c.bank, c.currency.takeIf { it != Money.main }.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { stringResource(R.string.certificate) }, Icons.certificate, c.principal,
                listOf(worth(c.currency, c.inMain), if (c.runs) stringResource(R.string.not_in_free) else over(c)).filter { it.isNotEmpty() }.joinToString("\n"), acts,
                if (c.runs && c.totalInterest.signum() > 0) (c.interestReceived.toFloat() / c.totalInterest.toFloat()).coerceIn(0f, 1f) else null, corner(c.mark))
        }
        if (c.runs && !c.matured && c.overdue == 0 && c.listening) item("listening") { Notice(stringResource(R.string.cd_listening), Icons.clock, null, loud = false) }
        if (c.endsSoon) item("plan") {
            Panel(Modifier.fillMaxWidth(), PaddingValues(16.dp, 14.dp, 16.dp, 2.dp)) {      // the choices bring their own space below
                Words(stringResource(R.string.cd_ends_ask, aDay(c.maturity), Money.of(c.currency, c.principal)), 15, 700, line = 21)
                Gap(10)
                val now = if (c.atMaturity == Certificate.RENEW_ALL) Certificate.RENEW else c.atMaturity      // with its interest or without it, it is renewed
                Choices("", plans.map { (how, name) -> how to stringResource(name) }, now, fill = shades.up) { how ->
                    if (online && !doing.busy && how != now) doing.go({ wallet.change("PUT", Paths.certificate(c.id), body("at_maturity" to how)) }) { voice.say(res.getString(R.string.saved)) }
                }
                if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 12.dp))
            }
        }
        if (c.runs && (c.matured || c.overdue > 0)) item("waits") { Notice(waits(c), Icons.bell, if (!online) null else if (c.matured) ({ go(Place.EndCertificate(c.id)) }) else ({ asked = if (c.overdue > 1) ALL_CAME else CAME })) }
        item("facts") {
            Panel(Modifier.fillMaxWidth()) {
                if (c.runs) {
                    MonthAndYear(c.thisMonth, c.thisYear) { Money.of(c.currency, it) }
                    Fact(stringResource(R.string.rate_a_year), rates(c))
                    Fact(stringResource(R.string.cd_paid), c.payoutLabel)
                    Fact(stringResource(R.string.cd_next_interest), c.nextPayment?.let { stringResource(R.string.amount_on_day, Money.of(c.currency, it.amount), aDay(it.dueOn)) } ?: stringResource(R.string.cd_all_received))
                    Fact(stringResource(R.string.cd_paid_into), c.accountName.ifEmpty { stringResource(R.string.not_chosen) }, if (c.addsItself) stringResource(R.string.cd_by_itself) else "")
                    Fact(stringResource(R.string.ends), aDay(c.maturity), if (c.matured) "" else pluralStringResource(R.plurals.days_to_go, c.daysLeft, c.daysLeft))
                    Fact(stringResource(R.string.cd_at_the_end), c.atMaturityLabel)
                }
                Fact(stringResource(R.string.cd_received_name), Money.of(c.currency, c.interestReceived))
                Fact(stringResource(R.string.interest_in_all), Money.of(c.currency, c.totalInterest))
                if (c.number.isNotEmpty()) Fact(stringResource(R.string.cd_number), c.number)
            }
        }
        if (c.note.isNotEmpty()) item("note") { Words(c.note, 15, 500, shades.sub, Modifier.padding(4.dp, 6.dp), line = 21) }
        item("payments") {
            Fold(open, { open = !open }, start = null, title = stringResource(R.string.cd_every_payment), sub = pluralStringResource(R.plurals.cd_n_received, c.payments.size, c.payments.count { it.paid }, c.payments.size), figure = "") {
                Column(Modifier.padding(horizontal = 14.dp)) { c.payments.forEach { p -> Payment(c, p) { doing.go({ wallet.change("DELETE", "${Paths.CERTIFICATES}/payouts/${p.payoutId}") }) { voice.say(res.getString(R.string.undone)) } } } }
            }
        }
        item("refusal") { Refusal(doing) }
    }
    if (c == null) return
    val close = { asked = "" }
    when (asked) {
        CAME -> InterestCame(c, shown.value!!, close)
        ALL_CAME -> Sure(pluralStringResource(R.plurals.cd_record_all, c.overdue, c.overdue), stringResource(R.string.cd_record_all_text), stringResource(R.string.record_them), doing, close, stringResource(R.string.not_now)) {
            doing.go({ wallet.change("POST", "${Paths.certificate(c.id)}/payout", body("all_due" to true)) }) { voice.say(res.getString(R.string.recorded)); close() }
        }
        GONE -> Sure(stringResource(R.string.delete_name, c.name), stringResource(R.string.cd_delete_text, end), stringResource(R.string.delete), doing, close) {
            doing.go({ wallet.change("DELETE", Paths.certificate(c.id)) }) { voice.say(res.getString(R.string.deleted)); onBack() }
        }
    }
}

@Composable
private fun Payment(c: Certificate, p: CertificatePayment, onUndo: () -> Unit) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    Fact(aDay(p.dueOn), Money.of(c.currency, p.received.takeIf { p.paid } ?: p.amount), if (!p.paid) "" else listOfNotNull(stringResource(R.string.received), if (p.fromMessage) stringResource(R.string.cd_from_message) else if (p.auto) stringResource(R.string.cd_by_itself) else null).joinToString(" · "))
    if (p.paid && p.payoutId != null && !p.fromMessage) QuietButton(stringResource(R.string.undo), onUndo, Modifier.padding(bottom = 6.dp), Icons.undo, shades.up, enabled = online, high = 44.dp)
}

/** Into which balance money goes. Only accounts in the certificate's own currency can take it as it is. */
@Composable
private fun Into(all: Certificates, currency: String, picked: Int?, row: Boolean, onPick: (Int?) -> Unit) =
    Choices(stringResource(R.string.add_to_balance), listOf<Pair<Int?, String>>(null to stringResource(R.string.leave_balances)) + all.accounts.filter { it.currency == currency }.map { it.id to it.name }, picked, row, onPick = onPick)

/** One payment of interest has come: how much it was, and whether a balance grows by it. */
@Composable
private fun InterestCame(c: Certificate, all: Certificates, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val next = c.nextPayment ?: return
    val sum = rememberSum(next.amount, Accepts(min = BigDecimal("0.01")))
    val today = wallet.today()
    var day by rememberSaveable { mutableStateOf(next.dueOn?.takeIf { it <= today } ?: today) }
    var into by rememberSaveable { mutableStateOf(c.accountId.takeIf { next.byItself }) }      // where it would have gone by itself
    var dating by remember { mutableStateOf(false) }
    val said = stringResource(R.string.recorded)
    AmountSheet(stringResource(R.string.cd_interest_from, c.name), stringResource(R.string.cd_message_did), sum, stringResource(R.string.save), doing, onClose, small = true, unit = c.currency.takeIf { it != Money.main }.orEmpty(), extras = {
        Into(all, c.currency, into, row = true) { into = it }
        QuietButton(dayName(day), { dating = true }, Modifier.fillMaxWidth(), Icons.clock, high = 46.dp); Gap(12)
    }) { amount -> doing.go({ wallet.change("POST", "${Paths.certificate(c.id)}/payout", body("amount" to amount, "day" to day, "account_id" to into)) }) { voice.say(said); onClose() } }
    if (dating) DaySheet(day, { dating = false }) { day = it }
}

/** Its last day has come, or the person took the money out early: what happened to it. */
@Composable
fun EndCertificate(id: Int, onBack: () -> Unit) {
    val shown = known<Certificates>(Paths.CERTIFICATES)
    val c = shown.value?.certificates?.find { it.id == id && it.runs }
    if (c == null) Page(stringResource(R.string.certificates), onBack) { if (shown.value == null) Nothing(shown) } else Ending(c, shown.value!!, onBack)
}

@Composable
private fun Ending(c: Certificate, all: Certificates, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    fun whole(how: String) = if (how == Certificate.RENEW_ALL) c.principal + c.interestLeft else c.principal
    var how by rememberSaveable { mutableStateOf(if (c.atMaturity == Certificate.INVEST || c.matured && c.atMaturity in listOf(Certificate.RENEW, Certificate.RENEW_ALL)) c.atMaturity else Certificate.BACK) }
    var amount by rememberSaveable { mutableStateOf(whole(how).toPlainString()) }
    var into by rememberSaveable { mutableStateOf<Int?>(null) }
    var rate by rememberSaveable { mutableStateOf(c.rates.lastOrNull()?.toPlainString().orEmpty()) }
    var months by rememberSaveable { mutableStateOf(c.termMonths) }
    var asked by rememberSaveable { mutableStateOf("") }
    val renews = how == Certificate.RENEW || how == Certificate.RENEW_ALL
    val unit = c.currency.takeIf { it != Money.main }.orEmpty()
    val said = stringResource(R.string.saved)
    val label = stringResource(if (renews) R.string.cd_in_new else R.string.cd_came_back)
    Page(c.name, onBack, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            val fields: JsonObject = if (!renews) body("how" to how, "amount" to amount.toBigDecimal(), "account_id" to into.takeIf { how == Certificate.BACK }) else body("how" to how, "amount" to amount.toBigDecimal(), "rate" to rate.toBigDecimalOrNull(), "term_months" to months)
            doing.go({ wallet.change("POST", "${Paths.certificate(c.id)}/end", fields) }) { voice.say(said); onBack() }
        }, enabled = online && (!renews || rate.isNotEmpty()), busy = doing.busy)
        Gap(12)
    }) {
        val ways = listOf(Certificate.BACK to R.string.cd_back_to_me, Certificate.INVEST to R.string.cd_went_to_savings) + if (c.matured) listOf(Certificate.RENEW to R.string.cd_renewed_without, Certificate.RENEW_ALL to R.string.cd_renewed_with) else emptyList()
        Choices(stringResource(R.string.cd_what_happened), ways.map { (what, name) -> what to stringResource(name) }, how) { if (whole(it).compareTo(whole(how)) != 0) amount = whole(it).toPlainString(); how = it }
        if (!c.matured) Words(stringResource(R.string.cd_early_text), 15, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 12.dp), line = 21)
        Pick(label, Money.of(c.currency, amount.toBigDecimal()), { asked = "amount" }, Modifier.fillMaxWidth())
        Gap(12)
        if (how == Certificate.BACK) Into(all, c.currency, into, row = false) { into = it }
        else if (renews) Two({ Pick(stringResource(R.string.cd_new_rate), if (rate.isEmpty()) "" else "${Money.plain(rate.toBigDecimal())}%", { asked = "rate" }, it) }, { Pick(stringResource(R.string.cd_new_length), "$months", { asked = "months" }, it) })
        Gap(16)
    }
    val close = { asked = "" }
    when (asked) {
        "amount" -> AskNumber(label, amount.toBigDecimal(), close, Accepts(min = BigDecimal.ZERO), unit) { amount = it.toPlainString() }
        "rate" -> AskNumber(stringResource(R.string.cd_new_rate), rate.toBigDecimalOrNull(), close, Accepts(BigDecimal.ZERO, BigDecimal(100)), "%") { rate = it.toPlainString() }
        "months" -> AskNumber(stringResource(R.string.cd_new_length), months.toBigDecimal(), close, Accepts(BigDecimal.ONE, BigDecimal(240), whole = true), stringResource(R.string.unit_months)) { months = it.toInt() }
    }
}

private val termsSaver = Saver<CertificateTerms, String>({ Answers.encodeToString(it) }, { Answers.decodeFromString(it) })

/** Adds a certificate, or changes the one with [id]. */
@Composable
fun CertificateForm(id: Int?, onBack: () -> Unit) {
    val shown = known<Certificates>(Paths.CERTIFICATES)
    val all = shown.value
    val c = all?.certificates?.find { it.id == id }
    if (all == null || id != null && c == null) Page(stringResource(if (id == null) R.string.add_certificate else R.string.edit_certificate), onBack) { Nothing(shown) } else Terms(c, all, onBack)
}

@Composable
private fun Terms(c: Certificate?, all: Certificates, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val today = wallet.today()
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val bank = rememberTextFieldState(c?.bank.orEmpty())
    val name = rememberTextFieldState(c?.name.orEmpty())
    val number = rememberTextFieldState(c?.number.orEmpty())
    val note = rememberTextFieldState(c?.note.orEmpty())
    var terms by rememberSaveable(stateSaver = termsSaver) { mutableStateOf(if (c != null) CertificateTerms.of(c) else CertificateTerms(currency = all.main, start = today)) }
    val clean = rememberSaveable(saver = termsSaver) { terms }
    var past by rememberSaveable { mutableStateOf(true) }
    var asked by rememberSaveable { mutableStateOf("") }
    val list = Drawn.banks
    var choice by rememberSaveable(stateSaver = pickSaver) { mutableStateOf(BankPick(c?.bankIcon.orEmpty(), c?.bank.orEmpty())) }
    val icon = choice.now(bank.text.toString(), list)
    /** What it shows without a choice: the bank that is written, else that of the account its interest goes to. */
    val own = list?.shown("", bank.text.toString(), name.text.toString(), terms.currency, all.accounts.find { it.id == terms.account }?.mark.orEmpty()).orEmpty()
    if (asked == "bank") return BankPicker(icon, own, { asked = "" }) { code -> choice = bank.take(code); asked = "" }
    val fields = terms.body(bank.text.toString(), name.text.toString(), number.text.toString(), note.text.toString(), icon)
    val changed = terms != clean || icon != c?.bankIcon.orEmpty() || !bank.text.contentEquals(c?.bank.orEmpty()) || !name.text.contentEquals(c?.name.orEmpty()) || !number.text.contentEquals(c?.number.orEmpty()) || !note.text.contentEquals(c?.note.orEmpty())
    val trial = trying(Paths.CERTIFICATES, JsonObject(fields + body("preview" to true)).takeIf { terms.complete }) { it.read<CertificatePreview>().preview }
    val plan = trial.answer
    val asksPast = c == null && plan != null && plan.payments.any { p -> p.dueOn?.let { it <= today } == true }
    val said = stringResource(R.string.saved)
    val title = stringResource(if (c == null) R.string.add_certificate else R.string.edit_certificate)
    Page(title, leaving(changed, onBack), Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            doing.go({ if (c == null) wallet.change("POST", Paths.CERTIFICATES, JsonObject(fields + body("past_received" to (asksPast && past)))) else wallet.change("PUT", Paths.certificate(c.id), fields) }) { voice.say(said); onBack() }
        }, enabled = online && terms.complete, busy = doing.busy)
        Gap(12)
    }) {
        val words = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)
        BankField(bank, stringResource(R.string.bank), icon.ifEmpty { own }, words, stringResource(R.string.bank_hint)) { asked = "bank" }
        Gap(8)
        Field(name, stringResource(R.string.name_optional), keyboard = words.copy(imeAction = ImeAction.Done), limit = 80, hint = stringResource(R.string.cd_name_hint))
        Gap(8)
        Two({ Pick(stringResource(R.string.cd_amount), terms.principal?.let(Money::amount).orEmpty(), { asked = "principal" }, it, "0.00") }, { Pick(stringResource(R.string.currency), terms.currency, { asked = "currency" }, it) })
        Two({ Pick(stringResource(R.string.cd_bought), terms.start?.let { d -> days.short(d, today) }.orEmpty(), { asked = "start" }, it) }, { Pick(stringResource(R.string.cd_lasts), terms.months?.toString().orEmpty(), { asked = "months" }, it, "36") })
        ToggleRow(stringResource(R.string.cd_rate_changes), terms.falling, { terms = terms.copy(falling = it) })
        Gap(4)
        (0 until terms.years).chunked(2).forEach { pair ->
            @Composable fun year(i: Int, modifier: Modifier) = Pick(if (terms.years > 1) stringResource(R.string.year_n, i + 1) else stringResource(R.string.rate_a_year), terms.rates[i]?.let { "${Money.plain(it)}%" }.orEmpty(), { asked = "rate $i" }, modifier, "%")
            Two({ year(pair[0], it) }, pair.getOrNull(1)?.let { i -> { year(i, it) } })
        }
        Pick(stringResource(R.string.cd_paid), all.payouts.find { it.key == terms.payout }?.label.orEmpty(), { asked = "payout" }, Modifier.fillMaxWidth())
        Gap(8)
        Pick(stringResource(R.string.cd_which_account), all.accounts.find { it.id == terms.account }?.name ?: stringResource(R.string.not_decided), { asked = "account" }, Modifier.fillMaxWidth())
        all.accounts.find { it.id == terms.account && it.currency == terms.currency }?.let { account ->
            Gap(4); ToggleRow(stringResource(R.string.cd_auto), terms.autoAdd, { terms = terms.copy(autoAdd = it) }, sub = stringResource(if (account.sms) R.string.cd_auto_waits else R.string.cd_auto_day))
        }
        if (all.donationPercent.signum() > 0) ToggleRow(stringResource(R.string.cd_donate, Money.plain(all.donationPercent)), terms.donate, { terms = terms.copy(donate = it) }, sub = stringResource(R.string.cd_donate_sub))
        Gap(8)
        Pick(stringResource(R.string.cd_when_it_ends), all.endings.find { it.key == terms.ending }?.label.orEmpty(), { asked = "ending" }, Modifier.fillMaxWidth())
        Gap(8)
        Field(number, stringResource(R.string.cd_number_optional), keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), limit = 40)
        Gap(8)
        Field(note, stringResource(R.string.note), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), lines = 2, limit = 500)
        if (asksPast) { Gap(6); ToggleRow(stringResource(R.string.cd_past_received), past, { past = it }) }
        if (terms.complete) {
            Gap(10)
            Panel(Modifier.fillMaxWidth()) {
                if (plan == null) Words(trial.refusal.ifEmpty { stringResource(if (online) R.string.working_it_out else R.string.needs_server) }, 15, 500, shades.sub, line = 21)
                else {
                    Fact(stringResource(R.string.cd_each_payment), if (plan.payments.size > 1) Money.of(terms.currency, plan.payments[0].amount) else stringResource(R.string.cd_one_at_end))
                    Fact(stringResource(R.string.interest_in_all), Money.of(terms.currency, plan.totalInterest))
                    Fact(stringResource(R.string.ends), aDay(plan.maturity))
                }
            }
        }
        Gap(16)
    }
    val close = { asked = "" }
    val unit = terms.currency.takeIf { it != Money.main }.orEmpty()
    when (asked.substringBefore(' ')) {
        "principal" -> AskNumber(stringResource(R.string.cd_amount), terms.principal, close, Accepts(min = BigDecimal("0.01")), unit) { terms = terms.copy(principal = it) }
        "currency" -> OneOf(stringResource(R.string.currency), "", all.currencies.map { it to it }, terms.currency, close) { code -> terms = terms.copy(currency = code, account = terms.account?.takeIf { id -> all.accounts.find { it.id == id }?.currency == code }) }
        "start" -> DaySheet(terms.start, close, later = true, past = 20) { terms = terms.copy(start = it) }
        "months" -> AskNumber(stringResource(R.string.cd_lasts), terms.months?.toBigDecimal(), close, Accepts(BigDecimal.ONE, BigDecimal(240), whole = true), stringResource(R.string.unit_months)) { terms = terms.copy(months = it.toInt()) }
        "rate" -> asked.substringAfter(' ').toInt().let { i -> AskNumber(if (terms.years > 1) stringResource(R.string.year_n, i + 1) else stringResource(R.string.rate_a_year), terms.rates[i], close, Accepts(BigDecimal.ZERO, BigDecimal(100)), "%") { terms = terms.rate(i, it) } }
        "payout" -> OneOf(stringResource(R.string.cd_paid), "", all.payouts.map { it.key to it.label }, terms.payout, close) { terms = terms.copy(payout = it) }
        "account" -> OneOf(stringResource(R.string.cd_which_account), "", listOf<Pair<Int?, String>>(null to stringResource(R.string.not_decided)) + all.accounts.map { it.id to if (it.currency == all.main) it.name else "${it.name} (${it.currency})" }, terms.account, close) { terms = terms.copy(account = it) }
        "ending" -> OneOf(stringResource(R.string.cd_when_it_ends), "", all.endings.map { it.key to it.label }, terms.ending, close) { terms = terms.copy(ending = it) }
    }
}

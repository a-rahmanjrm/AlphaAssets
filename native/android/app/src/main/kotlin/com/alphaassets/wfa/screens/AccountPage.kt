package com.alphaassets.wfa.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Account
import com.alphaassets.core.AccountForm
import com.alphaassets.core.Accounts
import com.alphaassets.core.Answers
import com.alphaassets.core.BankField
import com.alphaassets.core.Banks
import com.alphaassets.core.Currencies
import com.alphaassets.core.Earlier
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Terms
import com.alphaassets.core.User
import com.alphaassets.core.Who
import com.alphaassets.core.body
import com.alphaassets.core.fieldsOf
import com.alphaassets.core.find
import com.alphaassets.core.firstName
import com.alphaassets.core.product
import com.alphaassets.core.search
import com.alphaassets.core.suggest
import com.alphaassets.core.text
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.YearMonth
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

private const val BANK = "bank"
private const val KIND = "kind"
private const val FORM = "form"

private val formSaver = Saver<AccountForm, String>({ Answers.encodeToString(it) }, { Answers.decodeFromString(it) })

/** Adds a bank account or a credit card, or changes the one with [id]: which bank, what kind, then everything about it. [pick]: it starts with the bank. */
@Composable
fun AccountPage(card: Boolean, id: Int?, pick: Boolean, onBack: () -> Unit) {
    val all = known<Accounts>(Paths.ACCOUNTS)
    val banks = known<Banks>(Paths.BANKS)
    val (accounts, meta) = all.value to banks.value
    val account = accounts?.find(id)
    if (accounts != null && meta != null && (id == null || account != null)) Filling(card, account, pick, accounts, meta, onBack)
    else Page(title(card, id != null), onBack) { if (accounts == null) Nothing(all) else if (meta == null) Nothing(banks) }
}

@Composable
private fun title(card: Boolean, there: Boolean) = stringResource(if (there) (if (card) R.string.edit_credit_card else R.string.edit_bank_account) else if (card) R.string.add_credit_card else R.string.add_bank_account)

@Composable
private fun Filling(card: Boolean, account: Account?, pick: Boolean, all: Accounts, meta: Banks, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val work = LocalWork.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var form by rememberSaveable(stateSaver = formSaver) { mutableStateOf(if (account == null) AccountForm(card) else AccountForm.of(account)) }
    /** The form as it was before anyone filled something in. */
    var clean by rememberSaveable(stateSaver = formSaver) { mutableStateOf(form) }
    val name = rememberTextFieldState(account?.name.orEmpty())
    val sender = rememberTextFieldState(account?.smsSender.orEmpty())
    val number = rememberTextFieldState(account?.accountNumber.orEmpty())
    val hotline = rememberTextFieldState(account?.hotline.orEmpty())
    val currencies = if (card) null else known<Currencies>(Paths.CURRENCY).value
    var step by rememberSaveable { mutableStateOf(if (account == null || pick) BANK else FORM) }
    /** The form was on screen already, so going back from the banks leads there. */
    var reached by rememberSaveable { mutableStateOf(account != null) }
    var picked by rememberSaveable { mutableStateOf("") }
    var kinds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var suggested by rememberSaveable { mutableStateOf("") }
    /** Which account the server changes. The first bank and the first card take the empty place a new database has, and a second try goes there too. */
    var target by rememberSaveable { mutableStateOf(account?.id) }
    var asked by rememberSaveable { mutableStateOf("") }
    val kind = if (card) "card" else "bank"
    val fields = meta.fieldsOf(card, form.product)
    suspend fun terms(bank: String, product: String, tier: String = ""): Terms = wallet.ask("/api/banks/terms?bank=$bank&kind=$kind&product=$product&tier=${URLEncoder.encode(tier, "UTF-8")}").read()

    // The levels of the bank it has already, and what that bank publishes by now. Without them the form still works.
    LaunchedEffect(Unit) {
        val (bank, product, tier) = Triple(form.bank, form.product, form.tier)
        if (account != null && meta.find(bank) != null && product != null) try {
            val told = terms(bank!!, product, tier)
            if (form.bank == bank && form.product == product && form.tier == tier) { val same = form == clean; form = form.told(told, follow = false); if (same) clean = form }
        } catch (_: Failure) { }
    }
    fun step(to: String) { doing.problem = null; step = to }
    fun fill(bank: String, product: String?, terms: Terms?) {
        val same = form == clean
        form = form.with(bank).copy(product = product, savings = if (account == null) product == "savings" else form.savings).told(terms, follow = true)
        if (same && account == null) clean = form
        val name2 = meta.suggest(bank, card, product)
        if (account == null && name.text.toString().let { it.isBlank() || it == suggested }) name.setTextAndPlaceCursorAtEnd(name2)
        suggested = name2; reached = true
        step(FORM)
    }
    fun bank(code: String) = when {
        code.isNotEmpty() -> doing.go({
            val all = terms(code, "").products
            all to if (!card && all.size == 1) terms(code, all[0]) else null                    // a phone company's wallet: nothing to choose
        }) { (all, only) -> if (only != null) fill(code, all[0], only) else { picked = code; kinds = all; step(KIND) } }
        account != null && form.bank != null -> step(FORM)
        else -> fill("", null, null)
    }
    val changed = step == FORM && (form != clean || name.text.toString() != (account?.name ?: suggested) || sender.text.toString() != account?.smsSender.orEmpty()
        || number.text.toString() != account?.accountNumber.orEmpty() || hotline.text.toString() != account?.hotline.orEmpty())
    val leave = leaving(changed, onBack)
    fun back() = when { step == KIND -> step(BANK); step == BANK && reached -> step(FORM); else -> leave() }
    BackHandler(step == KIND || step == BANK && reached) { back() }
    fun save() = doing.go({
        val sent = form.body(name.text.toString(), sender.text.toString(), fields, number.text.toString(), hotline.text.toString())
        val balance = form.balance ?: BigDecimal.ZERO
        val there = target ?: (if (card) all.cards else all.banks).find { it.unused }?.id.also { target = it }
        val answer = if (there == null) wallet.change("POST", "/api/accounts", JsonObject(sent + body("kind" to kind, "balance" to balance))) else wallet.change("PUT", "/api/accounts/$there", sent)
        if (there != null && account == null && !card) wallet.change("POST", "/api/dashboard/payroll", body("account_id" to there, "amount" to balance, "description" to ""))
        answer
    }) { answer ->
        val earlier = answer.json["backfilled"]?.takeIf { it !is JsonNull }?.let { Answers.decodeFromJsonElement<Earlier>(it) }
        voice.say(if (earlier != null && earlier.count > 0) res.getQuantityString(R.plurals.saved_with_charges, earlier.count, earlier.count, Money.egp(earlier.total)) else res.getString(R.string.saved))
        work.launch { try { wallet.bank.wake() } catch (_: Failure) { } }                         // this phone may have to read one more sender from now on
        onBack()
    }

    when (step) {
        BANK -> WhichBank(meta, card, ::back, doing, online, ::bank)
        KIND -> Page(stringResource(R.string.what_kind), ::back) {
            Words(meta.find(picked)?.nameEn ?: stringResource(R.string.other_bank), 16, 600, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 12.dp), line = 23)
            Refusal(doing, Modifier.padding(bottom = 10.dp))
            kinds.forEach { product ->
                Item(meta.product(card, product), modifier = Modifier.padding(bottom = 6.dp), onClick = { doing.go({ if (meta.find(picked) != null) terms(picked, product) else null }) { fill(picked, product, it) } })
            }
        }
        else -> Page(title(card, account != null), ::back, Modifier.imePadding(), foot = {
            Refusal(doing, Modifier.padding(top = 8.dp))
            if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
            Gap(8)
            MainButton(stringResource(R.string.save), ::save, enabled = online && name.text.isNotBlank(), busy = doing.busy)
            Gap(12)
        }) {
            ItsBank(form, meta, card) { step(BANK) }
            Gap(8)
            Field(name, stringResource(R.string.name), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), limit = 40, hint = stringResource(if (card) R.string.card_name_hint else R.string.bank_name_hint))
            Gap(8)
            if (card) Two({ Pick(stringResource(R.string.credit_limit), form.limit?.takeIf { it.signum() > 0 }?.let(Money::amount).orEmpty(), { asked = "limit" }, it, "0.00") },
                { Pick(stringResource(R.string.statement_day), dayText(form.cutoff), { asked = "day" }, it) })
            else {
                val unit = form.currency.ifEmpty { Money.main }
                Two(if (account == null) ({ Pick(stringResource(R.string.balance_today), form.balance?.let(Money::amount).orEmpty(), { asked = "balance" }, it, "0.00") }) else null, { Pick(stringResource(R.string.currency), unit, { asked = "currency" }, it) })
                if (form.currency.isNotEmpty()) {
                    val rate = currencies?.find(unit)
                    Pick(stringResource(R.string.what_one_is, unit, Money.main), form.rate?.stripTrailingZeros()?.toPlainString().orEmpty(), { asked = "rate" }, Modifier.fillMaxWidth(), rate?.rate?.let { stringResource(R.string.automatic_rate, it.toPlainString()) } ?: stringResource(R.string.type_the_rate),
                        small = rate?.rate?.let { stringResource(R.string.rate_follows, it.toPlainString(), rate.rateDay?.let { day -> days.short(day) }.orEmpty(), rate.rateFrom) } ?: stringResource(R.string.no_published_rate))
                    Gap(8)
                }
                ToggleRow(stringResource(R.string.is_savings_account), form.savings, { form = form.copy(savings = it) }, sub = stringResource(R.string.is_savings_text))
                if (form.savings) ToggleRow(stringResource(R.string.count_it_in_free), form.counts, { form = form.copy(counts = it) })
            }
            Gap(8)
            Field(number, stringResource(R.string.account_number_optional), keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), limit = 40)
            Gap(8)
            Field(hotline, stringResource(R.string.hotline_optional), keyboard = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done), limit = 120)
            Title(stringResource(R.string.numbers_in_sms))
            Words(stringResource(if (card) R.string.numbers_text_card else R.string.numbers_text_bank), 13, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp), line = 18)
            for (number in form.numbers) {
                val user = form.users[number]?.takeIf { it.uid.isNotEmpty() }
                val who = user?.let { u -> all.persons.find { it.uid == u.uid }?.fullName ?: account?.holders?.find { it.uid == u.uid }?.fullName }
                Item("•$number", listOfNotNull(who ?: stringResource(R.string.me), user?.label?.ifBlank { null }).joinToString(", "), modifier = Modifier.padding(bottom = 6.dp), onClick = { asked = "number $number" })
            }
            QuietButton(stringResource(R.string.add_a_number), { asked = "number " }, Modifier.fillMaxWidth(), Icons.plus)
            if (!form.bank.isNullOrEmpty() && meta.find(form.bank)?.senders.isNullOrEmpty()) {
                Gap(8)
                Field(sender, stringResource(R.string.sender_name), keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done), limit = 11, hint = stringResource(R.string.sender_hint))
                Words(stringResource(R.string.sender_text), 13, 500, shades.sub, Modifier.padding(4.dp, 6.dp), line = 18)
            }
            Title(stringResource(R.string.fees_and_limits)); Gap(4)
            if (form.tiers.isNotEmpty()) { Pick(stringResource(if (card) R.string.which_card_level else R.string.which_account_level), form.tier, { asked = "level" }, hint = stringResource(R.string.not_sure)); Gap(8) }
            for (key in fields) {
                val figure = form.figures[key]
                val from = if (figure != null) source(key, figure) else stringResource(if (key in form.byTier) R.string.by_level else R.string.check_contract)
                Pick(label(meta.fields.getValue(key)), figure?.let(meta::text).orEmpty(), { asked = "figure $key" }, hint = "–", small = from)
                Gap(8)
                if (key == AccountForm.YEARLY_FEE) { Pick(stringResource(R.string.month_charged), if (form.feeMonth == 0) "" else monthName(form.feeMonth), { asked = "month" }, hint = stringResource(R.string.not_sure)); Gap(8) }
            }
            if (card && form.product != "islamic_card" && seesRiba) Words(stringResource(R.string.card_interest_text), 14, 500, shades.sub, Modifier.padding(4.dp, 4.dp), line = 20)
            Gap(8)
        }
    }

    val close = { asked = "" }
    val what = asked.substringAfter(' ')
    when (asked.substringBefore(' ')) {
        "limit" -> AskNumber(stringResource(R.string.credit_limit), form.limit?.takeIf { it.signum() > 0 }, close) { form = form.copy(limit = it) }
        "balance" -> AskNumber(stringResource(R.string.balance_today), form.balance, close, Accepts(negative = true), form.currency) { form = form.copy(balance = it) }
        "currency" -> OneCurrency(stringResource(R.string.currency), currencies, form.currency.ifEmpty { Money.main }, close) { form = form.copy(currency = if (it == Money.main) "" else it, rate = null) }
        "rate" -> RateSheet(form.currency, form.rate, currencies?.find(form.currency)?.rate, close) { form = form.copy(rate = it) }
        "day" -> OneOf(stringResource(R.string.statement_day), stringResource(R.string.statement_day_text), listOf(0 to stringResource(R.string.usual_day)) + (1..31).map { it to "$it" }, form.cutoff, close) { form = form.copy(cutoff = it) }
        "month" -> OneOf(stringResource(R.string.month_charged), "", listOf(0 to stringResource(R.string.not_sure)) + (1..12).map { it to monthName(it) }, form.feeMonth, close) { form = form.copy(feeMonth = it) }
        "level" -> OneOf(stringResource(if (card) R.string.which_card_level else R.string.which_account_level), "", listOf("" to stringResource(R.string.not_sure)) + form.tiers.map { it to it }, form.tier, close) { tier ->
            val (bank, product) = form.bank.orEmpty() to form.product.orEmpty()
            doing.go({ terms(bank, product, tier) }) { if (form.bank == bank) form = form.copy(tier = tier).told(it, follow = true) }
        }
        "figure" -> meta.fields[what]?.let { field -> FigureSheet(what, field, meta, form, close) { value, unit -> form = form.set(what, value, unit) } }
        "number" -> NumberSheet(what, card, form, account, all.persons, close, { form = form.without(what) }) { digits, user -> form = form.use(digits, user) }
    }
}

/** What one of another currency is in the main one. Left empty, the published rate counts, every day anew. */
@Composable
fun RateSheet(currency: String, rate: BigDecimal?, published: BigDecimal?, onClose: () -> Unit, onDone: (BigDecimal?) -> Unit) {
    val sum = rememberSum(rate ?: published, Accepts(min = BigDecimal("0.0001"), places = 4))
    AmountSheet(stringResource(R.string.what_one_is, currency, Money.main), "", sum, stringResource(R.string.done), rememberDoing(), onClose, needsServer = false, unit = Money.main, extras = {
        if (published != null) { QuietButton(stringResource(R.string.follow_published, published.toPlainString()), { onDone(null); onClose() }, Modifier.fillMaxWidth()); Gap(12) }
    }) { onDone(it); onClose() }
}

@Composable
private fun label(field: BankField) = if (field.riba && seesRiba) "${field.label} · ربا" else field.label

@Composable
private fun monthName(month: Int): String = LocalWallet.current.today().let { days.month(YearMonth.of(it.year, month), it) }

/** 0 stands for the bank's usual day. */
@Composable
fun dayText(day: Int): String = if (day == 0) stringResource(R.string.usual_day) else stringResource(R.string.day_of_month, day)

/** Which bank: looked for in English or Arabic. */
@Composable
private fun WhichBank(meta: Banks, card: Boolean, onBack: () -> Unit, doing: Doing, online: Boolean, onPick: (String) -> Unit) {
    val typed = rememberTextFieldState()
    val found = remember(meta, card, typed.text.toString()) { meta.search(typed.text.toString(), card) }
    Page(stringResource(R.string.which_bank), onBack, Modifier.imePadding(), scroll = false, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Abreast(Modifier.padding(vertical = 10.dp)) {
            QuietButton(stringResource(R.string.other_bank), { onPick(AccountForm.OTHER) }, enabled = online && !doing.busy)
            QuietButton(stringResource(R.string.skip), { onPick("") }, enabled = !doing.busy)
        }
    }) {
        Field(typed, stringResource(R.string.search_banks), keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (found.isEmpty()) item("none") { Words(stringResource(R.string.no_such_bank), 16, 500, shades.sub, Modifier.padding(4.dp), line = 23) }
            items(found, key = { it.code }) { bank ->
                Item(bank.nameEn, listOf(bank.nameAr, if (bank.islamic) stringResource(R.string.islamic_bank) else "").filter { it.isNotEmpty() }.joinToString("\n"), modifier = Modifier.animateItem(), onClick = { if (online && !doing.busy) onPick(bank.code) }) { Mark(bank, card) }
            }
        }
    }
}

/** The bank and kind that were picked, and the way to pick them again. */
@Composable
private fun ItsBank(form: AccountForm, meta: Banks, card: Boolean, onChange: () -> Unit) = Panel(Modifier.fillMaxWidth(), PaddingValues(14.dp, 10.dp), onChange) {
    val bank = meta.find(form.bank)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (!form.bank.isNullOrEmpty()) Mark(bank, card)
        Beside({ Words(stringResource(if (form.bank.isNullOrEmpty()) R.string.choose_a_bank else R.string.change), 15, 700, shades.word) }, Modifier.weight(1f), middle = true) {
            if (form.bank.isNullOrEmpty()) Words(stringResource(R.string.tell_bank_text), 15, 500, shades.sub, line = 21)
            else Column {
                Words(bank?.nameEn ?: stringResource(R.string.other_bank), 15, 700, line = 21)
                val more = listOf(meta.product(card, form.product), if (bank?.islamic == true) stringResource(R.string.islamic_bank) else "").filter { it.isNotEmpty() }.joinToString(", ")
                if (more.isNotEmpty()) Words(more, 13, 500, shades.sub, line = 18)
            }
        }
    }
}

/** One of several, picked with one tap. */
@Composable
fun <T> OneOf(title: String, text: String, all: List<Pair<T, String>>, picked: T, onClose: () -> Unit, foot: (@Composable ColumnScope.() -> Unit)? = null, onPick: (T) -> Unit) =
    Sheet(onClose, title, text, foot, stays = true) { Choices("", all, picked) { onPick(it); if (foot == null) onClose() } }

/** One figure of the bank: what it publishes, or what the person's contract says. */
@Composable
private fun FigureSheet(key: String, field: BankField, meta: Banks, form: AccountForm, onClose: () -> Unit, onDone: (BigDecimal?, String) -> Unit) {
    val figure = form.figures[key]
    val open = rememberBrowser()
    val go = LocalGo.current
    var unit by rememberSaveable { mutableStateOf(figure?.unit ?: field.units[0]) }
    val sum = rememberSum(figure?.value, Accepts(min = if (field.positive) BigDecimal("0.01") else BigDecimal.ZERO, whole = unit == "days"))
    val percent = unit.startsWith("percent")
    val most = if (percent) field.max.min(BigDecimal(100)) else field.max
    val value = sum.value.value
    val over = value != null && value > most
    val short = when { percent -> "%"; unit == "days" -> meta.units[unit].orEmpty(); else -> "" }
    AmountSheet(label(field), if (figure != null) source(key, figure) else "", sum, stringResource(R.string.done), rememberDoing(), onClose, needsServer = false, enabled = !over, unit = short, small = true,
        line = when { over -> stringResource(R.string.no_more_than, if (short.isEmpty()) Money.egp(most) else "${Money.plain(most)}\u00A0$short"); field.units.size == 1 && meta.units[unit] != short -> meta.units[unit].orEmpty(); else -> "" },
        extras = {
            if (field.units.size > 1) Choices("", field.units.map { it to meta.units[it].orEmpty().ifEmpty { it } }, unit, row = true) { unit = it }
            if (figure != null) Abreast(Modifier.padding(bottom = 12.dp)) {
                if (figure.sourceUrl.isNotEmpty()) QuietButton(stringResource(R.string.see_source), { open(figure.sourceUrl) })
                QuietButton(stringResource(R.string.leave_empty), { onDone(null, unit); onClose() })
            }
            if (field.riba && seesRiba) QuietButton(stringResource(R.string.about_interest), { onClose(); go(Place.AboutInterest) }, Modifier.fillMaxWidth().padding(bottom = 12.dp), Icons.info)
        }) { onDone(it, unit); onClose() }
}

/** One number that the bank writes in its messages, and who uses the card behind it. [digits] is empty for a new one. */
@Composable
private fun NumberSheet(digits: String, card: Boolean, form: AccountForm, account: Account?, persons: List<Who>, onClose: () -> Unit, onRemove: () -> Unit, onDone: (String, User) -> Unit) {
    val before = form.users[digits] ?: User()
    val text = rememberTextFieldState(digits)
    val label = rememberTextFieldState(before.label)
    var uid by rememberSaveable { mutableStateOf(before.uid) }
    var earlier by rememberSaveable { mutableStateOf(before.earlier) }
    val number = Money.western(text.text.toString()).filter { it in '0'..'9' }
    val saved = account?.holders?.find { it.digits == number }
    // Whoever has it now stays in the list, also when they were archived since.
    val all = persons + listOfNotNull(saved?.takeIf { s -> persons.none { it.uid == s.uid } }?.let { Who(it.uid, it.fullName.ifEmpty { it.uid }, true) })
    val who = all.find { it.uid == uid }
    val open = account?.unclaimed?.get(number)?.takeIf { who != null && it.count > 0 }
    val named = who?.let { stringResource(R.string.card_of, firstName(it.fullName)) }.orEmpty()
    val names = all.associate { it.uid to stringResource(R.string.card_of, firstName(it.fullName)) }
    Sheet(onClose, if (digits.isEmpty()) stringResource(R.string.add_a_number) else "•$digits") {
        if (digits.isEmpty()) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Field(text, stringResource(R.string.last_digits), Modifier.focusRequester(focus), KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), limit = 6, hint = "1234")
            Gap(14)
        }
        if (all.isEmpty()) Words(stringResource(R.string.user_text_none), 14, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 12.dp), line = 20)
        else {
            Choices(stringResource(if (card) R.string.whose_card else R.string.who_uses_number), listOf("" to stringResource(R.string.me)) + all.map { it.uid to if (it.isArchived) stringResource(R.string.name_archived, it.fullName) else it.fullName }, uid) { picked ->
                if (picked.isNotEmpty() && label.text.let { it.isBlank() || it.toString() == names[uid] }) label.setTextAndPlaceCursorAtEnd(names[picked].orEmpty())
                uid = picked
                earlier = picked.isNotEmpty() && picked != saved?.uid
            }
            Words(stringResource(if (card) R.string.user_text_card else R.string.user_text_bank), 13, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 12.dp), line = 18)
        }
        if (who != null) {
            Field(label, stringResource(R.string.user_card_name), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), limit = 40, hint = named)
            Gap(8)
            if (open != null) { ToggleRow(pluralStringResource(R.plurals.earlier_charges, open.count, open.count, Money.egp(open.total), firstName(who.fullName)), earlier, { earlier = it }); Gap(8) }
        }
        MainButton(stringResource(R.string.done), { onDone(number, User(uid, label.text.toString().trim(), earlier && open != null)); onClose() }, enabled = number.length in 3..6)
        if (digits.isNotEmpty()) QuietButton(stringResource(R.string.remove_number), { onRemove(); onClose() }, Modifier.fillMaxWidth().padding(top = 8.dp), Icons.trash)
    }
}

package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Account
import com.alphaassets.core.AccountForm
import com.alphaassets.core.Accounts
import com.alphaassets.core.Bank
import com.alphaassets.core.BankAccount
import com.alphaassets.core.BankFees
import com.alphaassets.core.Banks
import com.alphaassets.core.CreditCard
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Days
import com.alphaassets.core.ExpectedFee
import com.alphaassets.core.Figure
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.SavingsNote
import com.alphaassets.core.TakenFee
import com.alphaassets.core.body
import com.alphaassets.core.fieldsOf
import com.alphaassets.core.held
import com.alphaassets.core.text
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.UpTo
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** Every bank account and credit card, and the fees their banks are about to take. */
@Composable
fun AccountsPage(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val shown = known<Accounts>(Paths.ACCOUNTS)
    val fees = known<BankFees>(Paths.BANK_FEES).value ?: BankFees()
    val doing = rememberDoing()
    var took by remember { mutableStateOf<ExpectedFee?>(null) }
    var taken by remember { mutableStateOf<TakenFee?>(null) }
    val hide = balanceHidden()
    val banks = shown.value?.banks.orEmpty().filterNot { it.unused }
    val cards = shown.value?.cards.orEmpty().filterNot { it.unused }
    ListPage(stringResource(R.string.accounts), shown, listOf(Paths.ACCOUNTS, Paths.BANK_FEES), onBack, { Plus(stringResource(R.string.add_bank_account)) { go(Place.Account(card = false)) } }) {
        if (hide) item("hidden") { HiddenNote() }
        item("banks") { Title(stringResource(R.string.bank_accounts)) }
        if (banks.isEmpty()) item("no bank") { Words(stringResource(R.string.no_bank_account), 16, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 23) }
        items(banks, key = { it.id }) { One(it, it.balance.takeUnless { hide }, listOf(about(it), if (hide) "" else worth(it.currency, it.inMain), if (it.countsInDisc) "" else stringResource(R.string.not_in_free)).filter { line -> line.isNotEmpty() }.joinToString("\n"), it.belowMin?.text.orEmpty().takeUnless { hide }.orEmpty(), Modifier.animateItem()) { go(Place.Bank(it.id)) } }
        item("add bank") { QuietButton(stringResource(R.string.add_bank_account), { go(Place.Account(card = false)) }, Modifier.fillMaxWidth(), Icons.plus, enabled = online) }
        item("cards") { Title(stringResource(R.string.credit_cards)) }
        if (cards.isEmpty()) item("no card") { Words(stringResource(R.string.no_credit_card), 16, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 23) }
        items(cards, key = { it.id }) { card ->
            One(card, card.available, stringResource(R.string.left_of, Money.amount(card.creditLimit, 0)) + "\n" + stringResource(R.string.expected_on, cutoff(card), Money.amount(card.statementEstimate)), card.warning, Modifier.animateItem()) { go(Place.Card(card.id)) }
        }
        item("add card") { QuietButton(stringResource(R.string.add_credit_card), { go(Place.Account(card = true)) }, Modifier.fillMaxWidth(), Icons.plus, enabled = online) }
        if (fees.expected.isEmpty() && fees.recorded.isEmpty()) return@ListPage
        item("fees") { Title(stringResource(R.string.expected_fees)); Refusal(doing, Modifier.padding(vertical = 4.dp)) }
        items(fees.expected, key = { "${it.accountId} ${it.feeKey}" }) { fee ->
            Fee(fee, online && !doing.busy, Modifier.animateItem(), { took = fee }) {
                doing.go({ wallet.change("POST", "/api/bank-fees/budget", body("account_id" to fee.accountId, "fee_key" to fee.feeKey, "period" to fee.period)) }) { voice.say(res.getString(R.string.added_to_budget)) }
            }
        }
        item("fees text") { Words(stringResource(R.string.fees_text), 13, 500, shades.sub, Modifier.padding(4.dp, 2.dp), line = 18) }
        items(fees.recorded, key = { "taken ${it.id}" }) { Item(it.label, stringResource(R.string.fee_recorded, it.account, near(it.day)), Money.amount(it.amount), Modifier.animateItem(), { taken = it }) }
    }
    took?.let { BankTook(it) { took = null } }
    taken?.let {
        Recorded(it.label, "${it.account}, ${Money.egp(it.amount)}", "/api/bank-fees/${it.id}", stringResource(R.string.undo), stringResource(R.string.undo_fee), stringResource(R.string.undo_fee_text), stringResource(R.string.undone), Icons.undo) { taken = null }
    }
}

/** Its bank, its kind and its level, as far as they are known. */
@Composable
private fun about(account: Account): String = listOfNotNull(account.bank?.nameEn, account.productLabel, account.tier, stringResource(R.string.islamic_bank).takeIf { account.bank?.islamic == true }).filter { it.isNotEmpty() }.joinToString(", ")

@Composable
private fun One(account: Account, amount: BigDecimal?, sub: String, warning: String, modifier: Modifier, onOpen: () -> Unit) = Panel(modifier.fillMaxWidth(), PaddingValues(14.dp, 10.dp), onOpen) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Mark(account.bank, account is CreditCard)
        Beside({ Words(if (amount == null) stringResource(R.string.hidden) else if (account is BankAccount && account.foreign) Money.of(account.currency, amount) else Money.amount(amount), 16, 700, lines = 1) }, Modifier.weight(1f), middle = true) {
            Column {
                Words(account.name, 16, 700, line = 22, lines = 2)
                if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18)
            }
        }
    }
    for (note in listOf(warning, if (account.askBank) stringResource(R.string.which_bank_is_this) else "")) if (note.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
        Sign(Icons.info, 18, shades.word)
        Words(note, 13, 600, line = 18)
    }
}

/** The square with a bank's short name. */
@Composable
fun Mark(bank: Bank?, card: Boolean) = Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(shades.up).clearAndSetSemantics { }, Alignment.Center) {
    // A picture made of letters: it doesn't grow with the text. The bank's name next to it does.
    if (bank != null) UpTo(1f) { OneLine(bank.short, 13, 8, 800, shades.word, Modifier.padding(horizontal = 3.dp)) }
    else Sign(if (card) Icons.wallet else Icons.bank, 21, shades.word)
}

/** When the bank closes the card's month: 21 Jan, in 28 days */
@Composable
fun cutoff(card: CreditCard): String {
    val day = card.nextCutoff ?: return ""
    val left = Days.between(LocalWallet.current.today(), day)          // worked out again, because the answer may be from another day
    return listOfNotNull(days.short(day), when { left < 0 -> null; left == 0 -> stringResource(R.string.today_small); left == 1 -> stringResource(R.string.tomorrow_small); else -> pluralStringResource(R.plurals.in_days, left, left) }).joinToString(", ")
}

/** A fee the bank is about to take: into the budget, or recorded once it was taken. */
@Composable
private fun Fee(fee: ExpectedFee, can: Boolean, modifier: Modifier, onTook: () -> Unit, onBudget: () -> Unit) = Panel(modifier.fillMaxWidth(), PaddingValues(14.dp, 10.dp)) {
    Beside({ Words(Money.amount(fee.amount), 15, 700, lines = 1, line = 21) }, Modifier.fillMaxWidth()) {
        Column {
            Words(fee.label, 15, 700, line = 21)
            Words(fee.expectedBy?.let { stringResource(R.string.fee_by, fee.account, days.short(it, LocalWallet.current.today())) } ?: stringResource(R.string.fee_yearly, fee.account), 13, 500, shades.sub, line = 18)
        }
    }
    Abreast(Modifier.padding(top = 8.dp)) {
        if (fee.inBudget) Row(Modifier, Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Sign(Icons.check, 18, shades.word); Words(stringResource(R.string.in_your_budget), 14, 700, shades.sub) }
        else QuietButton(stringResource(R.string.add_to_budget), onBudget, fill = shades.up, enabled = can)
        if (fee.canRecord) QuietButton(stringResource(R.string.bank_took_it), onTook, fill = shades.up, enabled = can)
    }
}

@Composable
private fun BankTook(fee: ExpectedFee, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val done = stringResource(R.string.recorded)
    AmountSheet(stringResource(R.string.bank_took_it), "${fee.label}, ${fee.account}", rememberSum(fee.amount, Accepts(min = BigDecimal("0.01"))), stringResource(R.string.record), doing, onClose) { amount ->
        doing.go({ wallet.change("POST", "/api/bank-fees/charge", body("account_id" to fee.accountId, "fee_key" to fee.feeKey, "period" to fee.period, "amount" to amount)) }) { voice.say(done); onClose() }
    }
}

/** One bank account: what is in it, what can be done with it, and what is known about it. */
@Composable
fun BankPage(id: Int, onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Accounts>(Paths.ACCOUNTS)
    val dashboard = known<Dashboard>(Paths.DASHBOARD).value
    val banks = known<Banks>(Paths.BANKS).value
    var sheet by rememberSaveable { mutableStateOf("") }
    val account = shown.value?.banks?.find { it.id == id }
    val paycheck = stringResource(R.string.add_paycheck)
    val hide = balanceHidden()
    ListPage(account?.name.orEmpty(), shown, listOf(Paths.ACCOUNTS, Paths.DASHBOARD), onBack, { if (account != null) AccountMore(account, listOf(Option(paycheck, Icons.paycheck) { go(Place.Paycheck(id)) })) { sheet = "remove" } }) {
        if (account == null) return@ListPage
        item("card") {
            val daily = !account.foreign && !account.isSavings
            BigCard(if (account.foreign) stringResource(R.string.balance_in, account.currency) else stringResource(R.string.balance), if (account.isSavings) Icons.category("Savings") else Icons.bank, account.balance.takeUnless { hide },
                listOfNotNull(if (hide) stringResource(R.string.hidden) else if (!account.foreign) null else if (account.inMain == null) stringResource(R.string.no_rate_yet) else worth(account.currency, account.inMain), if (account.countsInDisc) null else stringResource(R.string.not_in_free),
                    account.lastVerified?.let { stringResource(R.string.checked, near(it)) } ?: stringResource(R.string.not_checked)).joinToString("\n"), listOfNotNull(
                Act(stringResource(R.string.new_balance)) { sheet = "balance" }, Act(stringResource(R.string.spend)) { go(Place.Add(account.held().key)) }.takeIf { daily },
                Act(stringResource(R.string.pay_a_card)) { sheet = "pay" }.takeIf { !account.foreign && dashboard?.cards?.any { !it.unused } == true }))
        }
        if (hide) item("hidden") { HiddenNote() }
        account.belowMin?.takeUnless { hide }?.let { low -> item("low") { Problem(low.text, Modifier.padding(top = 4.dp)) } }
        aboutAccount(account, banks) { go(Place.Account(false, id, pick = true)) }
        if (account.hotline.isNotEmpty()) item("call") { Hotline(account.hotline) }
        account.savingsNote?.let { note -> item("savings") { Interest(note) } }
    }
    val close = { sheet = "" }
    if (account != null) when (sheet) {
        "balance" -> NewBalance(account.held(), close)
        "pay" -> dashboard?.let { PayCard(it, null, close, bank = id) }
        "remove" -> Remove(account, close, onBack)
    }
}

/** What else can be done with an account. The main one stays: everything the app does needs one. */
@Composable
fun AccountMore(account: Account, more: List<Option> = emptyList(), onRemove: () -> Unit) {
    val go = LocalGo.current
    More(account.name, listOf(Option(stringResource(R.string.edit), Icons.edit) { go(Place.Account(account is CreditCard, account.id)) }) + more +
        listOfNotNull(Option(stringResource(R.string.remove), Icons.trash, onRemove).takeIf { !account.isPrimary }))
}

@Composable
fun Remove(account: Account, onClose: () -> Unit, onGone: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val done = stringResource(R.string.removed)
    Sure(stringResource(R.string.remove_name, account.name), stringResource(R.string.remove_account_text), stringResource(R.string.remove), doing, onClose) {
        doing.go({ wallet.change("DELETE", "/api/accounts/${account.id}") }) { voice.say(done); onClose(); onGone() }
    }
}

/** Its bank, the numbers in that bank's messages and who uses them, and what the bank charges. */
fun androidx.compose.foundation.lazy.LazyListScope.aboutAccount(account: Account, banks: Banks?, onBank: () -> Unit) {
    if (account.askBank) item("ask") {
        val online by LocalWallet.current.online.collectAsStateWithLifecycle()
        Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Words(stringResource(R.string.which_bank_is_this), 16, 700, line = 22)
            Words(stringResource(R.string.tell_bank_text), 14, 500, shades.sub, line = 20)
            Gap(10)
            QuietButton(stringResource(R.string.tell_bank), onBank, Modifier.fillMaxWidth(), Icons.bank, fill = shades.up, enabled = online)
        }
    }
    item("about") {
        Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            if (!account.bankCode.isNullOrEmpty()) Fact(stringResource(R.string.the_bank_name), account.bank?.nameEn ?: stringResource(R.string.other_bank), if (account.bank?.islamic == true) stringResource(R.string.islamic_bank) else "")
            if (account.productLabel.isNotEmpty()) Fact(stringResource(R.string.account_kind), account.productLabel)
            if (account.tier.isNotEmpty()) Fact(stringResource(R.string.account_level), account.tier)
            if (account.accountNumber.isNotEmpty()) Fact(stringResource(R.string.account_number), account.accountNumber)
            if (account is BankAccount && account.foreign) account.fxRate?.let { Fact(stringResource(R.string.one_is, account.currency), "${Money.main} ${it.stripTrailingZeros().toPlainString()}", stringResource(if (account.fxOwn) R.string.your_own_rate else R.string.published_rate)) }
            Fact(stringResource(R.string.numbers_in_sms), account.numbers.joinToString("  ") { "•$it" }.ifEmpty { stringResource(R.string.none) })
            for (one in account.holders.filter { it.digits in account.numbers }) {
                val name = one.fullName.ifEmpty { one.uid }.let { if (one.isArchived) stringResource(R.string.archived_in_debts, it) else it }
                Words(if (one.label.isEmpty()) stringResource(R.string.used_by, one.digits, name) else stringResource(R.string.used_by_named, one.digits, one.label, name), 13, 500, shades.sub, line = 18)
            }
            account.bank?.senders.orEmpty().ifEmpty { listOf(account.smsSender) }.filter { it.isNotEmpty() }.joinToString(", ").let { if (it.isNotEmpty()) Fact(stringResource(R.string.sms_come_from), it) }
        }
    }
    val known = banks?.fieldsOf(account is CreditCard, account.productType).orEmpty().mapNotNull { key -> account.figures[key]?.let { key to it } }
    if (banks != null && known.isNotEmpty()) item("terms") {
        Column { Title(stringResource(R.string.fees_and_limits)); Gap(4); Panel(Modifier.fillMaxWidth()) { for ((key, figure) in known) Fact(banks.fields.getValue(key).label, banks.text(figure), source(key, figure)) } }
    }
}

/** Where a figure comes from, how old it is, and how sure. */
@Composable
fun source(field: String, figure: Figure): String {
    if (!figure.published) return stringResource(R.string.your_figure)
    val day = days.known(figure.asOf)
    val bank = stringResource(if (figure.asOfKind == "retrieved") R.string.from_bank_read else R.string.from_bank_on, day)
    val from = when (figure.confidence) { "official" -> bank; "official_low" -> stringResource(R.string.hard_to_read, bank); "third_party" -> stringResource(R.string.from_site, day); "press" -> stringResource(R.string.from_news, day); else -> day }
    val (least, most) = figure.minValue to figure.maxValue
    val range = if (field == AccountForm.LATE_FEE && least != null && most != null) stringResource(R.string.at_least_most, Money.egp(least), Money.egp(most)) else ""
    return listOf("$from.", range, figure.note).filter { it.isNotEmpty() }.joinToString(" ")
}

/** What the web page says next to a savings account that pays interest, with its links. */
@Composable
fun Interest(note: SavingsNote) {
    val open = rememberBrowser()
    Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Words(if (seesRiba) "ربا: ${note.text}" else note.text, 14, 500, line = 21)
        note.links.forEach { QuietButton(it.label, { open(it.url) }, Modifier.fillMaxWidth().padding(top = 8.dp), fill = shades.up) }
    }
}

package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable data class BankMessages(
    val pending: List<Message> = emptyList(), val applied: List<Message> = emptyList(), val ignored: List<Message> = emptyList(), val accounts: List<SmsAccount> = emptyList(),
    val persons: List<Who> = emptyList(), val reader: ReaderState = ReaderState(), val newestEventAt: String = "")
@Serializable data class SmsAccount(val id: Int, val kind: String, val name: String, val smsDigits: String = "")
@Serializable data class ReaderState(val state: String = "", val queued: Int = 0, val enabled: Boolean = true)

@Serializable data class Message(
    val id: Int, val kind: String, val kindLabel: String = "", val status: String, val direction: String = "none", val title: String = "", val name: String = "", val amount: Amount? = null,
    val currency: String = "EGP", val accountId: Int? = null, val accountKind: String = "", val accountName: String = "", val digits: String = "", val bank: String = "",
    val eventAt: String = "", val receivedAt: String = "", val rawText: String = "", val reason: String = "", /** [reason] only says what the question says as well. */ val plain: Boolean = false, val askWhose: Boolean = false, val checkReading: Boolean = false,
    val choices: List<NumberChoice> = emptyList(), val digitChoices: List<String> = emptyList(), val suggestUid: String = "", val older: Boolean = false, /** "queued": the server still has to read it. */ val readerState: String = "", val tags: List<String> = emptyList(),
    val bankBalance: Amount? = null, val cardAvailable: Amount? = null, val bankPreview: BankPreview? = null, val cardPreview: CardPreview? = null, val holder: Holder? = null,
    val pair: Pair? = null, val fx: Fx? = null, val check: Check? = null, val differs: String = "", /** The bill it was matched with doesn't fit its price or day. */ val subDoubt: Boolean = false, val result: Result = Result(),
    /** The currency of the account it is about. */ val unit: String = "", /** Charged in another currency than that. An older server doesn't say. */ @SerialName("foreign") val charged: Boolean? = null,
    /** What InstaPay takes from the sender on top: the message doesn't say it. */ val fee: Amount = BigDecimal.ZERO, /** InstaPay only: what the transfer is probably about. */ val suggest: Suggestion? = null) {

    @Serializable data class NumberChoice(val text: String, val value: Amount? = null, val balance: Boolean = false)
    @Serializable data class BankPreview(val before: Amount, val after: Amount, val included: Boolean = false, val figure: Boolean = false, val bankName: String = "")
    @Serializable data class CardPreview(val included: Boolean = false, val verified: Day = null)
    /** [about]: debt, none or own, and empty when nothing points to one. [people]: everyone, the likeliest first. [typed]: who has this very transfer in Debts already. */
    @Serializable data class Suggestion(val about: String = "", val uid: String = "", val why: String = "", val people: List<String> = emptyList(), val typed: List<String> = emptyList(),
        /** What a sent transfer can pay, and which of it this one probably does. */ val bills: List<OpenBill> = emptyList(), val bill: Int? = null)
    @Serializable data class OpenBill(val id: Int, val name: String, val left: Amount = BigDecimal.ZERO)
    @Serializable data class Holder(val name: String, val label: String = "", val charge: Boolean = true)
    @Serializable data class Pair(val id: Int, val status: String = "", val kindLabel: String = "", val accountName: String = "", val eventAt: String = "")
    @Serializable data class Fx(val currency: String = "", val total: Amount? = null, val rate: Amount? = null, val rateDay: Day = null, val feePercent: Amount? = null, val estimated: Boolean = false)
    @Serializable data class Check(val bankSays: Amount? = null, val appHas: Amount? = null, val auto: Boolean = false, val matched: Boolean = false, val explainedBy: Int? = null,
        val fxOpen: Boolean = false, val waiting: Int? = null)
    @Serializable data class Result(
        val amount: Amount? = null, val before: Amount? = null, val after: Amount? = null, val included: Boolean = false, val figure: Boolean = false, val verified: String = "",
        val availableBefore: Amount? = null, val availableAfter: Amount? = null, val pairedWith: Int? = null, val explains: Int? = null, val bankMoved: Boolean? = null, val bankId: Int? = null,
        val bankBefore: Amount? = null, val bankAfter: Amount? = null, val selfTransfer: Boolean = false, val linked: Linked? = null, val person: Payer? = null, val debtExisting: Flag = false,
        val fromPerson: Payer? = null, val holder: Holder? = null, val holderDebtExisting: Flag = false, val subName: String = "", val subChecked: Boolean = false,
        val subAlreadyPaid: Boolean = false, val subItemId: Int? = null, val subUpdate: SubUpdate? = null, /** A bill this may have paid: the app asks. */ val subMaybe: Bill? = null, /** The certificate whose interest this is. */ val certificate: OfCertificate? = null,
        /** What the person said an InstaPay transfer is about; empty on those recorded before the app asked. */ val about: String = "", val fee: Amount = BigDecimal.ZERO, /** What it paid back, and what it made into a new debt. */ val debtPaid: Amount? = null, val debtNew: Amount? = null)
    @Serializable data class Bill(val id: Int, val name: String = "")
    @Serializable data class OfCertificate(val id: Int, val name: String)
    @Serializable data class Linked(val digits: String = "", val account: String = "", val why: String = "")
    @Serializable data class Payer(val name: String, val owed: Amount? = null, val auto: Boolean = false)
    @Serializable data class SubUpdate(val amountOld: Amount? = null, val amountNew: Amount? = null, val dayOld: Int = 0, val dayNew: Int = 0, val done: Boolean = false)

    /** When it happened, as the bank wrote it; without that, when it came in. */
    val stamp: String get() = eventAt.ifEmpty { receivedAt }
    val foreign: Boolean get() = charged ?: (currency.isNotEmpty() && currency != "EGP")
    /** What it comes to in the account's own currency, once that is known. */
    val inPounds: BigDecimal? get() = if (status == "applied") result.amount ?: amount.takeIf { !foreign } else if (foreign) fx?.total else amount
    /** An amount of the account it is about. */
    fun money(value: BigDecimal): String = Money.of(unit.ifEmpty { Money.main }, value)
    /** An InstaPay transfer: never recorded before the person said what it is about. */
    val transfer: Boolean get() = kind == "instapay_in" || kind == "instapay_out"
    /** What is unusual about it, or has to be known before it is recorded. */
    val odd: String get() = if (plain) "" else reason
    val movesMoney: Boolean get() = kind !in NOTHING
    val estimated: Boolean get() = foreign && fx?.estimated == true
    /** What the card had left right after this: the bank's own figure when the card was set to it. */
    val left: BigDecimal? get() = check?.takeIf { it.matched && it.explainedBy == null }?.bankSays ?: result.availableAfter

    companion object { const val DEBT = "debt"; const val BILL = "bill"; const val NO_DEBT = "none"; const val OWN = "own"; private val NOTHING = setOf("ad", "notice", "unknown") }
}

/** As in a conversation: the oldest first, and those of the same minute in the order they came in. */
fun List<Message>.oldestFirst(): List<Message> = sortedWith(compareBy(Message::stamp, Message::id))

/** What the person can answer now, the oldest first. One that is still being read can't be asked about yet. */
fun BankMessages.questions(): List<Message> = pending.filterNot { it.kind == "unknown" && it.readerState == "queued" }.oldestFirst()

/** The one thing to ask about a waiting message. When there is nothing left to ask, it can be recorded. */
enum class Ask { WHICH_ACCOUNT, WHOSE_CARD, HOW_MUCH, WHAT_FOR, WITH_WHOM, WHICH_BILL, THE_REST, IS_IT_RIGHT, WHAT_IS_IT, RECORD }

/** What the person answered so far about one message. */
@Serializable
data class Given(
    val account: Int? = null, val holder: String? = null, val amount: Amount? = null,
    /** What an InstaPay transfer is about: debt (with whom), bill (which), own, or none, with a few words for what it was. */ val bill: Int? = null, val words: String? = null, val about: String? = null, val uid: String? = null, /** What is more than the debt: debt (owed the other way now) or none. */ val rest: String? = null,
    /** "It already shows this": null leaves what the server thinks. */
    val already: Boolean? = null, val bankAlready: Boolean? = null)

/** Where the questions start: with the likely answer of an InstaPay transfer and the estimate of a foreign charge, which the person still has to confirm. */
fun Message.start(): Given {
    val about = suggest?.let { if (it.bill != null) Message.BILL else it.about.ifEmpty { null } }
    return Given(about = about, uid = suggest?.uid?.takeIf { about == Message.DEBT }, bill = suggest?.bill, amount = fx?.total?.takeIf { foreign })
}

/** What a transfer does to the debt with [who]. [amount]: what stays open, what is new, or what is more than the debt. */
data class Settles(val how: How, val amount: BigDecimal = BigDecimal.ZERO) { enum class How { TYPED, NEW, ALL, PART, MORE } }

fun Message.settles(who: Who): Settles {
    val sent = inPounds ?: BigDecimal.ZERO
    val open = (if (direction == "in") who.balance else who.balance.negate()).max(BigDecimal.ZERO)
    return when {
        who.uid in suggest?.typed.orEmpty() -> Settles(Settles.How.TYPED)
        open.signum() == 0 -> Settles(Settles.How.NEW, sent)
        sent > open -> Settles(Settles.How.MORE, sent - open)
        sent.compareTo(open) == 0 -> Settles(Settles.How.ALL)
        else -> Settles(Settles.How.PART, open - sent)
    }
}

fun Message.ask(given: Given, people: List<Who> = emptyList()): Ask = when {
    kind == "unknown" -> Ask.WHAT_IS_IT
    checkReading && accountId == null && given.account == null -> Ask.IS_IT_RIGHT
    accountId == null && given.account == null -> Ask.WHICH_ACCOUNT
    accountId == null && askWhose && given.holder == null -> Ask.WHOSE_CARD
    foreign && given.amount == null -> Ask.HOW_MUCH
    transfer && given.about == null -> Ask.WHAT_FOR
    transfer && given.about == Message.BILL && given.bill == null -> Ask.WHICH_BILL
    transfer && given.about == Message.DEBT && given.uid == null -> Ask.WITH_WHOM
    transfer && given.about == Message.DEBT && given.rest == null && people.find { it.uid == given.uid }?.let { settles(it).how } == Settles.How.MORE -> Ask.THE_REST
    checkReading -> Ask.IS_IT_RIGHT
    else -> Ask.RECORD
}

/** What `apply` needs, exactly as the web page sends it. */
fun Message.applyBody(given: Given): JsonObject {
    val fields = mutableListOf<kotlin.Pair<String, Any?>>()
    if (accountId == null && given.account != null) {
        fields += "account_id" to given.account
        fields += "remember" to true
        if (!given.holder.isNullOrEmpty()) fields += "holder_uid" to given.holder
    }
    if (foreign && given.amount != null) fields += "amount" to given.amount
    if (transfer) {
        fields += "about" to given.about
        if (given.about == Message.BILL) fields += "bill_id" to given.bill
        if (given.about == Message.NO_DEBT && !given.words.isNullOrBlank()) fields += "words" to given.words
        if (given.about == Message.DEBT) { fields += "uid" to given.uid; if (given.rest != null) fields += "extra" to given.rest }
    }
    val card = cardPreview?.let { given.already ?: it.included }
    val bankSide = bankPreview?.let { (if (kind == "card_payment") given.bankAlready else given.already) ?: it.included }
    if (kind == "card_payment") {
        if (card != null) fields += "already" to card
        if (bankSide != null) fields += "bank_already" to bankSide
    } else (card ?: bankSide)?.let { fields += "already" to it }
    return body(*fields.toTypedArray())
}

/** What recording it does to the bank account. Never the balance itself: while a message waits, nobody knows it. */
enum class Moves { HAD_IT, SET_TO_BANK, UP, DOWN }

fun Message.moves(already: Boolean): Moves = when {
    already -> Moves.HAD_IT
    bankPreview?.figure == true && bankBalance != null -> Moves.SET_TO_BANK
    direction == "in" -> Moves.UP
    else -> Moves.DOWN
}

/** Every sentence a recorded message can say. The words are in the app's strings, the choice is the web page's effectLines(). */
enum class Say {
    PAIRED, LINKED, AVAILABLE_MOVED, REAL_AMOUNT_USED, ESTIMATE, COUNTED_ONCE, LIMIT_HAD_IT, LIMIT_HAD_IT_SINCE, LATER_ONE_COUNTS, SET_WITH_FEE, MATCHED_BANK, FOREIGN_OPEN, BANK_DIFFERS, BANK_DIFFERS_WAITING,
    BANK_MOVED, BANK_BY_PAIR, BANK_BY_TRANSFER, STAYED, SET_TO_BANK, MOVED, HAD_IT, HIDDEN, SELF_TRANSFER, FEE, DEBT_WAS_THERE, PAID_BACK, PAID_YOU, YOU_PAID, YOU_OWE, OWES_YOU, IN_DEBTS, OWED_NOTHING, HOLDER_WAS_THERE, HOLDER_ADDED, HOLDER_TAKEN,
    BILL_PAID, BILL_WAS_PAID, BILL_UPDATED, BILL_DAY_DIFFERS, BILL_DIFFERS, BILL_DOUBT, BILL_MAYBE, CASH_OUT, READER_DIFFERS, INTEREST
}

enum class Fix { REAL_AMOUNT, USE_BANK_FIGURE, UPDATE_BILL, IT_IS_RIGHT, PAID_THIS_BILL, NOT_THIS_BILL }

/** [other]: a second answer next to [fix]. */
data class Line(val say: Say, val words: List<String> = emptyList(), val fix: Fix? = null, val other: Fix? = null) {
    /** It waits for the person. A bill that was simply marked paid doesn't, though it can be taken back. */
    val asks: Boolean get() = fix != null && say != Say.BILL_PAID && say != Say.BILL_WAS_PAID
}

/** [hide]: another message waits, so no balance is said. */
fun Message.effects(accounts: List<SmsAccount>, hide: Boolean = false): List<Line> = buildList {
    val r = result
    fun say(what: Say, vararg words: String, fix: Fix? = null) { add(Line(what, words.toList(), fix)) }
    fun egp(value: BigDecimal?) = value?.let(::money) ?: "–"
    if (r.pairedWith != null) say(Say.PAIRED)
    r.linked?.let { say(Say.LINKED, it.digits, it.account, it.why) }
    if (kind in setOf("card_charge", "card_refund") && r.availableAfter != null) say(Say.AVAILABLE_MOVED, accountName, egp(r.availableBefore), egp(r.availableAfter))
    if (foreign && fx != null) {
        val charged = amount?.let { Money.of(currency, it) } ?: "$currency –"
        if (fx.estimated) say(Say.ESTIMATE, charged, egp(r.amount ?: fx.total), fix = Fix.REAL_AMOUNT) else say(Say.REAL_AMOUNT_USED, charged)
    }
    if (r.explains != null) say(Say.COUNTED_ONCE)
    if (accountKind == "card" && r.included) if (r.verified.isEmpty()) say(Say.LIMIT_HAD_IT, accountName) else say(Say.LIMIT_HAD_IT_SINCE, accountName, r.verified)
    check?.let { c ->
        when {
            c.matched && c.explainedBy != null -> say(Say.LATER_ONE_COUNTS)
            c.matched && c.auto && c.appHas != null -> say(Say.SET_WITH_FEE, egp(c.bankSays), egp(c.appHas))
            c.matched -> say(Say.MATCHED_BANK, egp(c.bankSays))
            c.fxOpen -> say(Say.FOREIGN_OPEN, egp(c.bankSays), egp(c.appHas))
            (c.waiting ?: 0) > 0 -> say(Say.BANK_DIFFERS_WAITING, egp(c.bankSays), egp(c.appHas), fix = Fix.USE_BANK_FIGURE)
            else -> say(Say.BANK_DIFFERS, egp(c.bankSays), egp(c.appHas), fix = Fix.USE_BANK_FIGURE)
        }
    }
    if (kind == "card_payment" && r.bankMoved != null) {
        val bank = accounts.find { it.id == r.bankId }?.name.orEmpty()
        when { r.bankMoved && hide -> say(Say.HIDDEN, bank); r.bankMoved -> say(Say.BANK_MOVED, bank, egp(r.bankBefore), egp(r.bankAfter)); pair != null -> say(Say.BANK_BY_PAIR, bank); else -> say(Say.BANK_BY_TRANSFER) }
    }
    if (r.before != null && r.after != null) when {
        hide -> say(if (r.included) Say.HAD_IT else Say.HIDDEN, accountName)
        r.included -> say(Say.STAYED, accountName, egp(r.before))
        r.figure -> say(Say.SET_TO_BANK, accountName, egp(r.before), egp(r.after))
        else -> say(Say.MOVED, accountName, egp(r.before), egp(r.after))
    }
    if (r.fee.signum() > 0) say(Say.FEE, egp(r.fee))
    if (r.selfTransfer) say(Say.SELF_TRANSFER)
    r.person?.let { if (r.debtExisting) say(Say.DEBT_WAS_THERE, it.name) else if (r.about == Message.DEBT) {
        r.debtPaid?.let { paid -> say(if (direction == "in") Say.PAID_YOU else Say.YOU_PAID, it.name, egp(paid)) }
        r.debtNew?.let { more -> say(if (direction == "in") Say.YOU_OWE else Say.OWES_YOU, it.name, egp(more)) }
    } else if (it.auto) say(Say.PAID_BACK, it.name, egp(amount), egp(it.owed)) else say(Say.IN_DEBTS, it.name) }
    r.fromPerson?.let { say(Say.OWED_NOTHING, it.name) }
    r.holder?.let { if (r.holderDebtExisting) say(Say.HOLDER_WAS_THERE, it.name) else if (it.charge) say(Say.HOLDER_ADDED, it.name, it.label) else say(Say.HOLDER_TAKEN, it.name, it.label) }
    val notThis = Fix.NOT_THIS_BILL.takeIf { r.subItemId != null && r.about != Message.BILL }     // the person's own choice: Undo takes it back
    if (r.subChecked) say(Say.BILL_PAID, r.subName, fix = notThis.takeUnless { subDoubt })
    if (r.subAlreadyPaid) say(Say.BILL_WAS_PAID, r.subName, fix = notThis.takeUnless { subDoubt })
    if (subDoubt) say(Say.BILL_DOUBT, r.subName, fix = notThis)
    r.subMaybe?.let { add(Line(Say.BILL_MAYBE, listOf(it.name), Fix.PAID_THIS_BILL, Fix.NOT_THIS_BILL)) }
    r.subUpdate?.let { u ->
        val (old, new) = egp(u.amountOld) to egp(u.amountNew)
        when {
            u.done -> say(Say.BILL_UPDATED, r.subName, new, "${u.dayNew}")
            old == new -> say(Say.BILL_DAY_DIFFERS, r.subName, "${u.dayOld}", "${u.dayNew}", fix = Fix.UPDATE_BILL)
            else -> say(Say.BILL_DIFFERS, r.subName, old, new, "${u.dayNew}", fix = Fix.UPDATE_BILL)
        }
    }
    r.certificate?.let { say(Say.INTEREST, it.name) }
    if ("cash" in tags) say(Say.CASH_OUT)
    if (differs.isNotEmpty()) say(Say.READER_DIFFERS, differs, inPounds?.let(::money) ?: "–", fix = Fix.IT_IS_RIGHT)
}

/** Who a wallet's messages belong to and what they are, for the "What does it say?" sheet. */
val MESSAGE_KINDS = listOf("card_charge", "debit_card", "account_debit", "account_credit", "instapay_out", "instapay_in", "card_payment", "card_refund", "debit_card_refund", "notice")

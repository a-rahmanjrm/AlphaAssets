package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Everything that is owed over time: loans, financing, and balances that are carried from one month to the next. */
@Serializable data class Loans(
    val summary: LoanSummary, val plan: Payoff? = null, val banks: List<SpendingBank> = emptyList(), val cards: List<CardDebt> = emptyList(), val freeToSpend: Amount? = null, val period: Month = null, val today: Day = null) {
    val open get() = summary.loans.filter { it.open }
    val closed get() = summary.loans.filterNot { it.open }
    /** What is still to be paid on all of them this month. */
    val due: BigDecimal get() = open.sumOf { it.due }
    /** How far the slider for the extra money goes. */
    val most: BigDecimal get() = listOf(BigDecimal(5000), open.sumOf { it.payment }.up(), plan?.extra?.up() ?: BigDecimal.ZERO).max()

    private fun BigDecimal.up() = divide(BigDecimal(1000), 0, RoundingMode.CEILING) * BigDecimal(1000)
}
/** [monthlyDue]: how much of this month's payments Free to spend counts. */
@Serializable data class LoanSummary(val loans: List<Loan> = emptyList(), val totalOwed: Amount, val monthlyDue: Amount)
@Serializable data class CardDebt(val id: Int, val name: String, val owed: Amount, val mark: String = "")

@Serializable data class Loan(
    val id: Int, val name: String, val kind: String, val kindLabel: String = "", val method: String, val lender: String = "", /** The bank it shows, and the one that was picked for it. */ val mark: String = "", val bankIcon: String = "", val note: String = "", val status: String,
    val principal: Amount, val annualRate: Amount, val months: Int = 0, val payment: Amount, val monthlyFee: Amount, val upfrontFee: Amount, val lateInterest: Flag = false, val startDate: Day = null, val dueDay: Int = 1,
    val accountId: Int? = null, val cardId: Int? = null, val paidMonths: Int = 0, val openingBalance: Amount, /** Counted in Free to spend. */ val inDisc: Flag = false,
    /** What it costs was agreed at the start, so paying early saves nothing by itself. */ val fixed: Flag = false, val riba: Flag = false,
    val owed: Amount, val due: Amount, val dueDate: Day = null, /** What closes it now, this month's interest with it. */ val payoff: Amount, val paidThisMonth: Flag = false, val missed: List<Month> = emptyList(),
    val interestPaid: Amount, /** Null: there is no end to it. */ val interestLeft: Amount? = null, val monthInterest: Amount, val ends: Month = null, val neverEnds: Flag = false, val paymentBelowInterest: Flag = false,
    val apr: Amount? = null, /** What it really costs a year, with its fees and with interest on interest. */ val ear: Amount? = null, /** 0 to 100 */ val progress: Amount, val unexplainedExtra: Amount,
    val lastPayment: LoanPayment? = null, val duplicates: List<Twin> = emptyList()) {
    val open get() = status == "active"
    val sale get() = method == SALE
    /** A card's balance, or an account below zero. Free to spend has that already, and its money is recorded on its own page. */
    val carried get() = kind in CARRIED
    /** What goes every month, the fee with it. */
    val monthly: BigDecimal get() = payment + monthlyFee

    companion object {
        const val BANK = "bank"; const val CONSUMER = "consumer"; const val CARD = "card"; const val OVERDRAFT = "overdraft"; const val MURABAHA = "murabaha"; const val QARD = "qard"; const val OTHER = "other"
        const val REDUCING = "reducing"; const val FLAT = "flat"; const val REVOLVING = "revolving"; const val SALE = "sale"; const val FREE = "free"
        /** What a payment is: this month's, money on top of it, the one that closed it early, or no payment but the lender's own figure. */
        const val DUE = "due"; const val EXTRA = "extra"; const val SETTLE = "settle"; const val BALANCE = "balance"
        val CARRIED = setOf(CARD, OVERDRAFT)
        /** How each kind can be charged. The first is the usual way. */
        val METHODS = mapOf(BANK to listOf(REDUCING, FLAT, FREE), CONSUMER to listOf(FLAT, REDUCING, FREE), CARD to listOf(REVOLVING), OVERDRAFT to listOf(REVOLVING), MURABAHA to listOf(SALE), QARD to listOf(FREE),
            OTHER to listOf(REDUCING, FLAT, REVOLVING, FREE))
    }
}
@Serializable data class LoanPayment(
    val id: Int, val kind: String, val period: Month = null, val day: Day = null, val amount: Amount, val interest: Amount, val balance: Amount, /** What closing it early saved. */ val saved: Amount? = null,
    /** What went off a bank's balance with it. */ val tookBank: Amount, val note: String = "")
/** Something else in the app that looks like the same debt. */
@Serializable data class Twin(val where: String, val name: String, val amount: Amount, val href: String = "")

/** One debt in full: what was paid, newest first, what is ahead, and what it would grow to if nothing were paid. */
@Serializable data class LoanDetail(val loan: Loan, val history: List<LoanPayment> = emptyList(), val schedule: List<LoanMonth> = emptyList(), val growth: List<Growth> = emptyList(), /** What it costs a day. */ val perDay: Amount)
@Serializable data class LoanMonth(val period: Month = null, val payment: Amount, val interest: Amount, val fees: Amount, val balance: Amount)
@Serializable data class Growth(val years: Int, val owed: Amount)

/** What a form would come to. Nothing is saved yet. */
@Serializable data class Offer(val loan: Loan, val contract: Contract, val duplicates: List<Twin> = emptyList()) {
    /** The whole of it from the first day. Null where it never ends. */
    @Serializable data class Contract(val interest: Amount? = null, val fees: Amount? = null, val total: Amount? = null, val months: Int? = null)
}
/** Closing a debt now next to paying it to the end. [keepPaying] null: it never ends. */
@Serializable data class Settlement(val total: Amount, val keepPaying: Amount? = null, val saved: Amount? = null)

/** The way out: what so much extra a month does, and which debt gets it first. */
@Serializable data class Payoff(
    val extra: Amount, val strategy: String, val ribaFirst: Flag = false, val order: List<Turn> = emptyList(), /** Null: never. */ val months: Int? = null, val ends: Month = null, val baseMonths: Int? = null, val baseEnds: Month = null,
    val monthsSaved: Int? = null, val interestSaved: Amount? = null, val canSave: Flag = false, val nextStep: Step? = null, val milestones: List<Milestone> = emptyList()) {
    @Serializable data class Turn(val id: Int, val name: String, val ends: Month = null)
    /** The one thing to do now, in the server's words. [action]: pay, extra, raise, ask or plan. */
    @Serializable data class Step(val loanId: Int, val action: String, val text: String)
    @Serializable data class Milestone(val name: String, val done: Flag = false)
    fun same(extra: BigDecimal, strategy: String, ribaFirst: Boolean) = this.extra.compareTo(extra) == 0 && this.strategy == strategy && this.ribaFirst == ribaFirst
    companion object { const val DEAREST = "avalanche"; const val SMALLEST = "snowball" }
}

/** A debt while it is added or changed, by the web form's rules. What the chosen kind doesn't have stays here, so that a wrong tap loses nothing, but it isn't sent. */
@Serializable data class LoanTerms(
    val kind: String = Loan.BANK, val method: String = Loan.REDUCING, val principal: Amount? = null, val rate: Amount? = null, val profit: Amount? = null, val months: Int? = null, val payment: Amount? = null,
    val start: Day = null, val dueDay: Int? = null, val paid: Int? = null, val owed: Amount? = null, val upfront: Amount? = null, val fee: Amount? = null, val late: Boolean = false, /** Counted in Free to spend. */ val counts: Boolean = true,
    val bank: Int? = null, val card: Int? = null, /** This month's payment was made before it is added here. */ val thisMonth: Boolean = false) {
    val methods get() = Loan.METHODS[kind].orEmpty()
    val carried get() = kind in Loan.CARRIED
    val revolving get() = method == Loan.REVOLVING
    val hasRate get() = method != Loan.SALE && method != Loan.FREE
    /** By its own terms: interest on the debt, or interest for paying late. */
    val riba get() = late || hasRate && (rate?.signum() ?: 0) > 0

    /** Another kind, with its usual way of charging. A card brings what it owes along. */
    fun of(kind: String, cards: List<CardDebt>): LoanTerms = copy(kind = kind, method = Loan.METHODS.getValue(kind).first(), counts = kind !in Loan.CARRIED).let { if (kind == Loan.CARD && card == null) it.on(cards.firstOrNull()) else it }
    /** Whose bank's icon it shows when nothing written says which: the card's, or for a bank's own loan that of the account it is paid from (as features/loans.py). */
    fun from(all: Loans): String = when (kind) {
        Loan.CARD -> all.cards.find { it.id == card }?.mark
        Loan.BANK, Loan.MURABAHA, Loan.OVERDRAFT -> all.banks.find { it.id == bank }?.mark
        else -> null
    }.orEmpty()
    fun on(card: CardDebt?): LoanTerms = copy(card = card?.id, principal = card?.owed?.takeIf { it.signum() > 0 } ?: principal)

    /** Everything goes with it every time: what is left out would count as empty. */
    fun body(name: String, lender: String, note: String, adding: Boolean, icon: String = ""): JsonObject = JsonObject(body(
        "kind" to kind, "method" to method, "name" to name.trim(), "lender" to lender.trim(), "bank_icon" to icon.takeIf { kind != Loan.QARD }.orEmpty(), "note" to note.trim(), "principal" to principal, "annual_rate" to rate.takeIf { hasRate }, "profit" to profit.takeIf { method == Loan.SALE },
        "months" to months.takeUnless { revolving }, "payment" to payment, "start_date" to start, "due_day" to dueDay, "paid_months" to paid.takeUnless { revolving }, "owed_now" to owed, "upfront_fee" to upfront, "monthly_fee" to fee,
        "late_interest" to late, "in_disc" to counts, "account_id" to bank.takeUnless { carried }, "card_id" to card.takeIf { kind == Loan.CARD }) + if (adding) body("paid_this_month" to thisMonth) else emptyMap())

    companion object {
        fun of(loan: Loan): LoanTerms = LoanTerms(loan.kind, loan.method, loan.principal, loan.annualRate.some(), null, loan.months.takeIf { it > 0 }, loan.payment.some(), loan.startDate, loan.dueDay, loan.paidMonths.takeIf { it > 0 }, loan.openingBalance,
            loan.upfrontFee.some(), loan.monthlyFee.some(), loan.lateInterest, loan.inDisc, loan.accountId, loan.cardId)
        private fun BigDecimal.some() = takeIf { it.signum() != 0 }
    }
}

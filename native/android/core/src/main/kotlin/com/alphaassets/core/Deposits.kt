package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// The answers about currencies, certificates, the banks together and the full report. docs/modules/money.md describes them.

/** The main currency and the others there are. [locked]: amounts are recorded already, so another main currency would only rename them. */
@Serializable data class Currencies(
    val main: String = "EGP", /** What can be in a wallet of cash, the largest first. */ val notes: List<Amount> = emptyList(), val locked: Flag = false, val choices: List<Currency> = emptyList()) {
    fun find(code: String): Currency? = choices.find { it.code == code }
    /** What [amount] of another currency costs, by the published rate. Null while there is none. */
    fun cost(code: String, amount: BigDecimal): BigDecimal? = find(code)?.sellRate?.let { (amount * it).setScale(2, RoundingMode.HALF_UP) }
}
/** [rate]: what one of it is worth in the main currency; [sellRate]: what one of it costs. */
@Serializable data class Currency(val code: String, val name: String = "", val rate: Amount? = null, val sellRate: Amount? = null, val rateDay: Day = null, val rateFrom: String = "")

/** Up to three ways to hold [amount] in banknotes: the largest notes first, then without the largest, and so on. Empty: these notes can't make it. */
fun cashWays(amount: BigDecimal, notes: List<BigDecimal>): List<Map<String, Int>> {
    val ways = LinkedHashSet<Map<String, Int>>()
    val all = notes.filter { it.signum() > 0 }.sortedDescending()
    for (from in all.indices) {
        if (ways.size == 3 || amount.signum() <= 0) break
        var left = amount
        val way = LinkedHashMap<String, Int>()
        for (note in all.drop(from)) {
            val (count, rest) = left.divideAndRemainder(note)
            if (count.signum() > 0) { way[Money.plain(note)] = count.toInt(); left = rest }
        }
        if (left.signum() == 0 && way.values.sum() <= 60) ways += way
    }
    return ways.toList()
}

/** What the notes of [way] are together. */
fun cashOf(way: Map<String, Int>): BigDecimal = way.entries.sumOf { it.key.toBigDecimal() * it.value.toBigDecimal() }.setScale(2)

/** What a cash count shows once a newer answer is there: [says] for every note the person left alone since it was [filled], and their own number for the others. */
fun recount(shown: Map<String, Int>, filled: Map<String, Int>, says: Map<String, Int>): Map<String, Int> =
    shown.mapValues { (note, count) -> if (count == (filled[note] ?: 0)) says[note] ?: 0 else count }

/** A bank's certificates (CDs), those that run first. */
@Serializable data class Certificates(
    val certificates: List<Certificate> = emptyList(), val totals: CertificateTotals = CertificateTotals(), val today: Day = null, val main: String = "EGP",
    /** Only for whoever sees interest as riba. */ val about: SavingsNote? = null, val accounts: List<IntoAccount> = emptyList(), val currencies: List<String> = emptyList(),
    val payouts: List<Labeled> = emptyList(), val endings: List<Labeled> = emptyList(), /** What a paycheck gives, and what can come off the interest too. */ val donationPercent: Amount = BigDecimal.ZERO) {
    val running get() = certificates.filter { it.runs }
}
/** One of the server's own choices, and what it is called. */
@Serializable data class Labeled(val key: String, val label: String)
@Serializable data class CertificateTotals(
    val principal: Amount = BigDecimal.ZERO, val interestLeft: Amount = BigDecimal.ZERO, val interestReceived: Amount = BigDecimal.ZERO, val thisMonth: Brings = Brings(), val thisYear: Brings = Brings())
/** The interest of a month or a year: what came, what is still to come, and on which [days]. */
@Serializable data class Brings(val received: Amount = BigDecimal.ZERO, val toCome: Amount = BigDecimal.ZERO, val total: Amount = BigDecimal.ZERO, val days: List<Day> = emptyList())
@Serializable data class IntoAccount(val id: Int, val name: String, val currency: String = "EGP", /** Its messages already move the balance. */ val sms: Flag = false, val mark: String = "")
@Serializable data class Certificate(
    val id: Int, val name: String, val bank: String = "", /** The bank it shows, and the one that was picked for it. */ val mark: String = "", val bankIcon: String = "", val number: String = "", val accountId: Int? = null, val accountName: String = "", val currency: String = "EGP", val principal: Amount,
    /** In the main currency; null without a rate. */ val inMain: Amount? = null, /** One, or one for each year. */ val rates: List<Amount> = emptyList(), val rateNow: Amount? = null, val payout: String = "monthly", val payoutLabel: String = "",
    val termMonths: Int, val startedOn: Day = null, val atMaturity: String = ASK, val atMaturityLabel: String = "", val status: String = "active", val endedOn: String = "", val note: String = "",
    val payments: List<CertificatePayment> = emptyList(), val nextPayment: CertificatePayment? = null, val maturity: Day = null, val daysLeft: Int = 0, /** Its last day has come: the person says what happened to the money. */ val matured: Flag = false,
    val totalInterest: Amount, val interestReceived: Amount = BigDecimal.ZERO, val interestLeft: Amount = BigDecimal.ZERO, /** Payments that were due and aren't recorded. */ val overdue: Int = 0,
    /** Interest is due and goes in by itself, once the bank's message had a day to come. */ val listening: Flag = false, /** Its last month: what comes next can be planned. */ val endsSoon: Flag = false,
    val thisMonth: Brings = Brings(), val thisYear: Brings = Brings(), /** The person wants its interest in the account's balance by itself; [addsItself]: and that account can take it. */ val autoAdd: Flag = true,
    val addsItself: Flag = false, /** The donation share comes off its interest. */ val donate: Flag = false) {
    val runs get() = status == "active"
    val renewed get() = status == "renewed"
    companion object { const val ASK = "ask"; const val BACK = "withdraw"; const val RENEW = "renew_principal"; const val RENEW_ALL = "renew_all"; const val INVEST = "invest" }
}
@Serializable data class CertificatePayment(val dueOn: Day = null, val amount: Amount, val paid: Flag = false, val received: Amount? = null, val payoutId: Int? = null,
    /** It goes into the account by itself on its day. */ val byItself: Flag = false, /** It went in that way. */ val auto: Flag = false, /** The bank's message recorded it, and only undoing that takes it back. */ val fromMessage: Flag = false)
/** What a certificate would pay, before it is saved. */
@Serializable data class CertificatePreview(val preview: CertificatePlan)
@Serializable data class CertificatePlan(val payments: List<CertificatePayment> = emptyList(), val totalInterest: Amount, val maturity: Day = null)

/** A certificate while it is added or changed, by the web form's rules. [falling]: each year has its own rate. */
@Serializable data class CertificateTerms(
    val principal: Amount? = null, val currency: String = "EGP", val start: Day = null, val months: Int? = null, val falling: Boolean = false, /** By year, from the first one. */ val rates: Map<Int, Amount> = emptyMap(),
    val payout: String = "monthly", val account: Int? = null, val ending: String = Certificate.ASK, val autoAdd: Boolean = true, val donate: Boolean = false) {
    /** How many rates there are to ask for. */
    val years: Int get() = if (falling) ((months ?: 12) + 11) / 12 else 1
    val complete: Boolean get() = (principal?.signum() ?: 0) > 0 && (months ?: 0) > 0 && (0 until years).all { it in rates }
    fun rate(year: Int, value: BigDecimal): CertificateTerms = copy(rates = rates + (year to value))
    fun body(bank: String, name: String, number: String, note: String, icon: String = ""): JsonObject = body(
        "bank" to bank.trim(), "bank_icon" to icon, "name" to name.trim(), "principal" to principal, "currency" to currency, "started_on" to start, "term_months" to months, "rates" to (0 until years).map { rates[it] }, "payout" to payout,
        "account_id" to account, "at_maturity" to ending, "auto_add" to autoAdd, "donate" to donate, "number" to number.trim(), "note" to note.trim())
    companion object {
        fun of(c: Certificate): CertificateTerms = CertificateTerms(c.principal, c.currency, c.startedOn, c.termMonths, c.rates.size > 1, c.rates.withIndex().associate { it.index to it.value }, c.payout, c.accountId, c.atMaturity, c.autoAdd, c.donate)
    }
}

/** What certificates still pay up to the day the next paycheck's month ends, for the plans. [total]: all that counts, in the main currency; [thisCycle]: what comes before the next paycheck; [freeThen]: Free to spend with that. */
@Serializable data class Coming(
    val until: Day = null, val rows: List<ComingInterest> = emptyList(), val ends: List<ComingEnd> = emptyList(), val total: Amount = BigDecimal.ZERO, val thisCycle: Amount = BigDecimal.ZERO, val freeThen: Amount = BigDecimal.ZERO) {
    val any get() = rows.isNotEmpty() || ends.isNotEmpty()
    /** The day by which [freeThen] is true. Null when nothing comes before the next paycheck. */
    val by: LocalDate? get() = rows.lastOrNull { it.counts && it.thisCycle }?.day
}
/** [donation]: the share of it the person gives; [counts]: it will be in Free to spend. */
@Serializable data class ComingInterest(
    val certificateId: Int, val name: String, val currency: String = "EGP", val accountName: String = "", val day: Day = null, val amount: Amount, val donation: Amount = BigDecimal.ZERO, val counts: Flag = false, val thisCycle: Flag = false) {
    val kept: BigDecimal get() = amount - donation
}
/** A certificate that ends by then: its money comes back or renews, and isn't counted. */
@Serializable data class ComingEnd(val certificateId: Int, val name: String, val currency: String = "EGP", val day: Day = null, val amount: Amount, val plan: String = Certificate.ASK, val planLabel: String = "")

/** Everything there is with each bank. */
@Serializable data class BankOverview(val main: String = "EGP", val banks: List<BankGroup> = emptyList(), val totals: OverviewTotals = OverviewTotals())
@Serializable data class OverviewTotals(val have: Amount = BigDecimal.ZERO, val owe: Amount = BigDecimal.ZERO)
/** One bank. Without a [name] nobody has said which bank these are with. */
@Serializable data class BankGroup(
    val name: String = "", val mark: String = "", val fullName: String = "", val nameAr: String = "", val hotline: String = "", val accounts: List<OverviewAccount> = emptyList(), val cards: List<OverviewCard> = emptyList(),
    val certificates: List<OverviewCertificate> = emptyList(), val loans: List<OverviewLoan> = emptyList(), val have: Amount = BigDecimal.ZERO, val owe: Amount = BigDecimal.ZERO)
@Serializable data class OverviewAccount(
    val id: Int, val name: String, val bank: String = "", val product: String = "", val accountNumber: String = "", val balance: Amount, val currency: String = "EGP", val inMain: Amount? = null,
    val countsInFree: Flag = true, val isSavings: Flag = false, /** The numbers in its messages: debit cards and the account's own. */ val debitCards: List<String> = emptyList())
@Serializable data class OverviewCard(
    val id: Int, val name: String, val bank: String = "", val digits: List<String> = emptyList(), val accountNumber: String = "", val limit: Amount, val available: Amount, val owed: Amount, val due: Amount = BigDecimal.ZERO, val overLimit: Flag = false)
@Serializable data class OverviewCertificate(
    val id: Int, val name: String, val currency: String = "EGP", val principal: Amount, val inMain: Amount? = null, val rateNow: Amount? = null, val payoutLabel: String = "", val accountName: String = "", val maturity: Day = null, val matured: Flag = false)
@Serializable data class OverviewLoan(val id: Int, val name: String, val bank: String = "", val owed: Amount, val payment: Amount = BigDecimal.ZERO, val ends: Month = null)

/** Everything on one page: what the person has, owes, and still has to do. */
@Serializable data class FullReport(
    val today: Day = null, val main: String = "EGP", val free: Amount, val have: Amount, val owe: Amount, val net: Amount, val bankDebts: BankDebts, val people: WithPeople, val certificates: HeldCertificates, val cards: HeldCards,
    val cash: InHand, val bills: ReportBills, val donation: GivenAndLeft, val installments: ReportPlans) {
    @Serializable data class BankDebts(val loans: List<OverviewLoan> = emptyList(), val cards: List<OverviewCard> = emptyList(), val overdrawn: List<Overdrawn> = emptyList(), val total: Amount)
    @Serializable data class Overdrawn(val id: Int, val name: String, val bank: String = "", val owed: Amount)
    @Serializable data class WithPeople(val iOwe: List<OneBalance> = emptyList(), val oweMe: List<OneBalance> = emptyList(), val iOweTotal: Amount, val oweMeTotal: Amount)
    @Serializable data class OneBalance(val uid: String? = null, val name: String, val balance: Amount)
    @Serializable data class HeldCertificates(val rows: List<Certificate> = emptyList(), val principal: Amount, val interestLeft: Amount)
    @Serializable data class HeldCards(val rows: List<OverviewCard> = emptyList(), val limit: Amount, val available: Amount, val due: Amount, val owed: Amount)
    @Serializable data class InHand(val cash: Amount, val accounts: List<OverviewAccount> = emptyList(), val accountsTotal: Amount, val savings: Amount = BigDecimal.ZERO, val forGoals: Amount = BigDecimal.ZERO)
    @Serializable data class ReportBills(val rows: List<ReportBill> = emptyList(), val paid: Amount, val left: Amount, val total: Amount, val paidCount: Int = 0, val count: Int = 0)
    @Serializable data class ReportBill(val id: Int, val name: String, val category: String = "", val amount: Amount, val left: Amount, val paid: Amount, val day: Int = 0, val done: Flag = false)
    @Serializable data class GivenAndLeft(val target: Amount, val given: Amount, val left: Amount)
    @Serializable data class ReportPlans(val rows: List<ReportPlan> = emptyList(), val original: Amount, val paid: Amount, val left: Amount, val monthly: Amount)
    @Serializable data class ReportPlan(
        val id: Int, val name: String, val cardName: String = "", val original: Amount, val paid: Amount, val left: Amount, val monthly: Amount, val months: Int, val monthsLeft: Int, val ends: Month = null)
}

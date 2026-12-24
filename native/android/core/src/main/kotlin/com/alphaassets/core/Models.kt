package com.alphaassets.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// The parts of the server's answers the app uses. docs/native/api-contract.md describes all of them.

@Serializable data class Welcome(
    val app: String, val contact: String = "", val usernameRules: String = "", val passwordRules: String = "", val passwordMin: Int = 0,
    val termsVersion: String = "", val privacy: List<Block> = emptyList(), val terms: List<Block> = emptyList())
@Serializable data class Block(val kind: String, val rtl: Boolean = false, val parts: List<Part> = emptyList())
@Serializable data class Part(val text: String, val bold: Boolean = false)

@Serializable data class SignedIn(val token: String, val known: String = "")
@Serializable data class Start(
    val today: Day = null, val user: Me, val workspace: Database? = null, val workspaces: List<Database> = emptyList(), val look: SavedLook? = null,
    val recoveryCodesLeft: Int = 0, val twoStep: TwoStep = TwoStep())
@Serializable data class Me(val id: Int, val username: String, val role: String = "user")
@Serializable data class Database(val id: Int, val name: String, val sharedBy: String = "")
@Serializable data class TwoStep(val on: Boolean = false, val must: Boolean = false)
@Serializable data class SavedLook(val set: String, val colors: List<String> = emptyList()) {
    fun read(): Look = runCatching { Look(set, colors.map(Tone::of)) }.getOrDefault(Look())
    companion object { fun of(look: Look) = SavedLook(look.set, look.colors.map { it.hex.lowercase() }) }
}

@Serializable data class Dashboard(
    val disc: Amount, val cash: Amount, val savings: Amount? = null, val banks: List<BankAccount> = emptyList(), val cards: List<CreditCard> = emptyList(),
    val discBreakdown: Breakdown, val moods: Moods? = null, val overview: Overview = Overview(), /** Null while this person's Life plan is off. */ val life: Position? = null)
@Serializable data class BankAccount(
    val id: Int, val name: String, val balance: Amount, val lastVerified: Day = null, val smsDigits: String = "", val isPrimary: Flag = false, val unused: Flag = false)
@Serializable data class CreditCard(
    val id: Int, val name: String, val available: Amount, val creditLimit: Amount, val lastVerified: Day = null, val smsDigits: String = "", val isPrimary: Flag = false,
    val unused: Flag = false, val statementOwed: Amount, val statementDue: StatementDue? = null, val nextCutoff: Day = null, val warning: String = "")
/** What the last statement asks for now: its installment months and the purchases above any credit. */
@Serializable data class StatementDue(val total: Amount)

/** How Free to spend adds up. */
@Serializable data class Breakdown(val have: Have, val toPay: ToPay, val paycheck: Paycheck = Paycheck())
@Serializable data class Have(val total: Amount, val banks: List<Named> = emptyList(), val cash: Amount? = null, val peopleNet: Amount? = null)
@Serializable data class Paycheck(val amount: Amount? = null, val count: Int = 0, val date: Day = null)
@Serializable data class ToPay(
    val total: Amount, val budget: List<Planned> = emptyList(), val installments: List<Named> = emptyList(), val installmentsTotal: Amount? = null, val loans: List<Named> = emptyList(),
    val loansTotal: Amount? = null, val donation: Amount? = null, val cardOwed: Amount? = null, val cardHeld: List<HeldBill> = emptyList())
@Serializable data class Named(val name: String, val amount: Amount)
@Serializable data class Planned(val category: String, val amount: Amount)
/** Installments of a card's next statement: they count from the next paycheck on. */
@Serializable data class HeldBill(val card: String, val amount: Amount, val statementDate: Day = null, val heldUntil: Day = null)
@Serializable data class Moods(val attention: List<Attention> = emptyList(), val bills: Bills = Bills(), val where: Where? = null)
/** Every bank together. */
@Serializable data class Where(val banks: Amount)
@Serializable data class Attention(val level: String, val title: String, val text: String = "", val href: String = "")
@Serializable data class Bills(val items: List<Bill> = emptyList(), val total: Amount? = null, val count: Int = 0, val done: Int = 0)
@Serializable data class Bill(
    val kind: String, val id: Int? = null, val name: String, val amount: Amount, val due: Day = null, val overdue: Boolean = false, val covered: Boolean = true,
    val paid: Amount? = null, val total: Amount? = null, val closes: Day = null, val href: String = "")
/** One fact about each page. */
@Serializable data class Overview(
    val bankSmsWaiting: Int = 0, val budget: Ticked? = null, val donation: Given? = null, val installments: Monthly? = null, val people: Between? = null, val nextMonth: Ahead? = null,
    val bucket: Bought? = null, /** Null while the planner is off. */ val marriage: Fund? = null, val logToday: Int = 0) {
    @Serializable data class Ticked(val paid: Int, val total: Int)
    @Serializable data class Given(val given: Amount, val target: Amount)
    @Serializable data class Monthly(val monthly: Amount, val plans: List<JsonObject> = emptyList())
    @Serializable data class Between(val owedToMe: Amount, val iOwe: Amount)
    @Serializable data class Ahead(val needed: Amount, val planned: Boolean = false)
    @Serializable data class Bought(val done: Int, val total: Int)
    @Serializable data class Fund(val bought: Int, val items: Int)
}
/** How far the Life plan has come, in monthly paychecks. [stage] names the bucket that fills now. */
@Serializable data class Position(val stage: String, val multiple: Amount, val minMultiple: Amount, val maxMultiple: Amount, val paycheck: Amount, val readyToInvest: Boolean = false)

@Serializable data class Budget(val items: List<BudgetItem> = emptyList(), /** The month that bills are paid for now: with a pay day it isn't always the calendar's. */ val installmentPeriod: Month = null)
@Serializable data class BudgetItem(val id: Int, val category: String, val description: String = "", val amount: Amount, val billingDay: Int = 0, val isChecked: Flag = false)

@Serializable data class Accounts(val banks: List<AccountCard> = emptyList(), val cards: List<AccountCard> = emptyList())
@Serializable data class AccountCard(val id: Int, val name: String, val unused: Flag = false, val smsDigits: String = "")

@Serializable data class Unread(val alerts: List<Alert> = emptyList(), val unread: Int = 0)
@Serializable data class Alert(val id: Int, val level: String, val title: String, val text: String = "", val href: String = "", val read: Boolean = false, val createdAt: String = "")

@Serializable data class Spending(
    val month: String, val today: Day = null, val total: Amount, val prevTotal: Amount? = null, val items: List<Spent> = emptyList(),
    val categories: List<Category> = emptyList(), val banks: List<SpendingBank> = emptyList())
@Serializable data class Spent(
    val id: Int? = null, val label: String = "", val merchant: String = "", val amount: Amount, val day: Day = null, val direction: String = "out", val category: String = "",
    val source: String = "", val accountId: Int? = null, val account: String = "", val refKind: String = "", val note: String = "")
@Serializable data class Category(val name: String, val need: String = "")
@Serializable data class SpendingBank(val id: Int, val name: String, val balance: Amount, val sms: Boolean = false)
/** What the server found when an entry may already be there: it saved nothing yet. */
@Serializable data class Same(val label: String = "", val amount: Amount? = null, val day: Day = null, val account: String = "", val id: Int? = null)

@Serializable data class Loans(val summary: LoanSummary = LoanSummary(), val period: String = "")
@Serializable data class LoanSummary(val loans: List<Loan> = emptyList())
@Serializable data class Loan(val id: Int, val name: String, val due: Amount, val accountId: Int? = null, val missed: List<String> = emptyList())

/** Someone there is money with. */
@Serializable data class Who(val uid: String, val fullName: String, val isArchived: Flag = false)
/** The same with how much. [balance] is above zero when they owe the person using the app. */
@Serializable data class Person(val uid: String, val fullName: String, val balance: Amount, val isArchived: Flag = false)
@Serializable data class PersonHistory(val person: Who, val transactions: List<Lent> = emptyList())
@Serializable data class Lent(val id: Int, val amount: Amount, val txnType: String, val txnDate: Day = null, val description: String = "") { val gave get() = txnType == GAVE }
/** I gave them money, so they owe me. */
const val GAVE = "Gave"
/** I got money from them, so I owe them. */
const val GOT = "Got"

@Serializable data class Donations(val donations: List<Donation> = emptyList(), val monthlyTotal: Amount, val target: Amount)
@Serializable data class Donation(val id: Int, val amount: Amount, val description: String = "", val donationDate: Day = null)
/** What a new donation month starts from. */
@Serializable data class DonationMonth(val mode: String, val baseTarget: Amount, val percent: Amount, val income: Amount, val rollover: Amount)

@Serializable data class Installment(
    val id: Int, val product: String, val monthlyAmount: Amount, val totalAmount: Amount, val months: Int, val remainingMonths: Int, val planType: String = "", val status: String = "", val feeAmount: Amount? = null,
    val startDate: Day = null, val endDate: Day = null, val paymentDay: Int = 0, val lastPaidMonth: Month = null, val note: String = "", val isCcInstallment: Flag = false, val cardId: Int? = null, val cardName: String = "",
    /** From here on card plans only: each statement bills one month, and the rest is held on the limit. */
    val billedCount: Int = 0, val billingStage: String = "", val finalAmount: Amount? = null, val heldBalance: Amount? = null, val lastStatementPeriod: Month = null, val nextMonthNo: Int? = null,
    val nextBillingDate: Day = null, val statementPaidOn: Day = null) {
    val onCard get() = isCcInstallment
    val active get() = status == "active"
    /** Months that are behind: paid from the bank, or billed on a statement. */
    val done get() = if (onCard) billedCount else months - remainingMonths
    /** The latest month was ticked or billed by mistake. A card month that its statement already paid stays, and so does a plan that was closed early. */
    val canUndo get() = lastPaidMonth != null && (active || remainingMonths == 0) && (!onCard || billingStage == "billed")
}

@Serializable data class Report(
    val period: String, val label: String = "", val open: Boolean = false, val today: Day = null, val spent: SpentTotals = SpentTotals(), val pace: Pace? = null,
    val byNeed: List<Share> = emptyList(), val byCategory: List<Share> = emptyList(), val periods: List<Period> = emptyList(), val hasSpending: Boolean = false,
    val unsorted: Unsorted = Unsorted())
@Serializable data class SpentTotals(val amount: Amount? = null, val prev: Amount? = null)
@Serializable data class Pace(val days: List<Amount> = emptyList(), val prev: List<Amount>? = null, val prevLabel: String = "", val length: Int = 0, val start: Day = null)
@Serializable data class Share(val name: String, val amount: Amount, val count: Int = 0, val prev: Amount? = null)
@Serializable data class Period(val period: String, val label: String = "", val open: Boolean = false)
@Serializable data class Unsorted(val amount: Amount? = null, val count: Int = 0)

package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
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
    val discBreakdown: Breakdown, val moods: Moods? = null, val overview: Overview = Overview(), /** Null while this person's Life plan is off. */ val life: Position? = null,
    /** Where the last paycheck went. */ val paycheckAccountId: Int? = null)

/** A bank account or a credit card: what the person calls it, the numbers its bank uses for it, and what that bank charges. The dashboard leaves out the part about the bank. */
sealed interface Account {
    val id: Int; val name: String; val lastVerified: LocalDate?; val smsDigits: String; val isPrimary: Boolean
    /** A new database starts with one empty bank account and one empty card: the first ones that are added take their place. */
    val unused: Boolean
    /** Nobody has said which bank it is with. */
    val askBank: Boolean
    val bank: Bank?; val bankCode: String?; val productType: String?; val productLabel: String; val tier: String; val smsSender: String
    val figures: Map<String, Figure>; val annualFeeMonth: Int?
    /** Numbers that someone else uses. */
    val holders: List<Holder>
    /** Charges recorded before a number had a [Holder], by number. */
    val unclaimed: Map<String, Earlier>
    val numbers: List<String> get() = smsDigits.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
@Serializable data class BankAccount(
    override val id: Int, override val name: String, val balance: Amount, override val lastVerified: Day = null, override val smsDigits: String = "", override val isPrimary: Flag = false, override val unused: Flag = false,
    override val askBank: Flag = false, override val bank: Bank? = null, override val bankCode: String? = null, override val productType: String? = null, override val productLabel: String = "", override val tier: String = "",
    override val smsSender: String = "", override val figures: Map<String, Figure> = emptyMap(), override val annualFeeMonth: Int? = null, override val holders: List<Holder> = emptyList(), override val unclaimed: Map<String, Earlier> = emptyMap(),
    val belowMin: BelowMinimum? = null, val savingsNote: SavingsNote? = null) : Account
@Serializable data class CreditCard(
    override val id: Int, override val name: String, val available: Amount, val creditLimit: Amount, override val lastVerified: Day = null, override val smsDigits: String = "", override val isPrimary: Flag = false, override val unused: Flag = false,
    /** Below zero when the bank owes the person that credit. */ val statementOwed: Amount, val statementDue: StatementDue, /** What the next statement will ask for, as far as it is known. */ val statementEstimate: Amount,
    /** Months that the next statement bills. */ val statementInstallments: List<CardMonth> = emptyList(), val statementPeriod: Month = null,
    /** 0: the bank's usual day, 20, or 21 in months of 31 days. */ val cutoffDay: Int = 0, val nextCutoff: Day = null, val daysToCutoff: Int = 0,
    /** Used and already bought or billed; below zero it is [credit]. */ val outstanding: Amount, val credit: Amount, /** Blocked for months that aren't billed yet. */ val amountOnHold: Amount, val holdMonthsCount: Int = 0, /** Both together. */ val rawOutstanding: Amount,
    val warning: String = "",
    override val askBank: Flag = false, override val bank: Bank? = null, override val bankCode: String? = null, override val productType: String? = null, override val productLabel: String = "", override val tier: String = "",
    override val smsSender: String = "", override val figures: Map<String, Figure> = emptyMap(), override val annualFeeMonth: Int? = null, override val holders: List<Holder> = emptyList(), override val unclaimed: Map<String, Earlier> = emptyMap()) : Account {
    /** How much of the limit is used, from 0 to 1. */
    val used: BigDecimal get() = if (creditLimit.signum() > 0) (creditLimit - available).divide(creditLimit, 4, RoundingMode.HALF_UP) else BigDecimal.ZERO
}
/** What has to be paid now: the months that were billed and the purchases above any credit. */
@Serializable data class StatementDue(val total: Amount, val spending: Amount, val installments: List<CardMonth> = emptyList())
/** One month of an installment plan on a card. */
@Serializable data class CardMonth(val id: Int, val product: String, val amount: Amount, val period: Month = null)

/** How Free to spend adds up. */
@Serializable data class Breakdown(val have: Have, val toPay: ToPay, val paycheck: Paycheck = Paycheck())
@Serializable data class Have(val total: Amount, val banks: List<Named> = emptyList(), val cash: Amount? = null, val peopleNet: Amount? = null)
@Serializable data class Paycheck(val amount: Amount? = null, val count: Int = 0, val date: Day = null)
@Serializable data class ToPay(
    val total: Amount, val budget: List<Planned> = emptyList(), val budgetTotal: Amount? = null, val installments: List<Named> = emptyList(), val installmentsTotal: Amount? = null, val loans: List<Named> = emptyList(),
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
interface Standing {
    val stage: String; val multiple: BigDecimal; val minMultiple: BigDecimal; val maxMultiple: BigDecimal; val paycheck: BigDecimal; val readyToInvest: Boolean
    companion object { const val FIRST = "backup_min"; const val SECOND = "backup_max"; const val THIRD = "savings" }
}
/** The dashboard's: the backup fund is off record, so there are no amounts in it. */
@Serializable data class Position(override val stage: String, override val multiple: Amount, override val minMultiple: Amount, override val maxMultiple: Amount, override val paycheck: Amount, override val readyToInvest: Boolean = false) : Standing
/** The same with what is in the buckets, and what fills them. */
@Serializable data class Waterfall(
    override val stage: String, override val multiple: Amount, override val minMultiple: Amount, override val maxMultiple: Amount, override val paycheck: Amount, override val readyToInvest: Boolean = false,
    val backup: Amount, val savings: Amount, val backupMin: Amount, val backupMax: Amount, /** 0: none chosen. */ val investTarget: Amount) : Standing

@Serializable data class Budget(
    val items: List<BudgetItem> = emptyList(), /** The month that bills are paid for now: with a pay day it isn't always the calendar's. */ val installmentPeriod: Month = null, val totalChecked: Amount, val disc: Equation,
    /** What the cards' next statements ask for. */ val cards: List<Statement> = emptyList(), val installments: List<Installment> = emptyList(), val donation: ToGive)
/** Something that is paid every month. */
@Serializable data class BudgetItem(
    val id: Int, val category: String, val description: String = "", val amount: Amount, /** 0: any day. */ val billingDay: Int = 0, val isChecked: Flag = false, /** The part of it that is paid. */ val paidAmount: Amount? = null,
    /** Taken by itself every month. */ val isSubscription: Flag = false) {
    val name get() = description.ifEmpty { category }
    val left: BigDecimal get() = if (isChecked) BigDecimal.ZERO else (amount - (paidAmount ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
}
/** Free to spend as the budget page explains it: every part counted once. */
@Serializable data class Equation(
    val banks: Amount, val cash: Amount, val owedToMe: Amount, val iOwe: Amount, val cardStatements: Amount, val budgetUnpaid: Amount, val installments: Amount, val loans: Amount, val donation: Amount, val toPay: Amount, val discretionary: Amount)
/** A card's next statement as far as it is known. [held]: months it will bill that only count from the next paycheck on. */
@Serializable data class Statement(
    val id: Int, val name: String, val nextCutoff: Day = null, val billed: List<CardMonth> = emptyList(), val upcoming: List<CardMonth> = emptyList(), val purchases: Amount, val credit: Amount, val estimate: Amount, val owed: Amount,
    val held: Amount, val heldUntil: Day = null)
/** What is left to give of the month's [target]. */
@Serializable data class ToGive(val amount: Amount, val target: Amount, val paid: Flag = false)
/** [autoResetDay]: every item is unpaid again on that day of the month. 0: off. */
@Serializable data class BudgetSettings(val autoResetDay: Int = 0, val lastResetDate: Day = null)

/** What the next paycheck has to cover, and what it is expected to be. */
@Serializable data class NextMonth(
    val period: Month = null, /** What this month leaves over; below zero it is short. */ val disc: Amount, val expected: Amount, val expectedSource: String = "", val expensesNeeded: Amount, val needed: Amount, val newDisc: Amount,
    val items: List<PlannedItem> = emptyList(), val itemsTotal: Amount, val installments: List<PlannedMonth> = emptyList(), val installmentsTotal: Amount, val loans: List<Named> = emptyList(), val loansTotal: Amount,
    val donationPercent: Amount, val lifePlan: Boolean = false, /** How [needed] is shared out. Null when nothing is needed. */ val split: Split? = null) {
    val planned: BigDecimal get() = itemsTotal + installmentsTotal + loansTotal
}
@Serializable data class PlannedItem(val id: Int, val category: String, val description: String = "", val amount: Amount, val isIncluded: Flag = false, val replacedByAuto: Flag = false, val replacedBySplit: Flag = false) {
    val name get() = description.ifEmpty { category }
    /** The app works it out by itself now, so this one isn't counted. */
    val replaced get() = replacedByAuto || replacedBySplit
    val counts get() = isIncluded && !replaced
}
@Serializable data class PlannedMonth(val id: Int, val product: String, val amount: Amount, val onCard: Flag = false, val cardName: String = "")

/** Where a paycheck goes: the donation first, then the Life share of the rest, and what stays is for the month. */
@Serializable data class Split(
    val paycheck: Amount, val donation: Amount, val donationPercent: Amount, val rest: Amount, val life: Amount, val lifePercent: Amount, val lifePlan: Boolean = false, val expenses: Amount, val toBackup: Amount, val toBackupMin: Amount,
    val toBackupMax: Amount, val toSavings: Amount, /** This month's paychecks together. */ val income: Amount, val before: Waterfall, val after: Waterfall, /** The month it is for, when it is a paycheck that can be added now. */ val cycle: Cycle? = null) {
    /** Not the month's first paycheck: it only adds to it. */
    val later get() = cycle?.first == false
}
/** A budget month, and the [count] paychecks it had so far. */
@Serializable data class Cycle(val period: Month = null, val first: Boolean, val count: Int, val total: Amount)

/** What has to be known before a paycheck is added. Only the month's first one has [rows]. */
@Serializable data class Readiness(val balance: Amount, val cycle: Cycle, val freshDays: Int, val recordedToday: Boolean = false, val rows: List<Check> = emptyList())
/** One figure that should be right on that day. */
@Serializable data class Check(val key: String, val kind: String, val id: Int? = null, val label: String, val amount: Amount, val verified: Day = null, val status: String, val items: List<Unpaid> = emptyList()) {
    /** Its amount is typed right here. The others have a page of their own. */
    val typed get() = kind == BANK || kind == CARD
    companion object { const val BANK = "bank"; const val CARD = "card"; const val CASH = "cash"; const val DEBTS = "debts"; const val BUDGET = "budget"; const val DONATION = "donation" }
}
@Serializable data class Unpaid(val id: Int, val name: String, val category: String = "", val amount: Amount)

/** The Life page. Without the plan it is about savings, paychecks and assets only. */
@Serializable data class Life(
    val lifePlan: Boolean = false, val position: Waterfall, val settings: LifeSettings, val backupHistory: List<Balance> = emptyList(), val savingsHistory: List<Balance> = emptyList(), /** Newest first. */ val runs: List<Run> = emptyList(),
    /** The one whose split can be taken back. */ val undoRunId: Int? = null, val assets: List<Asset> = emptyList(), val totalAssets: Amount)
@Serializable data class Balance(val id: Int, val amount: Amount, val recordDate: Day = null)
@Serializable data class Asset(val id: Int, val assetName: String, val quantity: Amount, val unit: String = "", val estimatedValueEgp: Amount, val dateAdded: Day = null)
@Serializable data class LifeSettings(
    val paycheckDonationPercent: Amount, val paycheckLifePercent: Amount, val lifeBackupMinMultiple: Amount, val lifeBackupMaxMultiple: Amount, val lifeInvestTarget: Amount, /** In days. */ val paycheckFreshDays: Amount, val payDay: Amount)
/** A paycheck that was added. [before] and [after]: how the money stood around it. [split]: what was done with it, once something was. */
@Serializable data class Run(
    val id: Int, val createdAt: String, val status: String, val paycheckAmount: Amount, val discBefore: Amount? = null, val discAfter: Amount? = null, val before: Then = Then(), val after: Then = Then(), val split: Done = Done()) {
    val applied get() = status == APPLIED
    companion object { const val PENDING = "pending"; const val APPLIED = "applied"; const val SKIPPED = "skipped"; const val UNDONE = "undone" }
}
@Serializable data class Then(val have: Have? = null, val toPay: ToPay? = null)
@Serializable data class Done(val donation: Amount? = null, val life: Amount? = null, val toBackup: Amount? = null, val toSavings: Amount? = null, val expenses: Amount? = null, val cycle: Joined? = null) { val hadLife get() = life != null && life.signum() > 0 }
/** The month a paycheck opened, or joined as its [number]th. */
@Serializable data class Joined(val period: Month = null, val additional: Boolean = false, val number: Int = 1)

@Serializable data class Accounts(val banks: List<BankAccount> = emptyList(), val cards: List<CreditCard> = emptyList(), /** Whoever can be named for a card. */ val persons: List<Who> = emptyList()) {
    fun find(id: Int?): Account? = (banks + cards).find { it.id == id }
}
/** Someone else who uses one of an account's numbers: its charges go on their debts. */
@Serializable data class Holder(val digits: String, val uid: String, val label: String = "", val fullName: String = "", val isArchived: Flag = false)
@Serializable data class Earlier(val count: Int, val total: Amount)
@Serializable data class BelowMinimum(val text: String)
@Serializable data class SavingsNote(val text: String, val links: List<SourceLink> = emptyList())
@Serializable data class SourceLink(val label: String, val url: String)

@Serializable data class Bank(val code: String, val nameEn: String, val nameAr: String = "", val short: String = "", val type: String = "", val islamic: Flag = false, /** The names its messages come from, where they are known for sure. */ val senders: List<String> = emptyList())
/** A fee, a limit or a percentage of a bank, and where it comes from. */
@Serializable data class Figure(
    val value: Amount, val unit: String, val origin: String = "user", /** How sure it is. */ val confidence: String = "", /** A day, a month, or only a year. */ val asOf: String = "", val asOfKind: String = "", val sourceUrl: String = "",
    val note: String = "", val minValue: Amount? = null, val maxValue: Amount? = null) {
    /** Published by the bank, or written about it. Otherwise the person typed it. */
    val published get() = origin == "bank"
    fun same(value: BigDecimal, unit: String) = this.value.compareTo(value) == 0 && this.unit == unit
}
/** Every bank the app knows, and what can be said about an account of theirs. */
@Serializable data class Banks(
    val banks: List<Bank> = emptyList(), /** By "bank" and "card": the kinds of account. */ val products: Map<String, Map<String, String>> = emptyMap(), val fields: Map<String, BankField> = emptyMap(), val fieldOrder: List<String> = emptyList(),
    val units: Map<String, String> = emptyMap())
@Serializable data class BankField(val kind: String, val label: String, val max: Amount, val units: List<String>, /** Kinds of account that have no such thing. */ val notFor: List<String> = emptyList(), /** 0 makes no sense. */ val positive: Flag = false, val riba: Flag = false)
/** What a bank publishes for one kind of account. [byTier]: known once the level is. */
@Serializable data class Terms(val products: List<String> = emptyList(), val tiers: List<String> = emptyList(), val byTier: List<String> = emptyList(), val figures: Map<String, Figure> = emptyMap())

/** What a card can cost for a statement of [balance]. */
@Serializable data class Costs(
    val balance: Amount, val askBank: Flag = false, val islamic: Flag = false, val interestFree: Flag = false, val lateFee: Amount? = null, val graceDays: Amount? = null, /** What has to be known first. */ val missing: List<String> = emptyList(),
    val minimumOnly: MinimumOnly? = null)
@Serializable data class MinimumOnly(val firstPayment: Amount, val firstInterest: Amount, val months: Int? = null, val totalInterest: Amount? = null, val neverClears: Flag = false)
@Serializable data class CardEntry(val id: Int, val amount: Amount, val txnType: String, val txnDate: Day = null, val description: String = "") { val spent get() = txnType == "Debit" }

@Serializable data class BankFees(val expected: List<ExpectedFee> = emptyList(), val recorded: List<TakenFee> = emptyList())
@Serializable data class ExpectedFee(
    val accountId: Int, val account: String, val feeKey: String, val label: String, val amount: Amount, val period: String, val expectedBy: Day = null, val canRecord: Flag = false, val inBudget: Flag = false)
@Serializable data class TakenFee(val id: Int, val account: String = "", val label: String, val amount: Amount, val day: Day = null)

@Serializable data class Rates(val currencies: List<String> = emptyList())
/** An amount of another currency in pounds, with the card's own fee where that is known. */
@Serializable data class Converted(
    val currency: String, val amount: Amount, val rate: Amount, val egp: Amount, val feeKnown: Flag = false, val feePercent: Amount? = null, val fee: Amount? = null, val total: Amount, val rateDay: Day = null, val sourceName: String = "")

@Serializable data class Unread(val alerts: List<Alert> = emptyList(), val unread: Int = 0)
@Serializable data class Alert(val id: Int, val level: String, val title: String, val text: String = "", val href: String = "", val read: Boolean = false, val createdAt: String = "")

@Serializable data class Spending(
    val month: String, val today: Day = null, val total: Amount, val prevTotal: Amount? = null, val items: List<Spent> = emptyList(),
    val categories: List<Category> = emptyList(), val banks: List<SpendingBank> = emptyList())
@Serializable data class Spent(
    val id: Int? = null, val label: String = "", val merchant: String = "", val amount: Amount, val day: Day = null, val direction: String = "out", val category: String = "",
    val source: String = "", val accountId: Int? = null, val account: String = "", val refKind: String = "", val note: String = "")
@Serializable data class Category(val name: String, /** need, want or save */ val need: String = "", /** The person made it. */ val ownId: Int? = null, val presets: List<Preset> = emptyList()) {
    /** Everything in it is taken by itself every month. */
    val auto get() = name == "Subscriptions"
}
/** A usual thing of a category, such as Rent. [subscription]: taken by itself every month. */
@Serializable data class Preset(val name: String, val subscription: Boolean = false)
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

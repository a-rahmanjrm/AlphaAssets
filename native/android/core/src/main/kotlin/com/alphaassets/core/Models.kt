package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

// The parts of the server's answers the app uses. docs/native/api-contract.md describes all of them.

@Serializable data class Welcome(
    val app: String, val contact: String = "", val usernameRules: String = "", val passwordRules: String = "", val passwordMin: Int = 0,
    val termsVersion: String = "", val privacy: List<Block> = emptyList(), val terms: List<Block> = emptyList())
@Serializable data class Block(val kind: String, val rtl: Boolean = false, val parts: List<Part> = emptyList())
@Serializable data class Part(val text: String, val bold: Boolean = false)

@Serializable data class SignedIn(val token: String, val known: String = "")
@Serializable data class Start(
    val today: Day = null, val user: Me, val workspace: Database? = null, val workspaces: List<Database> = emptyList(), val look: SavedLook? = null,
    val recoveryCodesLeft: Int = 0, val twoStep: TwoStep = TwoStep(), /** This person sees bank interest as riba, or never said. */ val ribaView: Boolean = true, /** They were asked. An older server doesn't ask. */ val ribaAsked: Boolean = true, val phone: MyPhone? = null)
@Serializable data class Me(val id: Int, val username: String, val role: String = "user") {
    val owner: Boolean get() = role == "owner"
    /** They approve new people and help the others. */
    val runs: Boolean get() = owner || role == "admin"
}
@Serializable data class Database(val id: Int, val name: String)
@Serializable data class TwoStep(val on: Boolean = false, val must: Boolean = false, /** The owner asks everyone on this server for it. */ val everyone: Boolean = false)
@Serializable data class SavedLook(val set: String, val colors: List<String> = emptyList()) {
    fun read(): Look = runCatching { Look(set, colors.map(Tone::of)) }.getOrDefault(Look())
    companion object { fun of(look: Look) = SavedLook(look.set, look.colors.map { it.hex.lowercase() }) }
}

@Serializable data class Dashboard(
    val disc: Amount, val cash: Amount, val savings: Amount? = null, val banks: List<BankAccount> = emptyList(), val cards: List<CreditCard> = emptyList(),
    val discBreakdown: Breakdown, val moods: Moods? = null, val overview: Overview = Overview(), /** Null while this person's Life plan is off. */ val life: Position? = null,
    /** Where the last paycheck went. */ val paycheckAccountId: Int? = null,
    /** The currency Free to spend is counted in. */ val mainCurrency: String = "EGP", /** Interest that certificates still pay. An older server leaves it out. */ val coming: Coming = Coming(),
    /** Bank messages that wait for the person. Until there are none, no balance is known, and none is shown. An older server leaves it out. */ val toConfirm: Int = 0)

/** A bank account or a credit card: what the person calls it, the numbers its bank uses for it, and what that bank charges. The dashboard leaves out the part about the bank. */
sealed interface Account {
    val id: Int; val name: String; val lastVerified: LocalDate?; val smsDigits: String; val isPrimary: Boolean
    /** A new database starts with one empty bank account and one empty card: the first ones that are added take their place. */
    val unused: Boolean
    /** Nobody has said which bank it is with. */
    val askBank: Boolean
    /** The bank whose icon it shows, chosen or found by its messages: a code of [BankList]. */
    val mark: String
    val bank: Bank?; val bankCode: String?; val productType: String?; val productLabel: String; val tier: String; val smsSender: String
    val figures: Map<String, Figure>; val annualFeeMonth: Int?
    /** The person's own notes: the account's full number, and where to call the bank. */
    val accountNumber: String; val hotline: String
    /** Numbers that someone else uses. */
    val holders: List<Holder>
    /** Charges recorded before a number had a [Holder], by number. */
    val unclaimed: Map<String, Earlier>
    val numbers: List<String> get() = smsDigits.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
@Serializable data class BankAccount(
    override val id: Int, override val name: String, val balance: Amount, override val lastVerified: Day = null, override val smsDigits: String = "", override val isPrimary: Flag = false, override val unused: Flag = false,
    override val askBank: Flag = false, override val mark: String = "", override val bank: Bank? = null, override val bankCode: String? = null, override val productType: String? = null, override val productLabel: String = "", override val tier: String = "",
    override val smsSender: String = "", override val figures: Map<String, Figure> = emptyMap(), override val annualFeeMonth: Int? = null, override val holders: List<Holder> = emptyList(), override val unclaimed: Map<String, Earlier> = emptyMap(),
    val belowMin: BelowMinimum? = null, val savingsNote: SavingsNote? = null,
    /** A savings account counts in Free to spend only when this is on. */ val countsInDisc: Flag = true, val isSavings: Flag = false,
    /** The account's own currency, which [balance] is in. [fxRate]: what one of it is worth in the main currency, 0 when nobody knows; [fxOwn]: the person typed that. [inMain]: the balance in the main currency, null without a rate. */
    val currency: String = "", val fxRate: Amount? = null, val fxOwn: Flag = false, val inMain: Amount? = null, override val accountNumber: String = "", override val hotline: String = "") : Account {
    val foreign get() = currency.isNotEmpty() && currency != Money.main
}
@Serializable data class CreditCard(
    override val id: Int, override val name: String, val available: Amount, val creditLimit: Amount, override val lastVerified: Day = null, override val smsDigits: String = "", override val isPrimary: Flag = false, override val unused: Flag = false,
    /** Below zero when the bank owes the person that credit. */ val statementOwed: Amount, val statementDue: StatementDue, /** What the next statement will ask for, as far as it is known. */ val statementEstimate: Amount,
    /** Months that the next statement bills. */ val statementInstallments: List<CardMonth> = emptyList(), val statementPeriod: Month = null,
    /** 0: the bank's usual day, 20, or 21 in months of 31 days. */ val cutoffDay: Int = 0, val nextCutoff: Day = null, val daysToCutoff: Int = 0,
    /** Used and already bought or billed; below zero it is [credit]. */ val outstanding: Amount, val credit: Amount, /** Blocked for months that aren't billed yet. */ val amountOnHold: Amount, val holdMonthsCount: Int = 0, /** Both together. */ val rawOutstanding: Amount,
    val warning: String = "", override val accountNumber: String = "", override val hotline: String = "",
    override val askBank: Flag = false, override val mark: String = "", override val bank: Bank? = null, override val bankCode: String? = null, override val productType: String? = null, override val productLabel: String = "", override val tier: String = "",
    override val smsSender: String = "", override val figures: Map<String, Figure> = emptyMap(), override val annualFeeMonth: Int? = null, override val holders: List<Holder> = emptyList(), override val unclaimed: Map<String, Earlier> = emptyMap()) : Account {
    /** The bank let more through than the limit: what is left is below zero. */
    val over: Boolean get() = available.signum() < 0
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
    /** What the cards' next statements ask for. */ val cards: List<Statement> = emptyList(), val installments: List<Installment> = emptyList(), val donation: ToGive, val coming: Coming = Coming())
/** Something that is paid every month. */
@Serializable data class BudgetItem(
    val id: Int, val category: String, val description: String = "", val amount: Amount, /** 0: any day. */ val billingDay: Int = 0, val isChecked: Flag = false, /** The part of it that is paid. */ val paidAmount: Amount? = null,
    /** Taken by itself every month. */ val isSubscription: Flag = false,
    /** Its price in another currency; empty when it is in the main one. [amount] is what that comes to at [fxRate]. */ val currency: String = "", val foreignAmount: Amount? = null, val fxRate: Amount? = null, /** That rate is the person's own, not the published one. */ val fxOwn: Flag = false,
    /** The icon that was chosen for it ([Brands.of]), empty when its name decides, null on a server that doesn't keep it. */ val icon: String? = null) {
    val foreign get() = currency.isNotEmpty() && (foreignAmount?.signum() ?: 0) > 0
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
    val donationPercent: Amount, val lifePlan: Boolean = false, /** How [needed] is shared out. Null when nothing is needed. */ val split: Split? = null,
    /** Interest that comes until that month ends; it is off [expensesNeeded] already. */ val coming: Coming = Coming(),
    /** An older server leaves these three out. */ val debts: Owing = Owing(), val cards: CardsDue = CardsDue(), val forecast: Forecast = Forecast()) {
    val planned: BigDecimal get() = itemsTotal + installmentsTotal + loansTotal + debts.cost + cards.cost
    /** What this month leaves over for the next one, which isn't asked for the debts and card money that wait. */ val carried: BigDecimal get() = disc + debts.later + cards.later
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
    val toBackupMax: Amount, val toSavings: Amount, /** False: the person keeps this paycheck out of donation and Life. */ val shares: Flag = true, /** This month's paychecks together. */ val income: Amount, val before: Waterfall, val after: Waterfall, /** The month it is for, when it is a paycheck that can be added now. */ val cycle: Cycle? = null) {
    /** Not the month's first paycheck: it only adds to it. */
    val later get() = cycle?.first == false
}
/** A budget month, and the [count] paychecks it had so far. */
@Serializable data class Cycle(val period: Month = null, val first: Boolean, val count: Int, val total: Amount)

/** What has to be known before a paycheck is added. Only the month's first one has [rows]. */
@Serializable data class Readiness(val balance: Amount, val cycle: Cycle, val freshDays: Int, val recordedToday: Boolean = false, val rows: List<Check> = emptyList(),
    /** As in [PayDays]. */ val times: String = "", /** Which of [sources] the answer is about. */ val source: Int? = null, val sources: List<PaySource> = emptyList())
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
    /** The one whose split can be taken back. */ val undoRunId: Int? = null, val assets: List<Asset> = emptyList(), val totalAssets: Amount, val pay: PayDays = PayDays(), /** Bank accounts that belong to the savings. */ val savingsAccounts: List<SavingsAccount> = emptyList(), /** Null from a server that can't say yet. */ val worth: Worth? = null)
/** What the savings are worth, in the main currency: cash put aside, gold, silver and the savings accounts Free to spend leaves out. [apart]: what isn't in it. [withoutRate]: accounts left out because nobody knows what their currency is worth. */
@Serializable data class Worth(val total: Amount, val parts: List<Part> = emptyList(), val apart: Apart = Apart(), val withoutRate: List<String> = emptyList()) {
    /** [typed]: how many of them count at what the person typed, because today's price can't be used. [grams]: null when some of it isn't weighed. */
    @Serializable data class Part(val key: String, val amount: Amount = BigDecimal.ZERO, val count: Int = 0, val typed: Int = 0, val grams: Amount? = null)
    @Serializable data class Apart(val certificates: Aside = Aside(), val goals: Aside = Aside())
    /** [ends]: the day the first of them does. */
    @Serializable data class Aside(val amount: Amount = BigDecimal.ZERO, val count: Int = 0, val ends: Day = null)
    private fun part(key: String) = parts.find { it.key == key } ?: Part(key)
    val cash get() = part(CASH); val gold get() = part(GOLD); val silver get() = part(SILVER); val accounts get() = part(ACCOUNTS)
    companion object { const val CASH = "cash"; const val GOLD = "gold"; const val SILVER = "silver"; const val ACCOUNTS = "accounts" }
}
@Serializable data class SavingsAccount(val id: Int, val name: String, val currency: String = "", val balance: Amount, val inMain: Amount? = null, /** It is part of Free to spend. */ val countsInDisc: Flag = false)
@Serializable data class Balance(val id: Int, val amount: Amount, val recordDate: Day = null)
@Serializable data class Asset(val id: Int, val assetName: String, val quantity: Amount, val unit: String = "", val estimatedValueEgp: Amount, val dateAdded: Day = null, /** When it is gold or silver. */ val metal: OwnMetal? = null)
@Serializable data class LifeSettings(
    val paycheckDonationPercent: Amount, val paycheckLifePercent: Amount, val lifeBackupMinMultiple: Amount, val lifeBackupMaxMultiple: Amount, val lifeInvestTarget: Amount, /** In days. */ val paycheckFreshDays: Amount, val payDay: Amount)
/** A paycheck that was added. [before] and [after]: how the money stood around it. [split]: what was done with it, once something was. */
@Serializable data class Run(
    val id: Int, val createdAt: String, val status: String, val paycheckAmount: Amount, val discBefore: Amount? = null, val discAfter: Amount? = null, val before: Then = Then(), val after: Then = Then(), val split: Done = Done(),
    /** Which of several paychecks it was. */ val source: String = "") {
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
@Serializable data class Alert(
    val id: Int, val level: String, val title: String, val text: String = "", val href: String = "", val read: Boolean = false, val createdAt: String = "", val snoozedUntil: Day = null, /** The day it was over. */ val resolvedAt: Day = null) {
    companion object { const val NOTE = "info"; const val WARNING = "warning"; const val EXCEEDED = "exceeded"; /** Where a reminder leads that the person asked for: "Do you still want it?" */ const val ASKED_FOR = "/alerts#buy" }
}
/** The alerts page: what is true now, the person's own limits, what they gave a day to think about, and what is over. */
@Serializable data class Alerts(
    val alerts: List<Alert> = emptyList(), val snoozed: List<Alert> = emptyList(), val history: List<Alert> = emptyList(), val guard: Guard, val limits: List<Limit> = emptyList(), val kinds: List<LimitKind> = emptyList(),
    val suggestions: List<Idea> = emptyList(), /** The checks nobody has to set up. */ val auto: List<AutoCheck> = emptyList(), val prefs: JsonObject = JsonObject(emptyMap()), val banks: List<Target> = emptyList(),
    val cards: List<Target> = emptyList(), val categories: List<Category> = emptyList(), val waits: List<Wait> = emptyList(), val letGo: LetGo = LetGo(), /** The server's clock. */ val now: String = "") {
    /** Is this automatic check switched on? */
    fun on(key: String): Boolean = (prefs[key] as? JsonPrimitive)?.booleanOrNull == true
    /** How many days before its day a bill is told. */
    val dueDays: Int? get() = (prefs["due_days"] as? JsonPrimitive)?.intOrNull
    /** What a limit of this kind can watch. */
    fun targets(kind: LimitKind): List<Target> = when (kind.target) { "bank" -> banks; "card" -> cards; "category" -> categories.map { Target(it.name, it.name) }; else -> emptyList() }
}
/** What went on wants, next to the person's own limit, if they have one. */
@Serializable data class Guard(
    val spent: Amount, val limit: Amount? = null, /** Below zero: that much over. */ val left: Amount? = null, val period: String = "", val from: Day = null, val until: Day = null, val tip: String = "",
    /** Has no category yet, so it isn't in [spent]. */ val unsorted: Amount, /** Null until there are two whole months to compare with. */ val pace: WantsPace? = null, val ayah: Flag = false)
@Serializable data class WantsPace(val spent: Amount, val usualSoFar: Amount, val usualMonth: Amount)
/** A figure the person wants to hear about: a [FLOOR] it shouldn't fall under, a [CEILING] it shouldn't go over, or one [PURCHASE] above it. */
@Serializable data class Limit(
    val id: Int, val kind: String, val target: String = "", val period: String = "", val amount: Amount, val unit: String = "EGP", val way: String, val label: String, val on: Flag, /** Percent. 100: no early warning. */ val warnAt: Int,
    /** The account it watched isn't there any more. */ val gone: Flag = false, val value: Amount? = null, /** Where the early warning starts. */ val line: Amount? = null, val until: Day = null) {
    companion object { const val FLOOR = "floor"; const val CEILING = "ceiling"; const val PURCHASE = "event" }
}
@Serializable data class LimitKind(val key: String, val label: String, val target: String = "", val way: String, val unit: String = "EGP", /** How often it can start again. */ val periods: List<String> = emptyList())
@Serializable data class Target(val id: String, val name: String, /** Of a bank account, when it isn't the main one. */ val currency: String = "")
/** A limit worked out from the person's own figures. It isn't set until they choose it. */
@Serializable data class Idea(val key: String, val kind: String, val target: String = "", val period: String = "", val amount: Amount, val label: String, val why: String = "")
@Serializable data class AutoCheck(val key: String, val label: String)
/** Something the person gave a day before buying it. */
@Serializable data class Wait(val id: Int, val what: String, val amount: Amount, val remindAt: String)
@Serializable data class LetGo(val count: Int = 0, val amount: Amount = BigDecimal.ZERO)
/** What buying something would do. */
@Serializable data class CanBuy(
    val amount: Amount, val want: Flag = false, /** yes, close or no */ val verdict: String, val freeBefore: Amount, val freeAfter: Amount, val payDay: Day = null,
    /** The part of what is free that isn't meant for anything yet. Only known for wants. */ val safe: Amount? = null, val fitsUpTo: Amount, val checks: List<Reason> = emptyList(), val bills: List<NextBill> = emptyList(),
    val billsSetAside: Amount, val treat: Treat? = null) {
    @Serializable data class Reason(val text: String, val level: String = "")
    /** [waits]: it only counts from the next paycheck on. */
    @Serializable data class NextBill(val name: String, val amount: Amount, val due: Day = null, val waits: Flag = false)
    @Serializable data class Treat(val name: String, val plannedDate: Day = null, val cost: Amount, val saved: Amount)
}

@Serializable data class Spending(
    val month: String, val today: Day = null, val total: Amount, val prevTotal: Amount? = null, val items: List<Spent> = emptyList(), /** What the person, or the app, took out of the total. */ val skipped: List<Spent> = emptyList(),
    val byCategory: Map<String, Amount> = emptyMap(), val byNeed: Map<String, Amount> = emptyMap(), /** The first day anything was spent. */ val firstDay: Day = null,
    val categories: List<Category> = emptyList(), val banks: List<SpendingBank> = emptyList(), /** Only when the person's own month was asked for. */ val mine: Mine? = null, val pay: PayDays? = null) {
    /** The person's month. [due]: the pay day that passed without its paycheck, so the month goes on. [months]: all of them, this one first. */
    @Serializable data class Mine(val from: Day = null, val until: Day = null, val open: Flag = false, val due: Day = null, val since: Since? = null, val months: List<Stretch> = emptyList())
    /** What went out since the last of several paychecks. */
    @Serializable data class Since(val day: Day = null, val total: Amount)
}
@Serializable data class Spent(
    val id: Int? = null, val label: String = "", val merchant: String = "", val amount: Amount, val day: Day = null, val direction: String = "out", val category: String = "", /** need, want or [UNSORTED] */ val need: String = "",
    val source: String = "", val accountId: Int? = null, val account: String = "", val refKind: String = "", val refId: String = "", val note: String = "", /** The same money, recorded in other places too. */ val covers: List<Covered> = emptyList(),
    /** Its shop can keep a category from now on. */ val canLearn: Flag = false, /** It was taken off the bank's balance when it was added. */ val bankMoved: Flag = false, /** And nobody has checked that balance since. */ val putBack: Flag = false,
    /** Why it isn't counted. */ val reason: String = "") {
    val refund get() = direction == "refund"
    /** Added by hand, so it can be deleted here. Everything else is undone where it was recorded. */
    val byHand get() = refKind == "manual"
    /** A charge of a card or a bank. It can't be the same as another one. */
    val charge get() = refKind in CHARGES
    companion object {
        /** The category of what has none. */
        const val NO_CATEGORY = "Uncategorised"
        const val UNSORTED = "unsorted"
        private val CHARGES = setOf("sms", "card_txn", "card_gap")
    }
}
@Serializable data class Covered(val label: String = "", val source: String = "", val kind: String, val ref: String)
/** Charges of a card or a bank around the day of an entry, the likeliest first. */
@Serializable data class Charges(val charges: List<Charge> = emptyList())
@Serializable data class Charge(val id: Int, val label: String = "", val day: Day = null, val amount: Amount)
@Serializable data class Category(val name: String, /** need, want or save */ val need: String = "", /** The person made it. */ val ownId: Int? = null, val presets: List<Preset> = emptyList()) {
    /** Everything in it is taken by itself every month. */
    val auto get() = name == "Subscriptions"
}
/** A usual thing of a category, such as Rent. [subscription]: taken by itself every month. */
@Serializable data class Preset(val name: String, val subscription: Boolean = false)
@Serializable data class SpendingBank(val id: Int, val name: String, val balance: Amount, val sms: Boolean = false, val mark: String = "")
/** What the server found when an entry may already be there: it saved nothing yet. */
@Serializable data class Same(val label: String = "", val amount: Amount? = null, val day: Day = null, val account: String = "", val id: Int? = null)

/** What the person saves for. Setting money aside is a label on the savings: it moves nothing. */
@Serializable data class Goals(
    val goals: List<Goal> = emptyList(), val savings: Amount, val setAside: Amount, /** Not set aside yet. Below zero: the savings are less than what is set aside. */ val free: Amount, val emergency: Emergency,
    val today: Day = null, val banks: List<SpendingBank> = emptyList(), val categories: List<Category> = emptyList())
@Serializable data class Goal(
    val id: Int, val name: String, val type: String, val target: Amount, val saved: Amount, val priority: Int = 2, val plannedDate: Day = null, val note: String = "", val done: Flag = false, val bought: Purchase? = null,
    // from here on only while it isn't done
    val state: String = "", val left: Amount? = null, /** What to set aside each month to get there in time. */ val monthly: Amount? = null, val monthsLeft: Int? = null) {
    @Serializable data class Purchase(val amount: Amount, val day: Day = null)
    companion object { const val GOAL = "goal"; const val TREAT = "treat"; const val NEEDED = "needed"; const val EMERGENCY = "emergency"; const val READY = "ready"; const val ON_TRACK = "on_track"; const val BEHIND = "behind" }
}
/** Three months of what the person's needs cost, or why that can't be said yet. */
@Serializable data class Emergency(val enough: Flag, val months: Int = 0, val reason: String = "", val amount: Amount? = null, val monthlyNeeds: Amount? = null, val monthlyUnsorted: Amount? = null)

/** Someone there is money with. */
@Serializable data class Who(val uid: String, val fullName: String, val isArchived: Flag = false, val shared: Together? = null, /** Above zero they owe the user, below it the user owes them. Only the messages' page says it. */ val balance: Amount = BigDecimal.ZERO)
/** The same with how much. [balance] is above zero when they owe the person using the app. */
@Serializable data class Person(
    val uid: String, val fullName: String, val balance: Amount, val isArchived: Flag = false, val phone: String = "", /** The same number with spaces, as people read it. */ val phoneShown: String = "",
    /** Their account, when the two keep the debt together. */ val user: Linked? = null, val nextDue: NextDue? = null,
    /** A drawn face or a picture ([Face]), empty without one, null on a server that doesn't keep them. */ val face: String? = null, /** The day of the newest entry. */ val lastDay: Day = null)
@Serializable data class PersonHistory(val person: Who, val transactions: List<Lent> = emptyList())
/** [shared]: what became of it on the other side: waiting, agreed, declined, closed, or empty when they were never asked. [dueAsk]: the new day they are asked about. */
@Serializable data class Lent(val id: Int, val amount: Amount, val txnType: String, val txnDate: Day = null, val description: String = "", val dueDate: Day = null, val shared: String = "", val dueAsk: Day = null) { val gave get() = txnType == GAVE }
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

package com.alphaassets.core

import java.math.BigDecimal
import java.time.YearMonth

/** The server's pages. All of them are fetched for the full copy on the phone, so that each screen has something to show without a connection. */
object Paths {
    const val DASHBOARD = "/api/dashboard"
    const val BUDGET = "/api/budget"
    const val PEOPLE = "/api/persons?include_archived=1"
    const val INSTALLMENTS = "/api/installments"
    const val DONATIONS = "/api/donations"
    const val DONATION_MONTH = "/api/donations/start-month"
    const val ACCOUNTS = "/api/accounts"
    const val BANKS = "/api/banks"
    const val BANK_FEES = "/api/bank-fees"
    const val RATES = "/api/fx"
    const val CATEGORIES = "/api/categories"
    const val BUDGET_SETTINGS = "/api/budget/settings"
    const val NEXT_MONTH = "/api/next-month"
    const val LIFE = "/api/life"
    const val SPENDING = "/api/spending"
    const val GOALS = "/api/goals"
    const val LOANS = "/api/loans"
    const val MARRIAGE = "/api/marriage"
    const val ALERTS = "/api/alerts"
    const val UNREAD = "/api/alerts/unread"
    /** This month has the short address, whoever asks: that is the one the phone keeps. */
    fun spending(month: YearMonth?, now: YearMonth) = if (month == null || month == now) SPENDING else "$SPENDING?month=$month"
    fun charges(entry: Int) = "$SPENDING/$entry/charges"
    fun log(kind: LogKind) = "/api/log/${kind.key}"
    fun loan(id: Int) = "$LOANS/$id"
    fun person(uid: String) = "/api/persons/$uid/transactions"
    fun costs(card: Int) = "/api/accounts/$card/costs"
    fun entries(card: Int) = "/api/cc/transactions?card_id=$card"
    // These two are only asked for at that moment: they say what a paycheck would do now.
    fun readiness(bank: Int) = "/api/paycheck/readiness?account_id=$bank"
    fun split(paycheck: BigDecimal) = "/api/paycheck/split?amount=${paycheck.toPlainString()}"

    val ALL = listOf(DASHBOARD, UNREAD, BUDGET, SPENDING, "/api/bank-sms", "/api/reports?kind=month", "/api/dashboard/cash", LOANS, PEOPLE, INSTALLMENTS, DONATIONS, DONATION_MONTH,
        ACCOUNTS, BANKS, BANK_FEES, RATES, CATEGORIES, BUDGET_SETTINGS, NEXT_MONTH, LIFE, GOALS, MARRIAGE, ALERTS) + LogKind.entries.map(::log)

    /** The pages of the single things in a list, such as one person's history, and the months before this one. Only the answer itself tells which there are. */
    fun inside(path: String, answer: Reply): List<String> = when (path) {
        PEOPLE -> answer.read<List<Person>>().map { person(it.uid) }
        SPENDING -> answer.read<Spending>().earlier().takeLast(60).map { "$SPENDING?month=$it" }      // the file of the full copy has the years before
        LOANS -> answer.read<Loans>().summary.loans.map { loan(it.id) }
        ACCOUNTS -> answer.read<Accounts>().cards.filterNot { it.unused }.flatMap { listOf(costs(it.id), entries(it.id)) }
        else -> emptyList()
    }
}

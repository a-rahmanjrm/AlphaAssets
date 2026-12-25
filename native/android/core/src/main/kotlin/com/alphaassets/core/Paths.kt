package com.alphaassets.core

import java.math.BigDecimal
import java.time.YearMonth

/** The server's pages. All of them are fetched for the full copy on the phone, so that each screen has something to show without a connection. */
object Paths {
    const val DASHBOARD = "/api/dashboard"
    const val CURRENCY = "/api/currency"
    const val CASH_ADD = "/api/dashboard/cash/add"
    const val CERTIFICATES = "/api/certificates"
    const val OVERVIEW_BANKS = "/api/overview/banks"
    const val FULL_REPORT = "/api/report/full"
    const val SENDERS = "/api/bank-sms/senders"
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
    const val SETUP = "/api/setup"
    // About people and devices: asked for each time and never kept.
    const val DATABASES = "/api/workspaces"
    const val INVITES = "/api/invites"
    const val USERS = "/api/users"
    const val USER_LOG = "/api/users/log"
    const val DEVICES = "/api/account/sessions"
    fun advice(id: Int) = "/api/insights/coach/$id"
    fun report(kind: String, period: String = "") = "/api/reports?kind=$kind" + if (period.isEmpty()) "" else "&period=$period"
    /** This month has the short address, whoever asks: that is the one the phone keeps. */
    fun spending(month: YearMonth?, now: YearMonth) = if (month == null || month == now) SPENDING else "$SPENDING?month=$month"
    fun charges(entry: Int) = "$SPENDING/$entry/charges"
    fun log(kind: LogKind) = "/api/log/${kind.key}"
    fun loan(id: Int) = "$LOANS/$id"
    fun certificate(id: Int) = "$CERTIFICATES/$id"
    fun person(uid: String) = "/api/persons/$uid/transactions"
    fun costs(card: Int) = "/api/accounts/$card/costs"
    fun entries(card: Int) = "/api/cc/transactions?card_id=$card"
    // These two are only asked for at that moment: they say what a paycheck would do now.
    fun readiness(bank: Int) = "/api/paycheck/readiness?account_id=$bank"
    fun split(paycheck: BigDecimal) = "/api/paycheck/split?amount=${paycheck.toPlainString()}"

    val ALL = listOf(DASHBOARD, UNREAD, BUDGET, SPENDING, "/api/bank-sms", report(Report.MONTH), report(Report.CYCLE), "/api/dashboard/cash", LOANS, PEOPLE, INSTALLMENTS, DONATIONS, DONATION_MONTH,
        ACCOUNTS, BANKS, BANK_FEES, RATES, CATEGORIES, BUDGET_SETTINGS, NEXT_MONTH, LIFE, GOALS, MARRIAGE, ALERTS, CURRENCY, CERTIFICATES, OVERVIEW_BANKS, FULL_REPORT) + LogKind.entries.map(::log)

    /** The pages of the single things in a list, such as one person's history, and the months before this one. Only the answer itself tells which there are. */
    fun inside(path: String, answer: Reply): List<String> = when (path) {
        PEOPLE -> answer.read<List<Person>>().map { person(it.uid) }
        SPENDING -> answer.read<Spending>().earlier().takeLast(60).map { "$SPENDING?month=$it" }      // the file of the full copy has the years before
        report(Report.MONTH), report(Report.CYCLE) -> answer.read<Report>().let { r -> r.periods.filter { it.period != r.period }.take(12).map { report(r.kind, it.period) } }
        LOANS -> answer.read<Loans>().summary.loans.map { loan(it.id) }
        ACCOUNTS -> answer.read<Accounts>().cards.filterNot { it.unused }.flatMap { listOf(costs(it.id), entries(it.id)) }
        else -> emptyList()
    }
}

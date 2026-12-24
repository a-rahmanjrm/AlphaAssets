package com.alphaassets.core

/** The server's pages. All of them are fetched for the full copy on the phone, so that each screen has something to show without a connection. */
object Paths {
    const val DASHBOARD = "/api/dashboard"
    const val BUDGET = "/api/budget"
    const val PEOPLE = "/api/persons?include_archived=1"
    const val INSTALLMENTS = "/api/installments"
    const val DONATIONS = "/api/donations"
    const val DONATION_MONTH = "/api/donations/start-month"
    const val ACCOUNTS = "/api/accounts"
    fun person(uid: String) = "/api/persons/$uid/transactions"

    val ALL = listOf(DASHBOARD, "/api/alerts/unread", BUDGET, "/api/spending", "/api/bank-sms", "/api/reports?kind=month", "/api/dashboard/cash", "/api/loans", PEOPLE, INSTALLMENTS, DONATIONS, DONATION_MONTH, ACCOUNTS)

    /** The pages of the single things in a list, such as one person's history. Only the list itself tells which there are. */
    fun inside(path: String, answer: Reply): List<String> = when (path) {
        PEOPLE -> answer.read<List<Person>>().map { person(it.uid) }
        else -> emptyList()
    }
}

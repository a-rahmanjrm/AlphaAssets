package com.alphaassets.core

import kotlinx.serialization.Serializable

/** A bank of static/shared/banks.json. */
@Serializable data class BankEntry(
    val code: String, /** Two letters, as in EG. */ val country: String, val name: String, val ar: String, val short: String, /** What messages and people call it; one that starts with "=" counts only when nothing else is written. */ val names: List<String>,
    val type: String = "", /** The bank whose picture it shares. */ val icon: String = "", /** Where its picture is from. */ val store: String = "") {
    val islamic get() = type == "islamic"
    val picture get() = icon.ifEmpty { code }
    fun called(arabic: Boolean) = if (arabic) ar else name
}

/** Which bank something is with, by the same rules as the server (features/bank_marks.py) and the web page (static/features/bank_icons.js). "" is no bank. */
@Serializable class BankList(val banks: List<BankEntry>) {
    private class Name(val text: String, val whole: Boolean, val bank: BankEntry)
    private val byCode by lazy { banks.associateBy { it.code } }
    private val byName by lazy {
        banks.flatMap { b ->
            val alone = b.names.filter { it.startsWith("=") }.map(Brands::plain).toSet()
            val full = listOf(Brands.plain(b.name), Brands.plain(b.ar))
            (b.names.map(Brands::plain) + full + full.map { it.replace(COUNTRY, "") }).distinct().map { Name(" $it ", it in alone, b) }      // nobody writes the country of their own bank
        }.sortedByDescending { it.text.length }
    }

    operator fun get(code: String?): BankEntry? = byCode[code]

    /** The bank whose name is in [text] as whole words; of two with one name, the one in the country of the [currency]. */
    fun find(text: String, currency: String = ""): String {
        val inside = " ${Brands.plain(text)} "
        val hits = byName.filter { if (it.whole) it.text == inside else it.text in inside }
        val same = hits.filter { it.text.length == hits[0].text.length }.map { it.bank }
        return (same.find { it.country == LANDS[currency] } ?: same.firstOrNull())?.code.orEmpty()
    }

    /** What a certificate or a loan shows: the one [chosen] from the list, else the bank that is [written], else what its [name] or its [account] says. */
    fun shown(chosen: String, written: String, name: String, currency: String, account: String): String = when {
        chosen.isNotEmpty() -> this[chosen]?.code.orEmpty()
        written.isNotBlank() -> find(written, currency)
        else -> find(name, currency).ifEmpty { account }
    }

    /** The banks that fit what is typed, by country: Egypt, the Gulf, then [REGION] and [WORLD]. [land]: what a country is called. */
    fun groups(typed: String, land: (String) -> String, fits: (BankEntry) -> Boolean = { true }): Map<String, List<BankEntry>> {
        val words = Brands.plain(typed).split(' ').filter { it.isNotEmpty() }
        return banks.filter { b -> fits(b) && (words.isEmpty() || Brands.plain("${b.name} ${b.ar} ${b.short} ${b.names.joinToString(" ")} ${land(b.country)}").let { text -> words.all { it in text } }) }
            .groupBy { if (it.country in ALONE) it.country else if (it.country in NEAR) REGION else WORLD }
    }

    companion object {
        /** The person wants the general icon, whatever is written. */
        const val NONE = "none"
        const val REGION = "region"
        const val WORLD = "world"
        private val ALONE = setOf("EG", "AE", "SA", "QA", "KW", "BH", "OM")
        private val NEAR = setOf("JO", "LB", "IQ", "PS", "MA", "TN", "TR", "SD")
        private val COUNTRY = Regex(" (egypt|مصر)$")
        private val LANDS = mapOf("EGP" to "EG", "AED" to "AE", "SAR" to "SA", "QAR" to "QA", "KWD" to "KW", "BHD" to "BH", "OMR" to "OM", "JOD" to "JO", "LBP" to "LB", "IQD" to "IQ", "MAD" to "MA", "TND" to "TN",
            "TRY" to "TR", "SDG" to "SD", "CNY" to "CN", "USD" to "US", "GBP" to "GB", "CHF" to "CH", "JPY" to "JP", "CAD" to "CA", "AUD" to "AU", "INR" to "IN", "SGD" to "SG")
    }
}

/** A form's choice of a bank: [picked] from the list while [then] was written. Another bank's name written later takes its place. */
@Serializable data class BankPick(val picked: String = "", val then: String = "") {
    fun now(written: String, list: BankList?): String = if (picked.isNotEmpty() && written.trim() != then.trim() && !list?.find(written).isNullOrEmpty()) "" else picked
}

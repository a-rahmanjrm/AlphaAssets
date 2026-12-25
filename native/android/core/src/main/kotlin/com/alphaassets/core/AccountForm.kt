package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Who uses one of an account's numbers. Without [uid] it is the person using the app. */
@Serializable data class User(val uid: String = "", /** What that card is called. */ val label: String = "", /** The charges recorded before go on their debts too. */ val earlier: Boolean = false)

/**
 * A bank account or a card while it is added or changed. It keeps the person's own figures apart from the ones their bank
 * publishes, by the web form's rules: pick another bank, kind or level, and only the published ones change.
 */
@Serializable data class AccountForm(
    val card: Boolean, /** Null: never asked. Empty: skipped. */ val bank: String? = null, val product: String? = null, val tier: String = "",
    val figures: Map<String, Figure> = emptyMap(), val published: Map<String, Figure> = emptyMap(), val tiers: List<String> = emptyList(), val byTier: List<String> = emptyList(),
    /** 1 to 12; 0 when it isn't known. */ val feeMonth: Int = 0, val balance: Amount? = null, val limit: Amount? = null, val cutoff: Int = 0,
    val numbers: List<String> = emptyList(), val users: Map<String, User> = emptyMap(),
    /** Its own currency, empty for the main one, and the person's own rate for it; without one the published rate counts. */ val currency: String = "", val rate: Amount? = null,
    val savings: Boolean = false, /** A savings account counts in Free to spend only when the person wants that. */ val counts: Boolean = false) {

    /** Which bank, before its kinds are known. */
    fun with(bank: String): AccountForm = copy(bank = bank, product = product.takeIf { bank.isNotEmpty() }, tier = "")

    /** What the bank publishes now. [follow]: the bank, kind or level was just picked, so its figures take the place of the last ones. */
    fun told(terms: Terms?, follow: Boolean): AccountForm = copy(tiers = terms?.tiers.orEmpty(), byTier = terms?.byTier.orEmpty(), published = terms?.figures.orEmpty(),
        figures = if (follow) terms?.figures.orEmpty() + figures.filterValues { !it.published } else figures)

    /** The person typed [value], or took it away. The bank's own figure keeps its source when it is typed again. */
    fun set(field: String, value: BigDecimal?, unit: String): AccountForm = when {
        value == null -> copy(figures = figures - field)
        figures[field]?.same(value, unit) == true -> this
        else -> copy(figures = figures + (field to (published[field]?.takeIf { it.same(value, unit) } ?: Figure(value, unit))))
    }

    fun use(digits: String, user: User): AccountForm = copy(numbers = if (digits in numbers) numbers else numbers + digits, users = users + (digits to user))
    fun without(digits: String): AccountForm = copy(numbers = numbers - digits, users = users - digits)

    /** What the server gets. [fields] are the figures the form shows: one of them without a value is taken away there too. */
    fun body(name: String, sender: String, fields: List<String>, number: String = "", hotline: String = ""): JsonObject {
        val all = mutableListOf<Pair<String, Any?>>("name" to name.trim(), "sms_digits" to numbers.joinToString(","), "product_type" to product, "tier" to tier, "sms_sender" to sender.trim(),
            "account_number" to number.trim(), "hotline" to hotline.trim(),
            "holders" to numbers.mapNotNull { n -> users[n]?.takeIf { it.uid.isNotEmpty() }?.let { mapOf("digits" to n, "uid" to it.uid, "label" to it.label.trim(), "backfill" to it.earlier) } },
            "terms" to fields.associateWith { figures[it]?.let { f -> mapOf("value" to f.value, "unit" to f.unit) } })
        if (card) all += listOf("credit_limit" to (limit ?: BigDecimal.ZERO), "cutoff_day" to cutoff, "annual_fee_month" to feeMonth)
        else all += listOf("currency" to currency.ifEmpty { Money.main }, "fx_rate" to (rate.takeIf { currency.isNotEmpty() } ?: BigDecimal.ZERO), "is_savings" to savings, "counts_in_disc" to (savings && counts))
        if (bank != null) all += "bank_code" to bank
        return body(*all.toTypedArray())
    }

    companion object {
        const val OTHER = "other"
        const val LATE_FEE = "late_payment_fee"
        const val YEARLY_FEE = "credit_card_annual_fee"

        fun of(account: Account) = AccountForm(account is CreditCard, account.bankCode.takeUnless { account.askBank }, account.productType, account.tier, account.figures, feeMonth = account.annualFeeMonth ?: 0,
            limit = (account as? CreditCard)?.creditLimit, cutoff = (account as? CreditCard)?.cutoffDay ?: 0, numbers = account.numbers, users = account.holders.associate { it.digits to User(it.uid, it.label) }).let {
            if (account !is BankAccount) it else it.copy(currency = if (account.foreign) account.currency else "", rate = account.fxRate.takeIf { account.fxOwn }, savings = account.isSavings, counts = account.isSavings && account.countsInDisc)
        }
    }
}

private fun kind(card: Boolean) = if (card) "card" else "bank"

fun Banks.find(code: String?): Bank? = banks.find { it.code == code }
fun Banks.product(card: Boolean, product: String?): String = products[kind(card)]?.get(product).orEmpty()

/** The figures that such an account can have, in the form's order. */
fun Banks.fieldsOf(card: Boolean, product: String?): List<String> = fieldOrder.filter { key -> fields[key]?.let { it.kind == kind(card) && product !in it.notFor } == true }

/** "EGP 120.00 a quarter", "4.39% a month", "55 days" */
fun Banks.text(figure: Figure): String {
    val unit = units[figure.unit] ?: figure.unit
    return when { unit.startsWith("EGP") -> Money.of("EGP", figure.value) + unit.drop(3); unit.startsWith("%") -> Money.plain(figure.value) + unit; else -> "${Money.plain(figure.value)} $unit" }
}

/** A name for a new account, for whoever doesn't type one: "CIB card", "CIB savings account". */
fun Banks.suggest(bank: String?, card: Boolean, product: String?): String = find(bank)?.let { "${it.short} ${if (card) "card" else product(false, product).lowercase()}".trim().take(40) }.orEmpty()

/** The banks that fit what is typed, in English or Arabic. A phone company's wallet has no credit cards. */
fun Banks.search(typed: String, card: Boolean): List<Bank> {
    val words = plain(typed).split(' ').filter { it.isNotEmpty() }
    return banks.filter { b -> (!card || b.type != "wallet") && plain("${b.nameEn} ${b.nameAr} ${b.short}").let { text -> words.all { it in text } } }
}

/** For looking something up: without accents, and with one form for the Arabic letters that people write in several. */
private fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace(ALEFS, "ا").replace('ة', 'ه').replace('ى', 'ي').replace(BLANKS, " ")
private val MARKS = Regex("[\u0300-\u036F\u064B-\u0655\u0640]")
private val ALEFS = Regex("[أإآ]")
private val BLANKS = Regex("\\s+")

/** A time in months as people say it from two years on: "2.5" years. Null for a shorter one. */
fun years(months: Int): String? = if (months < 24) null else Money.plain(BigDecimal(months).divide(BigDecimal(12), 1, RoundingMode.HALF_UP))

/** Mona, of Mona Example */
fun firstName(name: String): String = name.trim().split(BLANKS)[0]

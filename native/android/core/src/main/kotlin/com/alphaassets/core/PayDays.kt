package com.alphaassets.core

import java.math.BigDecimal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** How the person is paid. Until they said it, months are the calendar's. */
@Serializable data class PayDays(
    /** "", [ONCE] or [MANY] a month. */ val times: String = "", /** The day the month starts on: the main paycheck's, or the one the person chose. 0: not chosen yet. */ val day: Int = 1, val daySet: Flag = false,
    /** Several paychecks, none of them the main one: the month starts on [day]. */ val byDay: Flag = false,
    val sources: List<PaySource> = emptyList(), /** Per cent of each paycheck for donation. */ val give: Amount = BigDecimal.ZERO, /** They haven't said yet, and didn't put the question away. */ val ask: Flag = false) {
    /** As the form starts: a day nobody chose isn't offered as if it were theirs. */
    fun toEdit(): PayDays = if (times.isEmpty() && !daySet) copy(day = 0) else this

    /** Nothing is missing. */
    val whole: Boolean get() = when (times) {
        ONCE -> day > 0
        MANY -> sources.size > 1 && sources.find { it.main }.let { if (it == null) day > 0 else it.day > 0 }
        else -> false
    }

    /** What the server is told. The share for donation only goes along when it was changed: it may have been set on its own page in the meantime. */
    fun toSend(was: PayDays): JsonObject = body(*listOfNotNull(
        "times" to times, "day" to (sources.find { it.main && times == MANY }?.day ?: day),
        if (times == MANY) "sources" to sources.map { mapOf("id" to it.id, "name" to it.name, "day" to it.day, "main" to it.main, "shares" to it.shares) } else null,
        if (give.compareTo(was.give) != 0) "give" to give else null).toTypedArray())

    companion object { const val ONCE = "once"; const val MANY = "many" }
}

/** One of several paychecks. [main]: it starts the month. [shares]: donation and Life are taken from it. */
@Serializable data class PaySource(val id: Int? = null, val name: String = "", /** 0: it changes. */ val day: Int = 0, val main: Flag = false, val shares: Flag = true)

/** A part of the person's time, first and last day included. */
@Serializable data class Stretch(val from: Day = null, val until: Day = null) {
    /** A month as in the calendar. */
    val whole get() = from != null && from.dayOfMonth == 1 && until == from.plusMonths(1).minusDays(1)
}

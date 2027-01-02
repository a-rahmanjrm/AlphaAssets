package com.alphaassets.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAccessor

/** Dates as the app writes them. The server's day is "today", not the phone's. */
class Days(private val tongue: Tongue = Tongue.EN) {
    private val locale = tongue.dates
    private val full = DateTimeFormatter.ofPattern(when (tongue) { Tongue.EN -> "EEEE, d MMMM"; Tongue.AR -> "EEEE، d MMMM"; Tongue.ES -> "EEEE, d 'de' MMMM" }, locale)
    private val due = DateTimeFormatter.ofPattern(if (tongue == Tongue.ES) "EEEE d 'de' MMMM" else "EEEE d MMMM", locale)
    private val short = DateTimeFormatter.ofPattern("d MMM", locale)
    private val dated = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
    private val long = DateTimeFormatter.ofPattern(if (tongue == Tongue.ES) "d 'de' MMMM 'de' yyyy" else "d MMMM yyyy", locale)
    private val weekday = DateTimeFormatter.ofPattern(if (tongue == Tongue.AR) "EEEE، d MMM" else "EEE, d MMM", locale)
    private val month = DateTimeFormatter.ofPattern(if (tongue == Tongue.ES) "MMMM 'de' yyyy" else "MMMM yyyy", locale)
    private val monthOnly = DateTimeFormatter.ofPattern("MMMM", locale)
    private val monthShort = DateTimeFormatter.ofPattern("MMM yyyy", locale)

    /** Android writes "24 dic." in Spanish: its dot would stand double at the end of a sentence. */
    private fun DateTimeFormatter.say(day: TemporalAccessor): String = format(day).let { if (tongue == Tongue.ES) it.replace(".", "") else it }

    /** Thursday, 24 December */
    fun full(day: LocalDate): String = full.format(day).replaceFirstChar(Char::uppercase)
    /** Friday 1 January */
    fun due(day: LocalDate): String = due.format(day)
    /** 24 Dec */
    fun short(day: LocalDate): String = short.say(day)
    /** 24 Dec in this year, 24 Dec 2025 in another one */
    fun short(day: LocalDate, today: LocalDate): String = (if (day.year == today.year) short else dated).say(day)
    /** 24 Dec 2026, in every year */
    fun dated(day: LocalDate): String = dated.say(day)
    /** 24 December 2026 */
    fun long(day: LocalDate): String = long.format(day)
    /** Thu, 24 Dec */
    fun weekday(day: LocalDate): String = weekday.say(day)
    /** Dec 2026 */
    fun short(month: YearMonth): String = monthShort.say(month)
    /** Jan to Dec, for a year's twelve buttons */
    val months: List<String> = (1..12).map { DateTimeFormatter.ofPattern("MMM", locale).say(YearMonth.of(2000, it)) }
    /** December in this year, December 2025 in another one */
    fun month(month: YearMonth, today: LocalDate): String = (if (month.year == today.year) monthOnly else this.month).format(month)

    companion object {
        /** The server writes a missing date as empty text. */
        fun read(text: String?): LocalDate? = text?.takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.substring(0, 10)) }.getOrNull() }
        fun month(text: String?): YearMonth? = text?.let { runCatching { YearMonth.parse(it.take(7)) }.getOrNull() }
        /** The clock in "2026-12-24 00:15:00" */
        fun clock(stamp: String): String = stamp.drop(11).take(5)
        fun between(from: LocalDate, to: LocalDate): Int = ChronoUnit.DAYS.between(from, to).toInt()
    }

    /** "2026-10-19", "2026-10" or "2026", as exact as it is known: 19 Oct 2026, Oct 2026, 2026 */
    fun known(text: String): String = read(text)?.let { dated.say(it) } ?: month(text)?.let { monthShort.say(it) } ?: text
}

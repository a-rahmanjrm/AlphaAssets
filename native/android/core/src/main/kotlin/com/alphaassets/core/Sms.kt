package com.alphaassets.core

import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlinx.serialization.Serializable

/** One text message on this phone. [id] is its number in the phone's own list, 0 when it just came in. */
class Sms(val sender: String, val text: String, val at: Long, val id: Long = 0)

/** The phone's own list of messages. */
interface Inbox {
    /** The person lets the app get and read messages. */
    val open: Boolean
    /** What these senders wrote since [from]. Nobody else's messages are read. Null when the list can't be read. */
    fun read(senders: Set<String>, from: Long): List<Sms>?

    /** The names that wrote since [from], without a word of what they wrote. */
    fun names(from: Long): List<String>

    /** For a device without messages. */
    object None : Inbox {
        override val open = false
        override fun read(senders: Set<String>, from: Long) = emptyList<Sms>()
        override fun names(from: Long) = emptyList<String>()
    }
}

/** A message that was dealt with: a fingerprint of its words, never the words. [row] is its number in the phone's list, once it was found there. */
@Serializable
data class Mark(val text: String, val at: Long, val row: Long = 0) {
    companion object {
        /** The phone's list may break the lines in another way. Every other letter counts: 1.50 isn't 150. */
        fun print(text: String): String = MessageDigest.getInstance("SHA-256")
            .digest(text.filterNot { it.isWhitespace() || it.category == CharCategory.FORMAT }.encodeToByteArray()).copyOf(12).let(Base64.getEncoder()::encodeToString)
    }
}

/** Two copies of one text this close to each other are one message. The server says the same. */
internal const val SAME = 3 * 60_000L
private const val LATE = 2 * 86_400_000L

/**
 * Compares the phone's list with what was dealt with. First: the [rows] that nobody dealt with. Second: the [marks], now with the numbers of their rows.
 * Some phones list a message under the time it was sent, which can be long before it came. So a mark may lie up to two days after its row, and the closest one is taken.
 */
internal fun compare(rows: List<Sms>, marks: List<Mark>): Pair<List<Sms>, List<Mark>> {
    val (done, open) = marks.partition { it.row != 0L }
    val known = done.associateBy { it.row }
    val left = rows.filter { known[it.id]?.at != it.at }.toMutableList()
    val free = open.toMutableList()
    val found = mutableListOf<Mark>()
    val pairs = left.flatMap { row -> val text = Mark.print(row.text); free.filter { it.text == text && it.at - row.at in -SAME..LATE }.map { row to it } }
    for ((row, mark) in pairs.sortedBy { (row, mark) -> abs(mark.at - row.at) }) if (row in left && mark in free) {
        left -= row; free -= mark
        found += mark.copy(at = row.at, row = row.id)
    }
    val all = done + free + found
    // The network brings some messages twice. They are one, and the first of them counts.
    val missed = mutableListOf<Sms>()
    for (row in left.sortedBy { it.at }) {
        val text = Mark.print(row.text)
        if ((all + missed.map { Mark(Mark.print(it.text), it.at) }).none { it.text == text && abs(it.at - row.at) <= SAME }) missed += row
    }
    return missed to all
}

private val BANK_NAME = Regex("(?=.*[A-Z])[A-Z0-9 ._&+'/@!-]{2,11}|[0-9]{3,6}")

/** Names and short numbers of banks only. A person's phone number is longer than that, so it is never one, whatever the server says. */
internal fun bankNames(all: List<String>): List<String> = all.map(::senderName).filter(::isSender).distinct().take(60)

/** As the server writes it: MY BANK */
fun senderName(typed: String): String = typed.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)
/** A name of up to eleven characters, or a short number. */
fun isSender(name: String): Boolean = BANK_NAME.matches(name)

/** The server's own clock: 2026-12-24 10:42, or a day alone. */
internal fun moment(text: String): Long? = runCatching {
    val at = if (text.length < 16) LocalDate.parse(text.take(10)).atStartOfDay() else LocalDateTime.parse(text.take(16).replace(' ', 'T'))
    at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}.getOrNull()

// ── one-time codes ──

private const val CODE = """(?:\bOTP\b|one[\s\-]*time\s+(?:pass\w*|pin|code)|verification\s+code|security\s+code|activation\s+code""" +
    """|confirmation\s+code|auth\w*\s+code|pass\s?code|\bCVV2?\b|\bm?PIN\b(?:\s+code)?""" +
    """|(?:ال)?(?:رمز|كود|رقم)\s+(?:ال)?(?:تحقق|تأكيد|تاكيد|تفعيل|سري|أمان|امان|دخول|مرور|تعريف)""" +
    """|كلم[ةه]\s+(?:ال)?(?:سر|مرور)|الرقم\s+السر[يى]|لمرة\s+واحدة)"""
private val CODE_WORD = Regex(CODE, RegexOption.IGNORE_CASE)
private val CODE_SHOWN = Regex(CODE + """[^\d.]{0,40}?(?:\bis\b|\bare\b|:|=|#|هو|هي)?\s*(?<![\d*])\d(?:[\s\-]?\d){3,7}(?![\d*])""" +
    """|(?<![\d*.,/])\d{4,8}\s*(?:is|هو|هي)\s+(?:your|the|رمز|كود|كلمة|الرقم|الرمز)""", RegexOption.IGNORE_CASE)
private val SPACES = Regex(" +")
private val HELP_LINE = Regex("call|اتصل|الاتصال|contact|share|تشارك", RegexOption.IGNORE_CASE)

/**
 * Does this message show a one-time code or a password? Then it stays where it is: the app doesn't write it down and sends it nowhere.
 * These are the clear cases of the server's own rule (is_security_code in bank_sms.py), which throws the unclear ones away as well.
 */
fun showsCode(text: String): Boolean {
    val plain = text.take(1000).filterNot { it.category == CharCategory.FORMAT }.map { if (it.isDigit()) '0' + it.digitToInt() else if (it.isWhitespace()) ' ' else it }.joinToString("").replace(SPACES, " ")
    if (CODE_WORD !in plain) return false
    return CODE_SHOWN.find(plain)?.let { HELP_LINE !in it.value } == true
}

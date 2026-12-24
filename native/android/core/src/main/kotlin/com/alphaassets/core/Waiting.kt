package com.alphaassets.core

import kotlinx.serialization.Serializable

/**
 * A change made on the phone that the server hasn't confirmed. It is saved before the first try and stays until the
 * server has it or the person removes it. [key] makes the server do it once, however often it is sent.
 */
@Serializable
data class Waiting(
    val key: String, val who: String, val database: Int, val method: String, val path: String, val body: String,
    /** What the person sees: "Groceries, EGP 120.00" and "Cash". */
    val title: String, val detail: String = "", val kind: String = OTHER,
    val made: Long, val tries: Int = 0, val next: Long = 0, val state: State = State.WAITING, val refusal: String = "", val code: String = "",
    /** The category picked for a card purchase: the server only takes it once the purchase is there. */
    val category: String = "",
    /** The server found something like it and saved nothing: the person says whether it is the same. */
    val same: Same? = null,
) {
    @Serializable enum class State { WAITING, NEEDS_YOU, TOO_OLD }

    val unsure: Boolean get() = code == Failure.OUTCOME_UNKNOWN

    /** It waited so long that the server may no longer recognise it. Then it only goes when the person says so. */
    fun old(now: Long) = now - made > if (kind == SMS) OLD_SMS else OLD

    companion object {
        const val SPENDING = "spending"
        const val BILL = "bill"
        /** Money given to someone, or got from them. */
        const val DEBT = "debt"
        const val DONATION = "donation"
        const val MESSAGE = "message"
        /** A bank message of this phone, see [BankLine]. */
        const val SMS = "sms"
        const val OTHER = "other"
        private val PAUSES = listOf(5L, 30L, 120L, 600L).map { it * 1000 }
        private const val HOUR = 3_600_000L
        /** The server forgets a key after 7 days. */
        const val OLD = 6 * 24 * HOUR
        /** The server believes the time of a message for 60 days. */
        private const val OLD_SMS = 50 * 24 * HOUR

        fun pause(tries: Int): Long = PAUSES.getOrElse(tries - 1) { HOUR }

        /** The next one to send, in the order they were made. One that needs the person doesn't hold up the others. */
        fun next(all: List<Waiting>, now: Long, atOnce: Boolean): Waiting? {
            val held = mutableSetOf<Pair<String, Int>>()
            for (change in all.sortedBy { it.made }) {
                if (change.state != State.WAITING || change.who to change.database in held) continue
                if (change.old(now)) return change
                if (atOnce || change.next <= now) return change
                held += change.who to change.database            // later ones of this database wait behind it
            }
            return null
        }

        /** What becomes of a change after a try: null means that the server has it. */
        fun after(change: Waiting, failure: Failure?, now: Long): Waiting? = when (failure) {
            null -> null
            is Failure.Refused -> when {
                failure.later -> change.copy(tries = change.tries + 1, next = now + pause(change.tries + 1))
                change.method == "DELETE" && failure.status == 404 && change.tries > 0 -> null      // an earlier try did it
                else -> change.copy(tries = change.tries + 1, state = State.NEEDS_YOU, refusal = failure.message.orEmpty(), code = failure.code)
            }
            is Failure.SignedOut -> change
            else -> change.copy(tries = change.tries + 1, next = now + pause(change.tries + 1))
        }
    }
}

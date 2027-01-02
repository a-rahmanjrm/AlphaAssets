package com.alphaassets.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How the app reads what it wrote down on the phone. What this version doesn't know is skipped: an update must never sign anybody out, nor lose a change that waits. */
val OnPhone = Json { ignoreUnknownKeys = true }

/**
 * What stays on the phone. The Android side seals every row before it is written; tests keep it in memory.
 * Whatever can't be written throws [Failure.NoRoom], so that nobody believes it was saved.
 */
interface Keep {
    /** True when what the phone had kept is lost and the app starts over. The person has to hear about it. */
    val emptied: Boolean
    fun answer(who: String, database: Int, path: String): Kept?
    /** The exception: an answer is only a copy of what the server has. When there is no room for it, it is left out. */
    fun save(who: String, database: Int, path: String, answer: Kept)
    fun forgetAnswers()
    fun waiting(): List<Waiting>
    /** Writes it down in the place of the one called [instead]: both or nothing, so that no change is ever there twice or not at all. */
    fun save(change: Waiting, instead: String = change.key)
    fun remove(key: String)
    fun read(name: String): String?
    fun write(name: String, value: String?)
    /** The full copy: the server's own file with everything this person has. */
    fun copy(): ByteArray?
    fun saveCopy(file: ByteArray?)
}

class Kept(val text: String, val etag: String?, val at: Long)

/** Who is signed in, and where. [user] and [database] are empty until the server said who this is and the person chose. */
@Serializable
data class Session(
    val server: String, val token: String, val user: Me? = null, val database: Database? = null, val databases: List<Database> = emptyList(),
    val twoStep: TwoStep = TwoStep(), val codesLeft: Int = 0, /** See [Start.ribaView]. */ val riba: Boolean = true, val ribaAsked: Boolean = true, /** Null: the server is older than phone numbers. */ val phone: MyPhone? = null, /** The server's day less the phone's, so that "today" is the server's. */ val dayShift: Long = 0) {
    /** Answers and waiting changes belong to one person on one server. */
    val who: String get() = "$server#${user?.id}"
}

/** This phone's own settings. They stay when someone signs out, except the colors and what the phone tells: those are each person's own. */
@Serializable
data class Settings(
    val shade: Shade = Shade.AUTO, val look: SavedLook? = null, val lookUnsent: Boolean = false,
    val lock: Boolean = false, val lockAsked: Boolean = false, val lockAfter: Int = 1, val lastPaidFrom: String = "", val server: String = "", val username: String = "",
    val copiedAt: Long = 0, /** The report goes from paycheck to paycheck, not from month to month. */ val reportCycles: Boolean = false, /** Sending bank messages was offered once. */ val smsAsked: Boolean = false,
    /** The phone tells the bills of the day, and what the server noticed. */ val billNotes: Boolean = false, val alertNotes: Boolean = false, /** The first of them was offered once. */ val notesAsked: Boolean = false,
    /** Said on the sign-in page until someone signs in: what was kept here is lost. */ val emptied: Boolean = false,
    /** The two places at the bottom that the person filled until 2.7, when the bills were always there too. */ val bar: List<String> = emptyList(),
    /** The person's own pages at the bottom, by the app's own names, see [BottomBar]. Null: as it was until 2.7. */ val buttons: List<String>? = null, /** The page opened last, of those that aren't there. */ val recent: String = "", /** How the bills are laid out, and in which order they stand. */ val bills: String = "", val billsBy: String = "",
    /** On a phone with its animations off: the app moves all the same, unless this is false. Null: never picked. */ val moves: Boolean? = null) {
    @Serializable enum class Shade { AUTO, LIGHT, DARK }
}

/** Something that has to be settled before the app can go on. */
enum class Gate { SIGN_IN_AGAIN, TERMS, TWO_STEP_SETUP, CHOOSE_DATABASE }

/**
 * Asks something that may only stumble, like a phone's key store just after an update: up to six times within five seconds.
 * Null means that it really doesn't work. [hopeless] knows the failures that no waiting can mend.
 */
fun <T> patiently(pause: (Long) -> Unit, hopeless: (Exception) -> Boolean = { false }, ask: () -> T): T? {
    for (turn in 0..5) {
        if (turn > 0) pause(75L shl turn)
        try { return ask() } catch (e: Exception) { if (hopeless(e)) return null }
    }
    return null
}

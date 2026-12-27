package com.alphaassets.core

import java.net.URLEncoder
import kotlinx.serialization.Serializable

// A debt that two people of one server keep together, and the phone numbers they find each other by.

/** The person's own number, as the server knows it. An older server says nothing about it. */
@Serializable data class MyPhone(
    val phone: String = "", val confirmed: Boolean = false, /** Others find them by this number or their username. */ val findable: Boolean = true,
    /** Opens WhatsApp at the owner with this person's code already written. Empty when there is nothing to confirm. */ val whatsapp: String = "",
    /** The owner's own switch: new people see their number. Null for everyone else. */ val shown: Boolean? = null)

/** The account somebody in the list is connected with, and how much of what was sent they haven't answered. */
@Serializable data class Linked(val username: String, val waiting: Int = 0)
/** The nearest day on which something open is to be paid back. */
@Serializable data class NextDue(val day: Day = null, val amount: Amount, val owedToMe: Boolean = true)
/** What both have, what the other hasn't answered, and what they were never asked about. The three make the balance. */
@Serializable data class Together(val username: String, val phone: String = "", val agreed: Amount, val waiting: Amount, val rest: Amount)

@Serializable data class Questions(val asks: List<Question> = emptyList())
/** Something the other person wrote, waiting for this person's answer. [text] and [detail] are the server's words, [description] is what the other one typed. */
@Serializable data class Question(
    val id: Int, val ask: String, val from: String, val phone: String = "", val text: String, val detail: String = "", val description: String = "",
    val amount: Amount, val currency: String = "", val person: Whose? = null, val workspace: Where? = null,
    /** Their main currency is another one, so they say how much it is in [myCurrency]. */ val ownAmount: Boolean = false, val myCurrency: String = "",
    /** It is in this person's list already, from an answer before. */ val hasRow: Boolean = false, /** The same money seems to be there already. */ val there: Boolean = false,
    /** The first question of this person: here they can be stopped. */ val first: Boolean = false) {
    /** Who it is in this person's own list. Not [sure]: only a guess. */
    @Serializable data class Whose(val uid: String, val fullName: String, val sure: Boolean = false)
    /** The database it belongs to. */
    @Serializable data class Where(val id: Int, val name: String, val open: Boolean = true)

    val new: Boolean get() = ask == NEW
    val elsewhere: Boolean get() = workspace?.open == false

    companion object {
        const val NEW = "new"
        /** They said no to something of mine. */
        const val DECLINED = "declined"
        /** They deleted what we both had. */
        const val DELETE = "delete"
        /** They chose another day to pay it back. */
        const val DUE = "due"
        /** They keep their own day. */
        const val DUE_NO = "due_no"
    }
}
@Serializable data class Blocked(val id: Int, val username: String)

/** A link that opens WhatsApp at this number with these [words] written. The person sends them, or doesn't. */
fun whatsapp(number: String, words: String): String = "https://wa.me/${number.filter { it in '0'..'9' }}?text=" + URLEncoder.encode(words, "UTF-8").replace("+", "%20")

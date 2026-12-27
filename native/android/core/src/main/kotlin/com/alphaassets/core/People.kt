package com.alphaassets.core

import java.time.LocalDate
import kotlinx.serialization.Serializable

// Who is on this server, who shares what, and where this person is signed in. None of it stays on the phone: it is asked for each time.

/** Somewhere this person is signed in. [current]: this phone. */
@Serializable data class Device(val id: Int, /** What the server calls it. */ val device: String = "", /** In seconds since 1970. */ val lastSeen: Long = 0, val current: Boolean = false)

/** One of this person's databases, with everyone who can open it. */
@Serializable data class SharedDatabase(
    val id: Int, val name: String, val isOwner: Boolean, val ownerName: String = "", val createdAt: String = "", val members: List<Member> = emptyList(), /** They haven't answered yet. */ val invites: List<Invited> = emptyList()) {
    val made: LocalDate? get() = Days.read(createdAt)
}
@Serializable data class Member(val id: Int, val username: String, val role: String = "") { val owner: Boolean get() = role == "owner" }
@Serializable data class Invited(val id: Int, val inviteeName: String)
/** Somebody wants to share a database with this person. */
@Serializable data class Invite(val id: Int, val fromName: String, val workspaceName: String)

/** An account on this server, for whoever runs it. */
@Serializable data class ServerUser(
    val id: Int, val username: String, val role: String = "user", val status: String = "", val createdAt: String = "", /** How many databases they own, and may own. Null: as many as they like. */ val owned: Int = 0, val limit: Int? = null, val maxWorkspaces: Int = 1,
    val twoStep: Flag = false, val canManage: Boolean = false, val phone: String? = null, val phoneConfirmed: Flag = false, /** What they send by WhatsApp to show that the number is theirs. */ val phoneCode: String? = null) {
    val waits: Boolean get() = status == "pending"
    val paused: Boolean get() = status == "suspended"
    val admin: Boolean get() = role == "admin"
    val since: LocalDate? get() = Days.read(createdAt)
}
/** Something the owner or an admin did to an account. [at] in seconds since 1970. */
@Serializable data class UserAction(val at: Long, val actor: String, val action: String, val target: String? = null)

/** Who wants something from this person: databases that others share with them, and how many people wait for their approval. */
data class Visitors(val invites: List<Invite> = emptyList(), val people: Int = 0)

/** What a new database still needs. The server shows it until all of it is done or the person hides it, and never again after that. [finished]: the last one was just done, which it says once. */
@Serializable data class FirstSteps(val show: Boolean = false, val finished: Boolean = false, val steps: List<FirstStep> = emptyList()) : Ends { override val over: Boolean get() = !show && !finished }
@Serializable data class FirstStep(val key: String, val title: String, val detail: String = "", val done: Boolean = false, val href: String = "")

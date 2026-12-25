package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Failure
import com.alphaassets.core.Invite
import com.alphaassets.core.Invited
import com.alphaassets.core.Member
import com.alphaassets.core.Paths
import com.alphaassets.core.Session
import com.alphaassets.core.SharedDatabase
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import kotlinx.serialization.json.JsonObject

/** Which of this person's databases to open, or a first one. What others want to share comes first. */
@Composable
fun ChooseDatabase(session: Session, onBack: (() -> Unit)? = null) {
    val wallet = LocalWallet.current
    val visitors by wallet.visitors.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val online by wallet.online.collectAsStateWithLifecycle()
    var naming by rememberSaveable { mutableStateOf(false) }
    val about = known<List<SharedDatabase>>(Paths.DATABASES).value.orEmpty()
    LaunchedEffect(Unit) { try { wallet.start() } catch (_: Failure) { /* then it's the list from the last time */ } }          // somebody may have shared one
    Page(stringResource(if (session.databases.isEmpty()) R.string.first_database else if (onBack == null) R.string.choose_database else R.string.my_databases), onBack) {
        for (invite in visitors.invites) { Invitation(invite); Gap(8) }
        if (session.databases.isEmpty()) { Words(stringResource(R.string.first_database_text), 16, 500, line = 23); Gap(16) }
        for (database in session.databases) {
            val open = database.id == session.database?.id
            val shared = about.find { it.id == database.id }?.let { d ->
                val others = d.members.filter { !it.owner }.joinToString(", ") { it.username }
                if (!d.isOwner) stringResource(R.string.shared_by, d.ownerName) else if (others.isNotEmpty()) stringResource(R.string.shared_with_who, others) else null
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(shades.panel).clickable(role = Role.Button) { doing.go({ wallet.choose(database) }) { onBack?.invoke() } }.heightIn(68.dp).padding(start = 16.dp, top = 10.dp, end = if (onBack == null) 16.dp else 6.dp, bottom = 10.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Sign(Icons.base, 24, shades.word)
                Column(Modifier.weight(1f)) {
                    Words(database.name, 17, 700, lines = 2)
                    if (shared != null) Words(shared, 14, 500, shades.sub, line = 20)
                }
                if (open) Sign(Icons.check, 22, shades.word, says = stringResource(R.string.open_now))
                if (onBack != null) { val go = LocalGo.current; IconButton(Icons.more, stringResource(R.string.about_database, database.name), { go(Place.Database(database.id)) }) }
            }
            Gap(8)
        }
        if (!naming) Refusal(doing)
        if (session.databases.isNotEmpty()) Gap(8)
        QuietButton(stringResource(R.string.new_database), { naming = true }, Modifier.fillMaxWidth(), Icons.plus, enabled = online, high = 56.dp)
        Gap(24)
    }
    if (naming) NoteSheet(stringResource(R.string.new_database), "", { naming = false; doing.problem = null }, limit = 60, sub = stringResource(R.string.new_database_text), button = stringResource(R.string.create), doing = doing, label = stringResource(R.string.name)) {
        doing.go({ wallet.newDatabase(it) }) { naming = false; onBack?.invoke() }
    }
}

/** Somebody wants to share a database. Nothing of it is seen before the person says yes. */
@Composable
private fun Invitation(invite: Invite) = Panel(Modifier.fillMaxWidth()) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    fun say(yes: Boolean) = doing.go({ wallet.answer(invite, yes); voice.say(res.getString(if (yes) R.string.invite_accepted else R.string.invite_declined)) })
    Words(stringResource(R.string.invite_from, invite.fromName, invite.workspaceName), 16, 700, line = 22)
    Words(stringResource(R.string.invite_text), 14, 500, shades.sub, Modifier.padding(top = 2.dp), line = 20)
    Gap(10)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    Abreast {
        QuietButton(stringResource(R.string.accept), { say(true) }, fill = shades.accent, ink = shades.onAccent, enabled = online && !doing.busy)
        QuietButton(stringResource(R.string.decline), { say(false) }, fill = shades.up, enabled = online && !doing.busy)
    }
}

private const val NAME = "name"
private const val SHARE = "share"
private const val DELETE = "delete"
private const val LEAVE = "leave"

/** One database: whose it is, who else opens it, and what can be done with it. */
@Composable
fun DatabasePage(id: Int, session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val shown = known<List<SharedDatabase>>(Paths.DATABASES)
    val name = session.databases.find { it.id == id }?.name
    LaunchedEffect(name == null) { if (name == null) onBack() }                       // it was deleted or left, here or on another device
    val d = shown.value?.find { it.id == id }
    val path = "${Paths.DATABASES}/$id"
    /** Somebody who can open it, when they are about to be removed. */
    var going by rememberSaveable { mutableStateOf<Int?>(null) }
    var asked by rememberSaveable { mutableStateOf("") }
    val close = { asked = ""; going = null; doing.problem = null }
    fun change(method: String, path: String, said: Int, fields: JsonObject = body()) = doing.go({ wallet.changeDatabases(method, path, fields); voice.say(res.getString(said)) }) { close() }
    Page(name.orEmpty(), onBack, end = { if (d?.isOwner == true) More(d.name, listOf(Option(stringResource(R.string.rename), Icons.edit) { asked = NAME }, Option(stringResource(R.string.delete), Icons.trash) { asked = DELETE })) }) {
        if (d == null) { Nothing(shown); return@Page }
        Panel(Modifier.fillMaxWidth()) {
            Fact(stringResource(R.string.role_owner), if (d.isOwner) stringResource(R.string.you) else d.ownerName)
            Fact(stringResource(R.string.created), d.made?.let { days.short(it, wallet.today()) } ?: "–")
        }
        val others = d.members.filter { !it.owner && it.id != session.user?.id }
        Title(stringResource(if (d.isOwner) R.string.shared_with else R.string.also_shared_with))
        Gap(4)
        if (asked.isEmpty() && going == null) Refusal(doing, Modifier.padding(bottom = 8.dp))
        if (others.isEmpty() && d.invites.isEmpty()) Words(stringResource(if (d.isOwner) R.string.shared_with_nobody else R.string.nobody_else), 15, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 21)
        for (member: Member in others) { WithButton(member.username, stringResource(R.string.can_change_all), stringResource(R.string.remove).takeIf { d.isOwner }, doing) { going = member.id }; Gap(6) }
        if (d.isOwner) for (invited: Invited in d.invites) { WithButton(invited.inviteeName, stringResource(R.string.invited), stringResource(R.string.take_back), doing) { change("DELETE", "$path/invites/${invited.id}", R.string.taken_back) }; Gap(6) }
        Gap(14)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp))
        if (d.isOwner) MainButton(stringResource(R.string.share_it), { asked = SHARE }, enabled = online)
        else QuietButton(stringResource(R.string.leave_database), { asked = LEAVE }, Modifier.fillMaxWidth(), Icons.out, enabled = online, high = 54.dp)
        Gap(24)
    }
    if (d == null) return
    d.members.find { it.id == going }?.let { Sure(stringResource(R.string.remove_person_ask, it.username), stringResource(R.string.remove_person_text, d.name), stringResource(R.string.remove), doing, close, stringResource(R.string.not_now)) { change("DELETE", "$path/members/${it.id}", R.string.removed) } }
    when (asked) {
        NAME -> NoteSheet(stringResource(R.string.rename), d.name, close, limit = 60, button = stringResource(R.string.save), doing = doing, label = stringResource(R.string.name)) { change("PUT", path, R.string.renamed, body("name" to it)) }
        SHARE -> NoteSheet(stringResource(R.string.share_database, d.name), "", close, limit = 64, sub = stringResource(R.string.share_database_text), button = stringResource(R.string.send_invitation), doing = doing, label = stringResource(R.string.their_username), keyboard = lastTyped) { username ->
            // The answer is the same whether or not that person exists, so it is the server's to word.
            doing.go({ voice.say(wallet.change("POST", "$path/members", body("username" to username)).json.word("message") + ".") }) { close() }
        }
        DELETE -> Sure(stringResource(R.string.delete_database_ask, d.name), stringResource(R.string.delete_database_text), stringResource(R.string.delete), doing, close) { change("DELETE", path, R.string.deleted) }
        LEAVE -> Sure(stringResource(R.string.leave_database_ask, d.name), stringResource(R.string.leave_database_text), stringResource(R.string.leave), doing, close, stringResource(R.string.not_now)) { change("DELETE", "$path/members/${session.user?.id}", R.string.left_it) }
    }
}

package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Days
import com.alphaassets.core.Failure
import com.alphaassets.core.Once
import com.alphaassets.core.Paths
import com.alphaassets.core.ServerUser
import com.alphaassets.core.Session
import com.alphaassets.core.UserAction
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.sendText
import java.math.BigDecimal

// Who uses this server, for its owner and the admins they chose.

/** What can be done with somebody's account. */
private enum class Deed { REJECT, NUMBER, LIMIT, LINK, TWO_STEP, ROLE, PAUSE, DELETE }

@Composable
fun PeoplePage(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val owner = session.user?.owner == true
    val shown = known<List<ServerUser>>(Paths.USERS)
    val log = if (owner) known<List<UserAction>>(Paths.USER_LOG).value.orEmpty() else emptyList()
    val once by wallet.once.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var who by rememberSaveable { mutableIntStateOf(0) }
    var deed by rememberSaveable { mutableStateOf<Deed?>(null) }
    val close = { who = 0; deed = null; doing.problem = null }
    fun change(method: String, path: String, said: Int, fields: kotlinx.serialization.json.JsonObject = body()) = doing.go({ wallet.change(method, "${Paths.USERS}/$path", fields); voice.say(res.getString(said)); wallet.lookForVisitors() }) { close() }
    val people = shown.value.orEmpty()
    ListPage(stringResource(R.string.people), shown, listOfNotNull(Paths.USERS, Paths.USER_LOG.takeIf { owner }), onBack) {
        val (waiting, others) = people.partition { it.waits }
        item("refused") { if (who == 0) Refusal(doing) }
        item("waiting") { Title(stringResource(R.string.waiting_for_approval)) }
        if (waiting.isEmpty()) item("nobody") { Words(stringResource(R.string.nobody_waits), 15, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 21) }
        items(waiting, { it.id }) { person -> Newcomer(person, doing, { came -> change("POST", "${person.id}/approve", R.string.approved, if (came) body("phone_confirmed" to true) else body()) }) { who = person.id; deed = Deed.REJECT } }
        item("where") { Words(stringResource(R.string.sign_up_where, session.server.substringAfter("://")), 14, 500, shades.sub, Modifier.padding(4.dp, 4.dp), line = 20) }
        item("everyone") { Title(stringResource(R.string.everyone)) }
        items(others, { it.id }) { person -> Item(person.username, about(person, person.id == session.user?.id), onClick = if (person.canManage) { { who = person.id } } else null) }
        if (owner) {
            item("two-step") { EveryoneTwoStep(session) }
            item("log") { Title(stringResource(R.string.account_actions)) }
            if (log.isEmpty()) item("nothing") { Words(stringResource(R.string.no_actions), 15, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 21) }
            items(log) { Item(listOfNotNull("${it.actor} ${it.action}", it.target?.ifEmpty { null }).joinToString(": "), near(it.at * 1000).replaceFirstChar(Char::uppercase)) }
        }
    }
    if (once.reset.isNotEmpty()) return ResetLink(once)
    val person = people.find { it.id == who } ?: return
    val name = person.username
    when (deed) {
        null -> OnePerson(person, owner, about(person, false), close, { change("POST", "${person.id}/restore", R.string.active_again) }, doing) { deed = it }
        Deed.REJECT -> Sure(stringResource(R.string.reject_ask, name), stringResource(R.string.reject_text), stringResource(R.string.reject), doing, close, stringResource(R.string.not_now)) { change("POST", "${person.id}/reject", R.string.rejected) }
        Deed.NUMBER -> Sure(stringResource(R.string.is_their_number, number(person.phone)), stringResource(R.string.is_their_number_text, person.phoneCode.orEmpty()), stringResource(R.string.yes_confirm), doing, close, stringResource(R.string.not_now)) { change("POST", "${person.id}/phone", R.string.number_confirmed) }
        Deed.PAUSE -> Sure(stringResource(R.string.pause_ask, name), stringResource(R.string.pause_text), stringResource(R.string.pause), doing, close, stringResource(R.string.not_now)) { change("POST", "${person.id}/suspend", R.string.paused) }
        Deed.LIMIT -> AskNumber(stringResource(R.string.databases_for, name), person.maxWorkspaces.toBigDecimal(), close, Accepts(BigDecimal.ONE, BigDecimal(50), whole = true), stringResource(R.string.unit_databases), doing, stringResource(R.string.databases_for_text, person.owned)) {
            change("PUT", "${person.id}/limit", R.string.limit_saved, body("max_workspaces" to it.toInt()))
        }
        Deed.LINK -> AskPassword(stringResource(R.string.reset_link_ask, name), stringResource(R.string.reset_link_text), stringResource(R.string.make_link), doing, close) { password -> doing.go({ wallet.resetLink(person, password) }) { close() } }
        Deed.TWO_STEP -> AskPassword(stringResource(R.string.two_step_off_ask, name), stringResource(R.string.two_step_off_text), stringResource(R.string.turn_off), doing, close) { change("POST", "${person.id}/two-step-off", R.string.turned_off, body("password" to it)) }
        Deed.ROLE -> AskPassword(stringResource(if (person.admin) R.string.remove_admin_ask else R.string.make_admin_ask, name), stringResource(if (person.admin) R.string.remove_admin_text else R.string.make_admin_text), stringResource(if (person.admin) R.string.remove_admin else R.string.make_admin), doing, close) {
            change("POST", "${person.id}/role", R.string.saved, body("role" to if (person.admin) "user" else "admin", "password" to it))
        }
        Deed.DELETE -> AskPassword(stringResource(R.string.delete_name, name), stringResource(R.string.delete_user_text), stringResource(R.string.delete), doing, close) { change("DELETE", "${person.id}", R.string.deleted, body("password" to it)) }
    }
}

/** Admin, paused, 1 of 3 databases, joined 24 Dec */
@Composable
private fun about(person: ServerUser, me: Boolean): String {
    val most = person.limit
    return listOf(
        if (me) stringResource(R.string.tag_you) else "", roleName(person.role), if (person.paused) stringResource(R.string.tag_paused) else "", if (person.twoStep) stringResource(R.string.tag_two_step) else "",
        if (most == null) pluralStringResource(R.plurals.databases_count, person.owned, person.owned) else stringResource(R.string.n_of_databases, person.owned, most),
        if (person.phone.isNullOrEmpty()) "" else if (person.phoneConfirmed) number(person.phone) else stringResource(R.string.number_unconfirmed, number(person.phone)),
        stringResource(R.string.joined, person.since?.let { days.short(it, LocalWallet.current.today()) } ?: "–"),
    ).filter { it.isNotEmpty() }.joinToString(", ").replaceFirstChar(Char::uppercase)
}

/** Somebody who signed up and can't sign in yet. */
@Composable
private fun Newcomer(person: ServerUser, doing: Doing, onApprove: (Boolean) -> Unit, onReject: () -> Unit) = Panel(Modifier.fillMaxWidth()) {
    var came by rememberSaveable(person.id) { mutableStateOf(false) }
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    Words(person.username, 17, 700, line = 23)
    Words(stringResource(R.string.signed_up_on, "${near(person.since)}, ${Days.clock(person.createdAt)}"), 14, 500, shades.sub, line = 20)
    if (!person.phone.isNullOrEmpty() && !person.phoneConfirmed) {
        Words(stringResource(R.string.number_and_code, number(person.phone), person.phoneCode.orEmpty()), 15, 700, Color.Unspecified, Modifier.padding(top = 6.dp), line = 21)
        ToggleRow(stringResource(R.string.code_came), came, { came = it }, 14, 500, enabled = online && !doing.busy)
    }
    Gap(10)
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    Abreast {
        QuietButton(stringResource(R.string.approve), { onApprove(came) }, fill = shades.accent, ink = shades.onAccent, enabled = online && !doing.busy)
        QuietButton(stringResource(R.string.reject), onReject, fill = shades.up, enabled = online && !doing.busy)
    }
}

/** One person, with everything that can be done with their account. */
@Composable
private fun OnePerson(person: ServerUser, owner: Boolean, about: String, onClose: () -> Unit, onResume: () -> Unit, doing: Doing, onAsk: (Deed) -> Unit) = Sheet(onClose, person.username, about) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    @Composable fun one(name: Int, icon: ImageVector, what: () -> Unit) = QuietButton(stringResource(name), what, Modifier.fillMaxWidth().padding(bottom = 8.dp), icon, enabled = online && !doing.busy, high = 54.dp)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    if (person.paused) one(R.string.resume, Icons.restore, onResume)
    if (!person.phone.isNullOrEmpty() && !person.phoneConfirmed) one(R.string.confirm_number, Icons.check) { onAsk(Deed.NUMBER) }
    if (person.role == "user") one(R.string.databases_allowed, Icons.base) { onAsk(Deed.LIMIT) }
    one(R.string.make_reset_link, Icons.lock) { onAsk(Deed.LINK) }
    if (person.twoStep) one(R.string.two_step_off, Icons.shield) { onAsk(Deed.TWO_STEP) }
    if (owner && !person.paused) one(if (person.admin) R.string.remove_admin else R.string.make_admin, Icons.person) { onAsk(Deed.ROLE) }
    if (!person.paused) one(R.string.pause, Icons.close) { onAsk(Deed.PAUSE) }
    one(R.string.delete, Icons.trash) { onAsk(Deed.DELETE) }
}

/** The link that sets a new password for somebody. The server shows it this once, and it is gone when the sheet closes. */
@Composable
private fun ResetLink(once: Once) {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    Sheet({ wallet.shownOnce() }, stringResource(R.string.reset_link_for, once.whose), stringResource(R.string.reset_link_send)) {
        Panel(Modifier.fillMaxWidth()) { SelectionContainer { Words(once.reset, 16, 600, line = 23) } }
        Gap(10)
        Abreast {
            QuietButton(stringResource(R.string.send), { context.sendText(once.reset) }, icon = Icons.send, fill = shades.accent, ink = shades.onAccent, high = 54.dp)
            CopyButton(R.string.copy, high = 54.dp) { once.reset }
        }
    }
}

/** The owner can ask everyone for two steps. When they don't have it themselves, they are the first to set it up. */
@Composable
private fun EveryoneTwoStep(session: Session) {
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val flips = rememberFlips(session.twoStep.everyone)
    var asking by remember { mutableStateOf(false) }
    val on = flips.on(EVERYONE, session.twoStep.everyone)
    fun turn(to: Boolean) = flips.turn(EVERYONE, to) {
        wallet.change("PUT", "${Paths.USERS}/two-step", body("on" to to))
        try { wallet.start() } catch (_: Failure) { /* it is saved: the next opening shows it */ }
    }
    Title(stringResource(R.string.two_step))
    Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
        ToggleRow(stringResource(R.string.everyone_two_step), on, { if (it && !session.twoStep.on) asking = true else turn(it) }, 16, 700, stringResource(R.string.everyone_two_step_text), online)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 6.dp))
    }
    if (asking) Sure(stringResource(R.string.everyone_two_step_ask), stringResource(R.string.everyone_two_step_you), stringResource(R.string.turn_on), rememberDoing(), { asking = false }, stringResource(R.string.not_now)) { asking = false; turn(true) }
}

private const val EVERYONE = "everyone"

package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Device
import com.alphaassets.core.Me
import com.alphaassets.core.Paths
import com.alphaassets.core.Session
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

// What belongs to the person and not to their money: who they are on the server, their password and codes, and where they are signed in.

private const val OUT = "out"
private const val GONE = "delete"

/** Owner or Admin. An ordinary account has no word for it. */
@Composable
fun roleName(role: String): String = when (role) { "owner" -> stringResource(R.string.role_owner); "admin" -> stringResource(R.string.role_admin); else -> "" }

@Composable
fun MyAccount(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val visitors by wallet.visitors.collectAsStateWithLifecycle()
    val devices = known<List<Device>>(Paths.DEVICES).value
    val me = session.user ?: Me(0, "")
    var asked by rememberSaveable { mutableStateOf("") }
    Page(stringResource(R.string.account), onBack, end = { IconButton(Icons.out, stringResource(R.string.sign_out), { asked = OUT }) }) {
        Panel(Modifier.fillMaxWidth()) {
            Words(me.username, 22, 800, tight = -2f, line = 30)
            Words(listOf(roleName(me.role), session.server.substringAfter("://")).filter { it.isNotEmpty() }.joinToString(", "), 15, 500, shades.sub, line = 21)
        }
        Gap(8)
        if (session.codesLeft == 0) { Notice(stringResource(R.string.no_codes_yet), Icons.info, { go(Place.Codes) }); Gap(8) }
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            if (me.runs) MenuRow(Icons.person, stringResource(R.string.people), if (visitors.people > 0) pluralStringResource(R.plurals.people_waiting, visitors.people, visitors.people) else stringResource(R.string.people_what), { go(Place.People) })
            val invited = visitors.invites.size
            MenuRow(Icons.base, stringResource(R.string.my_databases), if (invited > 0) pluralStringResource(R.plurals.invitations, invited, invited) else session.databases.joinToString(", ") { it.name }, { go(Place.Databases) })
        }
        Gap(8)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            MenuRow(Icons.lock, stringResource(R.string.change_password), onClick = { go(Place.Password) })
            MenuRow(Icons.shield, stringResource(R.string.two_step), stringResource(if (session.twoStep.on) R.string.on else R.string.off), { go(Place.TwoStep) })
            MenuRow(Icons.page, stringResource(R.string.recovery_codes), if (session.codesLeft == 0) stringResource(R.string.none) else stringResource(R.string.n_unused, session.codesLeft), { go(Place.Codes) })
            val others = devices?.count { !it.current }
            MenuRow(Icons.phone, stringResource(R.string.devices), when (others) { null -> ""; 0 -> stringResource(R.string.only_this_phone); else -> pluralStringResource(R.plurals.this_and_others, others, others) }, { go(Place.Devices) })
        }
        Gap(8)
        session.phone?.let { mine ->
            Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
                MenuRow(Icons.call, stringResource(R.string.phone_number), if (mine.phone.isEmpty()) stringResource(R.string.none) else stringResource(if (mine.confirmed) R.string.number_confirmed_is else R.string.number_unconfirmed_is, number(mine.phone)), { go(Place.Number) })
            }
            Gap(8)
        }
        InterestView()
        // The owner's account runs the server: it can't be deleted.
        if (!me.owner) { Gap(8); Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) { MenuRow(Icons.trash, stringResource(R.string.delete_account), onClick = { asked = GONE }) } }
        Gap(24)
    }
    when (asked) {
        OUT -> SignOutSheet { asked = "" }
        GONE -> {
            val voice = LocalVoice.current
            val doing = rememberDoing()
            val gone = stringResource(R.string.account_deleted)
            AskPassword(stringResource(R.string.delete_account_ask), stringResource(R.string.delete_account_text), stringResource(R.string.delete_account), doing, { asked = "" }, {
                QuietButton(stringResource(R.string.save_data_first), { asked = ""; go(Place.MyCopy) }, Modifier.fillMaxWidth(), Icons.save)
                Gap(12)
            }) { password -> doing.go({ wallet.deleteAccount(password); voice.say(gone) }) }
        }
    }
}

/** Whether this person sees bank interest as riba. People differ on it, so nobody but them decides or sees it. */
@Composable
private fun InterestView() {
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 12.dp)) {
        ToggleRow(stringResource(R.string.interest_view_on), seesRiba, { on -> doing.go({ wallet.ribaView(on) }) }, 16, 700, stringResource(R.string.interest_view_text), online && !doing.busy)
        Refusal(doing)
    }
}

/** Something that needs the person themselves, not only their open phone: they type their own password for it. [more] stands above the field, to be read first. */
@Composable
fun AskPassword(title: String, text: String, yes: String, doing: Doing, onClose: () -> Unit, more: (@Composable ColumnScope.() -> Unit)? = null, onYes: (String) -> Unit) = Sheet(onClose, title, text) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    val password = remember { TextFieldState() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (more == null) focus.requestFocus() }
    val can = password.text.isNotEmpty() && online
    fun go() { if (can && !doing.busy) onYes(password.text.toString()) }
    more?.invoke(this)
    Field(password, stringResource(R.string.your_password), Modifier.focusRequester(focus), lastTyped, done = { go() }, secret = true, fills = ContentType.Password)
    Gap(12)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    MainButton(yes, ::go, enabled = can, busy = doing.busy)
}

/** Another password. This phone stays signed in, and goes on sending the bank's messages when it does that. */
@Composable
fun PasswordPage(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val from = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val about = welcome(session.server, quiet = true)
    val current = remember { TextFieldState() }
    val (first, second) = remember { TextFieldState() to TextFieldState() }
    val can = current.text.isNotEmpty() && first.text.isNotEmpty() && online
    fun go() {
        if (!can) return
        if (first.text.toString() != second.text.toString()) { doing.problem = from.getString(R.string.passwords_differ); return }
        doing.go({ wallet.changePassword(current.text.toString(), first.text.toString()); voice.say(from.getString(R.string.password_changed)) }) { onBack() }
    }
    Page(stringResource(R.string.change_password), onBack) {
        Words(stringResource(R.string.change_password_text), 16, 500, line = 23)
        Gap(16)
        Field(current, stringResource(R.string.current_password), keyboard = asTyped, secret = true, fills = ContentType.Password)
        Gap(10)
        newPassword(first, second, about?.passwordRules.orEmpty(), ::go)
        Gap(14)
        Refusal(doing, Modifier.padding(bottom = 12.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.save_password), ::go, enabled = can, busy = doing.busy)
        Gap(24)
    }
}

/** How many recovery codes are left, and new ones. They are shown on a page of their own, see [SaveCodes]. */
@Composable
fun CodesPage(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val password = remember { TextFieldState() }
    val can = password.text.isNotEmpty() && online
    fun go() { if (can) doing.go({ wallet.newCodes(password.text.toString()) }) }
    Page(stringResource(R.string.recovery_codes), onBack) {
        Words(if (session.codesLeft == 0) stringResource(R.string.no_codes_yet) else pluralStringResource(R.plurals.codes_left, session.codesLeft, session.codesLeft), 16, 500, line = 23)
        Words(stringResource(R.string.codes_what), 15, 500, shades.sub, Modifier.padding(top = 8.dp), line = 21)
        Gap(18)
        Field(password, stringResource(R.string.your_password), keyboard = lastTyped, done = { go() }, secret = true, fills = ContentType.Password)
        Gap(14)
        Refusal(doing, Modifier.padding(bottom = 12.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.make_codes), ::go, enabled = can, busy = doing.busy)
        Gap(24)
    }
}

/** Where this person is signed in. */
@Composable
fun DevicesPage(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val shown = known<List<Device>>(Paths.DEVICES)
    var leaving by remember { mutableStateOf(false) }
    val out = stringResource(R.string.signed_out_there)
    ListPage(stringResource(R.string.devices), shown, listOf(Paths.DEVICES), onBack) {
        item { Refusal(doing) }
        items(shown.value.orEmpty().sortedByDescending { it.current }, { it.id }) { device ->
            WithButton(device.device, if (device.current) stringResource(R.string.this_device) else stringResource(R.string.last_used, near(device.lastSeen * 1000)), stringResource(R.string.sign_out).takeUnless { device.current }, doing) {
                doing.go({ wallet.change("DELETE", "${Paths.DEVICES}/${device.id}"); voice.say(out) })
            }
        }
        item { QuietButton(stringResource(R.string.out_everywhere), { leaving = true }, Modifier.fillMaxWidth().padding(top = 10.dp), Icons.out, high = 54.dp) }
    }
    if (leaving) SignOutSheet(everywhere = true) { leaving = false }
}

/** A line of a list with a button of its own. It changes something on the server, so it needs a connection. */
@Composable
fun WithButton(title: String, sub: String, button: String?, doing: Doing, fill: Color = shades.panel, onClick: () -> Unit) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(fill).heightIn(64.dp).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
        Beside({ if (button != null) QuietButton(button, onClick, fill = if (fill == shades.up) shades.panel else shades.up, enabled = online && !doing.busy) }, middle = true) {
            Column {
                Words(title, 15, 700, line = 20, lines = 4)
                if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18)
            }
        }
    }
}

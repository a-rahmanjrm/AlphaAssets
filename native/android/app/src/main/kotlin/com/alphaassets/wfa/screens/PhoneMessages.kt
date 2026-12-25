package com.alphaassets.wfa.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Paths
import com.alphaassets.core.Senders
import com.alphaassets.core.Session
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.sms.PhoneInbox

/** How it stands with the bank messages of this phone. [NONE]: a device that gets no messages. */
enum class PhoneLine { NONE, OFF, ON, ENDED, NOT_ALLOWED;
    /** Money is moving that the app doesn't hear of. */
    val stopped get() = this == ENDED || this == NOT_ALLOWED
}

/** Read again whenever the person comes back to the app: they may have been in the phone's settings. */
@Composable
fun <T> onReturn(read: (Context) -> T): T {
    val context = LocalContext.current
    var now by remember { mutableStateOf(read(context)) }
    LifecycleResumeEffect(Unit) { now = read(context); onPauseOrDispose { } }
    return now
}

@Composable
fun phoneLine(): PhoneLine {
    val link by LocalWallet.current.bank.link.collectAsStateWithLifecycle()
    val (possible, allowed) = onReturn { PhoneInbox.possible(it) to PhoneInbox.allowed(it) }
    val now = link
    return when { now?.ended == true -> PhoneLine.ENDED; now != null && !allowed -> PhoneLine.NOT_ALLOWED; now != null -> PhoneLine.ON; possible -> PhoneLine.OFF; else -> PhoneLine.NONE }
}

/** The bank messages that are still here because one of them couldn't go out. One that is only just on its way isn't worth a word. */
@Composable
fun stuckTexts(): List<Waiting> {
    val texts by LocalWallet.current.bank.texts.collectAsStateWithLifecycle()
    return if (texts.any { it.tries > 0 || it.state != Waiting.State.WAITING }) texts else emptyList()
}

/** "3 changes waiting to be sent", or null when everything is on the server. */
@Composable
fun unsentWords(): String? {
    val changes by LocalWallet.current.waiting.collectAsStateWithLifecycle()
    val (n, texts) = changes.size to stuckTexts().size
    return if (n + texts == 0) null else pluralStringResource(if (texts == 0) R.plurals.changes_waiting else if (n == 0) R.plurals.texts_waiting else R.plurals.both_waiting, n + texts, n + texts)
}

/** This phone sends the bank's messages to the server by itself: turning it on and off, and what to do when the phone gets in the way. */
@Composable
fun PhoneMessages(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val link by wallet.bank.link.collectAsStateWithLifecycle()
    val line = phoneLine()
    val allowed = onReturn { PhoneInbox.allowed(it) }
    val doing = rememberDoing()
    val open = session.database!!
    /** The phone said no, so its own settings are the way. Whoever comes back from there with a yes needn't tap again. */
    var refused by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    /** The bank doesn't seem to text this phone. */
    var strange by rememberSaveable { mutableStateOf(false) }
    val said = if (line == PhoneLine.NONE) null else known<Senders>(Paths.SENDERS).value
    var naming by rememberSaveable { mutableStateOf(false) }

    fun tell(found: Int?, none: Int) = voice.say(when { found == null -> res.getString(R.string.cant_look); found == 0 -> res.getString(none); else -> res.getQuantityString(R.plurals.found_missed, found, found) })
    fun connect(sure: Boolean = false) = doing.go({ sure || wallet.bank.texted(link?.senders ?: said?.senders.orEmpty()) != false }) { if (it) tell(wallet.bank.connect(), R.string.phone_is_on) else strange = true }
    fun allow() { refused = false; if (link == null || line == PhoneLine.ENDED) connect() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (PhoneInbox.allowed(context)) allow() else refused = true }
    fun start() = if (allowed) connect() else ask.launch(PhoneInbox.NEEDED + if (Build.VERSION.SDK_INT >= 33) arrayOf(android.Manifest.permission.POST_NOTIFICATIONS) else emptyArray())
    LaunchedEffect(allowed) { if (allowed && refused) allow() }

    Page(stringResource(R.string.from_this_phone), onBack) {
        when (line) {
            PhoneLine.NONE -> Words(stringResource(R.string.phone_has_none), 16, 500, line = 23)
            PhoneLine.OFF -> {
                Words(stringResource(R.string.phone_messages_text), 16, 500, line = 23)
                Gap(16)
                if (said != null) From(said.senders) { naming = true }
                if (said?.phoneLinked == true) { Gap(8); Notice(stringResource(R.string.other_phone), Icons.info, null, loud = false) }
                Words(stringResource(R.string.starts_from, open.name), 15, 500, shades.sub, Modifier.padding(4.dp, 14.dp), line = 22)
                Refusal(doing)
                Gap(8)
                if (refused) Refused() else MainButton(stringResource(R.string.turn_on), ::start, enabled = said?.senders?.isEmpty() != true, busy = doing.busy)
            }
            PhoneLine.ENDED -> {
                Words(stringResource(R.string.messages_stopped_text), 18, 700, line = 25)
                Words(stringResource(R.string.line_ended_text), 16, 500, shades.sub, Modifier.padding(vertical = 10.dp), line = 23)
                Refusal(doing)
                Gap(8)
                if (refused) Refused() else MainButton(stringResource(R.string.connect_again), ::start, busy = doing.busy)
                Gap(8)
                QuietButton(stringResource(R.string.turn_off), { leaving = true }, Modifier.fillMaxWidth(), enabled = !doing.busy)
            }
            PhoneLine.NOT_ALLOWED -> {
                Words(stringResource(R.string.not_allowed), 18, 700, line = 25)
                Words(stringResource(R.string.not_allowed_text), 16, 500, shades.sub, Modifier.padding(vertical = 10.dp), line = 23)
                if (refused) Refused() else MainButton(stringResource(R.string.allow_again), ::start)
                Gap(8)
                QuietButton(stringResource(R.string.turn_off), { leaving = true }, Modifier.fillMaxWidth())
            }
            PhoneLine.ON -> link?.let { on ->
                val left = stuckTexts()
                Panel(Modifier.fillMaxWidth()) {
                    Words(stringResource(R.string.phone_is_on), 20, 800, tight = -1f, line = 28)
                    Words(stringResource(R.string.goes_to, on.name), 15, 500, shades.sub, line = 21)
                    Gap(12)
                    Words(stringResource(R.string.last_message), 14, 600, shades.sub, line = 19)
                    Words(if (on.lastAt == 0L) stringResource(R.string.none_yet) else "${on.last}, ${moment(on.lastAt)}", 15, 700, line = 21)
                }
                Gap(8)
                From(on.senders, if (on.database == open.id && said != null) ({ naming = true }) else null)
                if (left.isNotEmpty()) { val go = LocalGo.current; Gap(8); Notice(pluralStringResource(R.plurals.texts_waiting, left.size, left.size), Icons.clock, { go(Place.Unsent) }, loud = false) }
                if (on.database != open.id) {
                    Gap(8)
                    Panel(Modifier.fillMaxWidth()) {
                        Words(stringResource(R.string.other_database, on.name, open.name), 15, 500, line = 21)
                        Gap(10)
                        QuietButton(stringResource(R.string.send_to, open.name), { moving = true }, Modifier.fillMaxWidth(), fill = shades.up, enabled = !doing.busy)
                    }
                }
                if (on.late > 0) {
                    Gap(8)
                    Panel(Modifier.fillMaxWidth()) {
                        Words(pluralStringResource(R.plurals.came_late, on.late, on.late), 16, 700, line = 22)
                        Words(stringResource(R.string.came_late_text), 15, 500, shades.sub, Modifier.padding(top = 4.dp), line = 21)
                        Gap(10)
                        QuietButton(stringResource(R.string.open_settings), { context.appSettings() }, Modifier.fillMaxWidth(), fill = shades.up)
                        Gap(8)
                        QuietButton(stringResource(R.string.done), { doing.go({ wallet.bank.lateRead() }) }, Modifier.fillMaxWidth(), fill = shades.up)
                    }
                }
                if (!onReturn { NotificationManagerCompat.from(it).areNotificationsEnabled() }) {
                    Gap(8)
                    NotesOff(stringResource(R.string.notes_off))
                }
                Gap(14)
                Refusal(doing)
                Gap(8)
                QuietButton(stringResource(R.string.look_for_missed), { doing.go({ wallet.bank.search() }) { tell(it, R.string.none_missed) } }, Modifier.fillMaxWidth(), enabled = !doing.busy, high = 56.dp)
                Gap(8)
                QuietButton(stringResource(R.string.turn_off), { leaving = true }, Modifier.fillMaxWidth(), enabled = !doing.busy, high = 56.dp)
            }
        }
        Gap(24)
    }
    if (naming && said != null) Names(said) { naming = false }
    if (leaving) Sheet({ leaving = false }, stringResource(R.string.stop_messages), stringResource(R.string.stop_messages_text)) {
        val left = wallet.bank.texts.collectAsStateWithLifecycle().value.size
        if (left > 0) { Words(pluralStringResource(R.plurals.stop_unsent, left, left), 15, 600, line = 21); Gap(12) }
        MainButton(stringResource(R.string.turn_off), { leaving = false; voice.hush(); doing.go({ wallet.bank.disconnect() }) })
        Gap(8)
        QuietButton(stringResource(R.string.keep_it_on), { leaving = false }, Modifier.fillMaxWidth())
    }
    if (strange) Sheet({ strange = false }, stringResource(R.string.bank_texts_here), stringResource(R.string.bank_texts_here_text)) {
        if (said?.phoneLinked == true) { Words(stringResource(R.string.other_would_stop), 15, 600, line = 21); Gap(12) }
        MainButton(stringResource(R.string.yes_turn_on), { strange = false; connect(sure = true) })
        Gap(8)
        QuietButton(stringResource(R.string.not_now), { strange = false }, Modifier.fillMaxWidth())
    }
    if (moving) Sheet({ moving = false }, stringResource(R.string.send_to_title, open.name), stringResource(R.string.send_to_text, open.name, link?.name.orEmpty())) {
        MainButton(stringResource(R.string.send_to, open.name), { moving = false; connect(sure = true) })
        Gap(8)
        QuietButton(stringResource(R.string.not_now), { moving = false }, Modifier.fillMaxWidth())
    }
}

/** Whose messages the app reads. */
@Composable
private fun From(senders: List<String>, onChange: (() -> Unit)?) = Panel(Modifier.fillMaxWidth()) {
    Words(stringResource(R.string.reads_from), 14, 600, shades.sub, line = 19)
    if (senders.isEmpty()) Words(stringResource(R.string.no_senders), 15, 500, line = 21) else Words(senders.joinToString(", "), 16, 700, line = 22)
    if (onChange != null) { Gap(10); QuietButton(stringResource(R.string.bank_senders), onChange, Modifier.fillMaxWidth(), Icons.edit, fill = shades.up) }
}

/** The names whose messages are read. A bank that writes under another name than the app knows is added here, picked from who wrote to this phone or typed. */
@Composable
private fun Names(said: Senders, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val name = rememberTextFieldState()
    var lately by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(said.senders) { lately = wallet.bank.others(said.senders) }
    fun change(how: String, sender: String) = doing.go({ wallet.change(how, Paths.SENDERS, body("name" to sender)); wallet.bank.wake() }) {
        voice.say(res.getString(if (how == "POST") R.string.sender_added else R.string.sender_removed)); if (how == "POST") name.clearText()
    }
    val typed = name.text.toString().trim()
    Sheet(onClose, stringResource(R.string.bank_senders), stringResource(R.string.bank_senders_text)) {
        said.senders.forEach { sender ->
            val own = sender in said.own
            WithButton(sender, if (own) "" else stringResource(R.string.from_your_accounts), stringResource(R.string.remove).takeIf { own }, doing, fill = shades.up) { change("DELETE", sender) }
            Gap(6)
        }
        Gap(8)
        Field(name, stringResource(R.string.bank_sender_name), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done), limit = 11, hint = stringResource(R.string.sender_name_hint))
        Gap(10)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.add_sender), { change("POST", typed) }, enabled = online && typed.length > 1, busy = doing.busy)
        if (lately.isNotEmpty()) { Gap(14); Choices(stringResource(R.string.wrote_lately), lately.map { it to it }, null, fill = shades.up) { name.setTextAndPlaceCursorAtEnd(it) } }
    }
}

/** The phone won't ask a third time, and it holds back apps that didn't come from a store. */
@Composable
private fun Refused() {
    val context = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        Words(stringResource(R.string.refused_title), 18, 800, modifier = Modifier.semantics { heading() }, line = 25)
        Words(stringResource(R.string.refused_steps), 15, 500, line = 23, modifier = Modifier.padding(top = 6.dp))
        if (Build.VERSION.SDK_INT >= 35) Words(stringResource(R.string.restricted_steps), 15, 500, shades.sub, Modifier.padding(top = 10.dp), line = 22)
        Gap(12)
        MainButton(stringResource(R.string.open_settings), { context.appSettings() })
    }
}

private fun Context.appSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/** Its line in the menu. */
@Composable
fun PhoneMessagesRow() {
    val go = LocalGo.current
    val line = phoneLine()
    if (line != PhoneLine.NONE) MenuRow(Icons.phone, stringResource(R.string.phone_messages), stringResource(when (line) { PhoneLine.ON -> R.string.on; PhoneLine.ENDED, PhoneLine.NOT_ALLOWED -> R.string.stopped; else -> R.string.off }), { go(Place.Phone) })
}

/** Above the messages: offered once, and whenever it stopped. */
@Composable
fun PhoneMessagesOffer(modifier: Modifier = Modifier) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val line = phoneLine()
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val link by wallet.bank.link.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    Column(modifier) {
        if (line.stopped) { Notice(stringResource(R.string.messages_stopped), Icons.phone, { go(Place.Phone) }); Gap(8) }
        else if ((link?.late ?: 0) > 0) { Notice(pluralStringResource(R.plurals.came_late, link!!.late, link!!.late), Icons.phone, { go(Place.Phone) }, loud = false); Gap(8) }
        else if (line == PhoneLine.OFF && !settings.smsAsked) {
            Panel(Modifier.fillMaxWidth(), PaddingValues(16.dp, 14.dp)) {
                Words(stringResource(R.string.offer_phone), 16, 800, line = 22)
                Words(stringResource(R.string.offer_phone_text), 15, 500, shades.sub, line = 21)
                Gap(10)
                fun answer(yes: Boolean) = doing.go({ wallet.set { it.copy(smsAsked = true) } }) { if (yes) go(Place.Phone) }
                Abreast {
                    QuietButton(stringResource(R.string.set_up), { answer(true) }, fill = shades.accent, ink = shades.onAccent, high = 46.dp, enabled = !doing.busy)
                    QuietButton(stringResource(R.string.not_now), { answer(false) }, fill = shades.up, high = 46.dp, enabled = !doing.busy)
                }
                Refusal(doing)
            }
            Gap(8)
        }
    }
}

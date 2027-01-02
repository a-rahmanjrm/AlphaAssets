package com.alphaassets.wfa.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Blocked
import com.alphaassets.core.Failure
import com.alphaassets.core.MyPhone
import com.alphaassets.core.Paths
import com.alphaassets.core.Session
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

// The phone number people find each other by, and the numbers in the phone's own contacts.

/** It is read from left to right, also in the middle of an Arabic line, and never broken over two lines. */
fun number(phone: String?): String = if (phone.isNullOrEmpty()) "" else "\u2066${phone.replace(' ', '\u00A0')}\u2069"

/** [mine]: the phone may fill in its owner's number. */
@Composable
fun NumberField(text: TextFieldState, label: String = stringResource(R.string.phone_number), mine: Boolean = false, last: Boolean = true, done: (() -> Unit)? = null) =
    Field(text, label, keyboard = (if (last) lastTyped else asTyped).copy(keyboardType = KeyboardType.Phone), done = done, limit = 40, hint = "+20 10 1234 5678", fills = ContentType.PhoneNumber.takeIf { mine })

/** Shows the owner that a number is this person's own: they send a code from it. Nobody has to pay for a message, and the app sends none by itself. */
@Composable
fun ConfirmNumber(link: String) = Panel(Modifier.fillMaxWidth()) {
    val open = rememberBrowser()
    Words(stringResource(R.string.confirm_number_title), 17, 800, line = 23)
    Words(stringResource(R.string.confirm_number_text), 15, 500, shades.sub, line = 21)
    Gap(12)
    QuietButton(stringResource(R.string.send_my_code), { open(link) }, Modifier.fillMaxWidth(), Icons.messages, fill = shades.up)
}

/** Asked once, of everyone who had an account before there were numbers. [onOpen]: it stays until [onDone], also when the number is saved. */
@Composable
fun NumberNeeded(session: Session, onOpen: () -> Unit, onDone: () -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    val text = rememberTextFieldState()
    var show by rememberSaveable { mutableStateOf(true) }
    var alone by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val mine = session.phone ?: MyPhone()
    val saved = mine.phone.isNotEmpty()
    LaunchedEffect(Unit) { onOpen() }
    LaunchedEffect(saved, mine.whatsapp) { if (saved && mine.whatsapp.isEmpty()) onDone() }
    // A server that is away must not keep anybody from writing down what they spent.
    fun go() = doing.go({ try { wallet.savePhone(text.text.toString(), show.takeIf { session.user?.owner == true }) } catch (e: Failure.Unreachable) { alone = true; throw e } })
    if (saved) return Page(stringResource(R.string.number_saved), null) {
        Words(number(mine.phone), 20, 800, line = 28)
        Gap(16)
        if (mine.whatsapp.isNotEmpty()) ConfirmNumber(mine.whatsapp)
        Gap(16)
        MainButton(stringResource(R.string.go_on), onDone)
        Gap(24)
    }
    Page(stringResource(R.string.your_number), null) {
        Words(stringResource(R.string.your_number_text), 16, 500, line = 23)
        Gap(16)
        NumberField(text, mine = true, done = { go() })
        Words(stringResource(R.string.phone_text), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), line = 20)
        if (session.user?.owner == true) { Gap(6); ShowMine(show) { show = it } }
        Gap(12)
        Refusal(doing, Modifier.padding(bottom = 12.dp))
        MainButton(stringResource(R.string.save), ::go, enabled = text.text.isNotBlank(), busy = doing.busy)
        if (alone) { Gap(8); QuietButton(stringResource(R.string.number_later), onDone, Modifier.fillMaxWidth()) }
        Gap(8)
        QuietButton(stringResource(R.string.sign_out), { leaving = true }, Modifier.fillMaxWidth())
        Gap(24)
    }
    if (leaving) SignOutSheet { leaving = false }
}

/** Only the owner has it: without their number nobody can send them a code. */
@Composable
private fun ShowMine(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) { ToggleRow(stringResource(R.string.show_my_number), on, onChange, 15, 600, enabled = enabled) }

/** The person's number: another one, who sees it, and who may not ask any more. */
@Composable
fun NumberPage(session: Session, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val mine = session.phone ?: MyPhone()
    val text = rememberTextFieldState(mine.phone)
    val blocked = known<List<Blocked>>(Paths.BLOCKED).value.orEmpty()
    val can = text.text.isNotBlank() && text.text.toString().trim() != mine.phone && online
    fun go() { if (can) doing.go({ wallet.savePhone(text.text.toString()); voice.say(res.getString(R.string.number_saved)) }) }
    LaunchedEffect(mine.phone) { if (mine.phone.isNotEmpty()) text.edit { replace(0, length, mine.phone) } }
    Page(stringResource(R.string.your_number), onBack) {
        NumberField(text, mine = true, done = { go() })
        Words(stringResource(R.string.phone_text), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), line = 20)
        Gap(8)
        Refusal(doing, Modifier.padding(bottom = 12.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.save), ::go, enabled = can, busy = doing.busy)
        Gap(16)
        if (mine.whatsapp.isNotEmpty()) { ConfirmNumber(mine.whatsapp); Gap(8) }
        Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 12.dp)) {
            ToggleRow(stringResource(R.string.can_be_found), mine.findable, { on -> doing.go({ wallet.findable(on) }) }, 16, 700, stringResource(R.string.can_be_found_text), online && !doing.busy)
        }
        if (mine.shown != null) { Gap(8); ShowMine(mine.shown == true, online && !doing.busy) { on -> doing.go({ wallet.savePhone(mine.phone, on) }) } }
        if (blocked.isNotEmpty()) Title(stringResource(R.string.blocked_people))
        for (one in blocked) {
            WithButton(one.username, "", stringResource(R.string.unblock), doing) { doing.go({ wallet.change("DELETE", "${Paths.BLOCKED}/${one.id}"); voice.say(res.getString(R.string.unblocked)) }) }
            Gap(6)
        }
        Gap(24)
    }
}

/** Opens the phone's own list of contacts. The app gets the one number the person taps there and sees no other, so it needs no permission. */
@Composable
fun rememberContact(onPick: (name: String, phone: String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val voice = LocalVoice.current
    val none = stringResource(R.string.no_contacts)
    val list = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        val one = answer.data?.data ?: return@rememberLauncherForActivityResult
        // The other app may answer with anything: a number that can't be read is no number.
        try {
            context.contentResolver.query(one, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { if (it.moveToFirst()) onPick(it.getString(0).orEmpty().trim().take(80), it.getString(1).orEmpty().trim().take(40)) }
        } catch (_: RuntimeException) { voice.say(none) }
    }
    return { try { list.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) } catch (_: ActivityNotFoundException) { voice.say(none) } }
}

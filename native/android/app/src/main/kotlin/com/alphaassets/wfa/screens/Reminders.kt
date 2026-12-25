package com.alphaassets.wfa.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades


/** What a reminder is about. */
private const val BILLS = "bills"
private const val ALERTS = "alerts"

private fun mayTell(context: Context) = NotificationManagerCompat.from(context).areNotificationsEnabled()

/** Turns what the phone tells on or off. [refused]: Android said no when it was asked, so its own settings are the way. */
class Telling(val allowed: Boolean, val refused: Boolean, val bills: (Boolean) -> Unit, val alerts: (Boolean) -> Unit)

/** Android is asked for its permission when something is turned on, never before. */
@Composable
fun rememberTelling(doing: Doing, said: String = ""): Telling {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    val voice = LocalVoice.current
    val allowed = onReturn(::mayTell)
    /** What the person wants as soon as the phone lets it. Whoever comes back from its settings with a yes needn't tap again. */
    var wanted by rememberSaveable { mutableStateOf("") }
    var refused by rememberSaveable { mutableStateOf(false) }
    fun turn(what: String, on: Boolean) {
        wanted = ""; refused = false
        doing.go({ if (what == BILLS) wallet.reminders.bills(on) else wallet.reminders.alerts(on); if (on && said.isNotEmpty()) voice.say(said) })
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (mayTell(context)) turn(wanted, true) else refused = true }
    fun start(what: String, on: Boolean) {
        if (!on || allowed) { turn(what, on); return }
        wanted = what
        if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else refused = true
    }
    LaunchedEffect(allowed) { if (allowed && refused && wanted.isNotEmpty()) turn(wanted, true) }
    return Telling(allowed, refused, { start(BILLS, it) }, { start(ALERTS, it) })
}

/** What this phone tells by itself, also while the app is closed. */
@Composable
fun RemindersPage(onBack: () -> Unit) {
    val settings by LocalWallet.current.settings.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val telling = rememberTelling(doing)
    Page(stringResource(R.string.reminders), onBack) {
        Words(stringResource(R.string.reminders_text), 16, 500, line = 23)
        Gap(16)
        if (!telling.allowed && (telling.refused || settings.billNotes || settings.alertNotes)) { NotesOff(stringResource(R.string.reminders_off)); Gap(8) }
        Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)) {
            ToggleRow(stringResource(R.string.remind_bills), settings.billNotes, telling.bills, 16, 700, stringResource(R.string.remind_bills_text), !doing.busy)
            Gap(8)
            ToggleRow(stringResource(R.string.remind_alerts), settings.alertNotes, telling.alerts, 16, 700, stringResource(R.string.remind_alerts_text), !doing.busy)
        }
        Refusal(doing, Modifier.padding(top = 10.dp))
        Words(stringResource(R.string.reminders_locked), 14, 500, shades.sub, Modifier.padding(4.dp, 12.dp), line = 20)
        Gap(24)
    }
}

/** The phone keeps the app quiet. A tap leads to where that is set. */
@Composable
fun NotesOff(text: String) {
    val context = LocalContext.current
    Notice(text, Icons.bell, { context.noteSettings() }, loud = false)
}

private fun Context.noteSettings() = startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

/** Its line in the menu, and on the page with the alerts. */
@Composable
fun RemindersRow() {
    val go = LocalGo.current
    val settings by LocalWallet.current.settings.collectAsStateWithLifecycle()
    val allowed = onReturn(::mayTell)
    val (bills, alerts) = settings.billNotes to settings.alertNotes
    MenuRow(Icons.bell, stringResource(R.string.reminders), stringResource(when { !bills && !alerts -> R.string.off; !allowed -> R.string.stopped; bills && alerts -> R.string.on; bills -> R.string.bills; else -> R.string.alerts }), { go(Place.Reminders) })
}

/** Among the bills, once: the app can say so on the day. */
@Composable
fun RemindersOffer(modifier: Modifier = Modifier) {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    if (settings.notesAsked) return
    val doing = rememberDoing()
    val telling = rememberTelling(doing, stringResource(R.string.bills_will_be_told))
    Panel(modifier.fillMaxWidth(), PaddingValues(16.dp, 14.dp)) {
        Words(stringResource(R.string.offer_bills), 16, 800, line = 22)
        Words(stringResource(if (telling.refused) R.string.reminders_off else R.string.remind_bills_text), 15, 500, shades.sub, line = 21)
        Gap(10)
        Abreast {
            QuietButton(stringResource(if (telling.refused) R.string.open_settings else R.string.remind_me), { if (telling.refused) context.noteSettings() else telling.bills(true) }, fill = shades.accent, ink = shades.onAccent, high = 46.dp, enabled = !doing.busy)
            QuietButton(stringResource(R.string.not_now), { doing.go({ wallet.set { it.copy(notesAsked = true) } }) }, fill = shades.up, high = 46.dp, enabled = !doing.busy)
        }
        Refusal(doing)
    }
}

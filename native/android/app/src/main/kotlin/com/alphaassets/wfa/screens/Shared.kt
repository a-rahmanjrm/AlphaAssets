package com.alphaassets.wfa.screens

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alphaassets.core.Days
import com.alphaassets.core.Tongue
import com.alphaassets.core.Failure
import com.alphaassets.core.Shown
import com.alphaassets.core.Wallet
import com.alphaassets.wfa.Lock
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

val LocalWallet = staticCompositionLocalOf<Wallet> { error("No wallet") }
val LocalLock = staticCompositionLocalOf<Lock> { error("No lock") }
/** Asks for the fingerprint, the face or the phone's PIN. Null on a phone without any of them. */
val LocalUnlock = staticCompositionLocalOf<(((Boolean) -> Unit) -> Unit)?> { null }
/** What the person started is finished here, also when they leave the screen meanwhile. */
val LocalWork = staticCompositionLocalOf<CoroutineScope> { error("No scope") }
val LocalVoice = staticCompositionLocalOf<Voice> { error("No voice") }
/** Where a tapped notification or a link leads. It stays open until the screen is there. */
class Door {
    /** One of the main screens: the pages on top of it are closed. */
    var tab by mutableStateOf<Tab?>(null)
    /** Any other page: it comes on top of what is open, so a form that is being filled in is still there afterwards. */
    var page by mutableStateOf<Place?>(null)
    /** One bill among the others, as [com.alphaassets.core.Due.key]. */
    var bill by mutableStateOf("")
    /** The conversation goes to its newest message, also when that one is only just being fetched. */
    var newest by mutableStateOf(false)
}
val LocalDoor = staticCompositionLocalOf { Door() }
/** Opens another page, and goes back. */
val LocalGo = staticCompositionLocalOf<(Place) -> Unit> { {} }
val LocalBack = staticCompositionLocalOf<() -> Unit> { {} }

val days: Days get() = Tongue.now.days

/** Does this person see bank interest as riba? People differ on it, so only the wording and which debt goes first follow it. Whoever was never asked is taken to. */
val seesRiba: Boolean @Composable get() { val session by LocalWallet.current.session.collectAsStateWithLifecycle(); return session?.riba != false }

/** One answer of the server, as this screen shows it: what the phone knows at once, then the fresh one, and again whenever the figures may have changed. */
@Composable
inline fun <reified T> known(path: String): Shown<T> {
    val wallet = LocalWallet.current
    return watch(remember(path) { wallet.page<T>(path) })
}

@Composable
fun <T> watch(page: Wallet.Page<T>): Shown<T> {
    val wallet = LocalWallet.current
    val life = LocalLifecycleOwner.current
    LaunchedEffect(page, life) { life.repeatOnLifecycle(Lifecycle.State.STARTED) { wallet.changes.collectLatest { page.refresh() } } }
    val shown by page.shown.collectAsStateWithLifecycle()
    return shown
}

/** The server's own sentence, or why there is none. */
fun Failure.sentence(from: Resources): String = when (this) {
    is Failure.Refused -> message.orEmpty().ifEmpty { from.getString(R.string.refused) }
    is Failure.Unreadable -> from.getString(R.string.unreadable)
    is Failure.SignedOut -> from.getString(R.string.signed_out)
    is Failure.Unreachable -> from.getString(R.string.unreachable)
    is Failure.NoRoom -> from.getString(R.string.no_room)
}

/** One thing that is being done with the server: it can't be started twice, and it keeps what the server said against it, for its [Refusal]. When none is on the screen, [voice] says it. */
class Doing(private val work: CoroutineScope, private val from: Resources, private val voice: Voice) {
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
    internal var here = true
    /** How many places on the screen show [problem]. A list only has those in sight. */
    internal var places = 0

    /** [then] runs only while the screen that asked is still there. */
    fun <T> go(what: suspend () -> T, then: suspend (T) -> Unit = {}) {
        if (busy) return
        busy = true; problem = null
        work.launch(Dispatchers.Main.immediate) {
            try { val answer = what(); if (here) then(answer) } catch (e: Failure) {
                if (here && places > 0) problem = e.sentence(from) else if (e.gate == null) voice.say(e.sentence(from))          // a gate has a page that says it
            } finally { busy = false }
        }
    }
}

@Composable
fun rememberDoing(): Doing {
    val work = LocalWork.current
    val from = LocalResources.current
    val voice = LocalVoice.current
    val doing = remember(work) { Doing(work, from, voice) }
    DisposableEffect(doing) { doing.here = true; onDispose { doing.here = false } }
    return doing
}

/** What was said against it. On a long page it comes into sight by itself, and TalkBack reads it. */
@Composable
fun Refusal(doing: Doing, modifier: Modifier = Modifier) {
    DisposableEffect(doing) { doing.places++; onDispose { doing.places-- } }
    val text = doing.problem ?: return
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(text) { withFrameNanos { }; view.bringIntoView() }                    // it has its place from the next frame on
    Problem(text, modifier.bringIntoViewRequester(view).semantics { liveRegion = LiveRegionMode.Polite })
}

/** Says something short at the top of the screen: "Saved", with Undo where there is one. */
class Voice(val host: SnackbarHostState, private val work: CoroutineScope) {
    /** On a page over the main screens it speaks at the bottom, because the page's buttons are at its top. */
    var low by mutableStateOf(false)

    /** [after]: it waits until what is being said has been read. */
    fun say(text: String, action: String? = null, after: Boolean = false, onAction: () -> Unit = {}) {
        work.launch(Dispatchers.Main) {
            if (after) delay(800) else host.currentSnackbarData?.dismiss()
            if (host.showSnackbar(text, action, duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long) == SnackbarResult.ActionPerformed) onAction()
        }
    }

    /** The person has moved on. */
    fun hush() { host.currentSnackbarData?.dismiss() }
}

/** today, yesterday, 12 Dec, 12 Dec 2025 */
@Composable
fun near(day: LocalDate?): String {
    val today = LocalWallet.current.today()
    return when (day) { null -> ""; today -> stringResource(R.string.today_small); today.minusDays(1) -> stringResource(R.string.yesterday_small); else -> days.short(day, today) }
}

/** The same with the time, on this phone's clock: today, 10:42 */
@Composable
fun near(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).let { near(it.toLocalDate()) + ", " + "%02d:%02d".format(Locale.ROOT, it.hour, it.minute) }

/** When an answer came, on this phone's clock: 10:42, or the day when it wasn't today. */
fun moment(at: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val then = Instant.ofEpochMilli(at).atZone(zone)
    return if (then.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) "%02d:%02d".format(Locale.ROOT, then.hour, then.minute) else days.weekday(then.toLocalDate())
}

/** Opens a page of someone else's, such as the paper a bank's figure comes from, in the phone's own browser. */
@Composable
fun rememberBrowser(): (String) -> Unit {
    val context = LocalContext.current
    val voice = LocalVoice.current
    val none = stringResource(R.string.no_browser)
    return { url -> if (url.startsWith("https://")) try { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) { voice.say(none) } }
}

/** Copies something secret. The button itself says when that is done: before Android 13 the phone doesn't. */
@Composable
fun CopyButton(name: Int, modifier: Modifier = Modifier, high: Dp = 48.dp, text: () -> String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(4000); copied = false } }
    QuietButton(stringResource(if (copied) R.string.copied else name), { scope.launch { clipboard.setClipEntry(secret(text())); copied = true } }, modifier.semantics { liveRegion = LiveRegionMode.Polite },
        if (copied) Icons.check else Icons.paste, high = high)
}

/** For the clipboard, marked so that the phone doesn't show it on the screen. */
private fun secret(text: String): ClipEntry = ClipEntry(ClipData.newPlainText("", text).apply {
    description.extras = PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
})

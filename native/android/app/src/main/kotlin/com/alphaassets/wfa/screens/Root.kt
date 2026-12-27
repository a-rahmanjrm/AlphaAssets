package com.alphaassets.wfa.screens

import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alphaassets.core.Failure
import com.alphaassets.core.Gate
import com.alphaassets.core.Look
import com.alphaassets.core.Wallet
import com.alphaassets.wfa.Lock
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.LocalFeet
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.WalletTheme
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Decides what is on the screen: signing in, the lock, something the server wants settled first, or the app itself. */
@Composable
fun Root(wallet: Wallet, lock: Lock, work: CoroutineScope, canLock: Boolean, door: Door, unlock: ((Boolean) -> Unit) -> Unit) {
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val ready by wallet.ready.collectAsStateWithLifecycle()
    val stuck by wallet.stuck.collectAsStateWithLifecycle()
    val session by wallet.session.collectAsStateWithLifecycle()
    val gate by wallet.gate.collectAsStateWithLifecycle()
    val offerColors by wallet.offerColors.collectAsStateWithLifecycle()
    val once by wallet.once.collectAsStateWithLifecycle()
    val closed by lock.closed.collectAsStateWithLifecycle()
    val look = remember(settings.look) { settings.look?.read() ?: Look() }
    val host = remember { SnackbarHostState() }
    val voice = remember { Voice(host, work) }
    WalletTheme(look, settings.shade) {
        CompositionLocalProvider(LocalWallet provides wallet, LocalWork provides work, LocalVoice provides voice, LocalDoor provides door, LocalLock provides lock, LocalUnlock provides (if (canLock) unlock else null)) {
            Box(Modifier.fillMaxSize().background(shades.bg)) {
                val kept = rememberSaveableStateHolder()
                val open = remember { arrayOf("") }                                    // whose pages are open: after a sign-out or in another database they start at the wallet again
                val s = session
                val locked = settings.lock && closed && canLock
                /** Asking for the person's phone number: "" not yet, then "open", then "done" until the app is started again. */
                var numbering by rememberSaveable(s?.who) { mutableStateOf("") }
                val online by wallet.online.collectAsStateWithLifecycle()
                if (s?.user != null) {
                    SideEffect { kept.removeState("signed out") }                      // the next sign-in starts with an empty form, not with what was typed here
                    val life = LocalLifecycleOwner.current
                    LaunchedEffect(s.server, s.token, life) { life.repeatOnLifecycle(Lifecycle.State.STARTED) { work.launch { wallet.bank.wake() }; try { wallet.start() } catch (_: Failure) { /* the screens say it */ } } }
                }
                when {
                    !ready -> if (stuck) Stuck { work.launch { wallet.load() } }         // otherwise it is a moment: what the phone keeps is being read
                    s?.user != null && locked -> Locked(unlock)
                    s != null && once.codes.isNotEmpty() -> SaveCodes(once.codes, replace = true)
                    s != null && gate == Gate.TERMS -> NewTerms(s)                      // these two may come before the server says who this is
                    s != null && gate == Gate.TWO_STEP_SETUP -> TwoStepNeeded()
                    s?.user == null -> { SideEffect { kept.removeState(open[0]) }; kept.SaveableStateProvider("signed out") { SignedOut(s) } }
                    gate == Gate.SIGN_IN_AGAIN -> SignInAgain(s)
                    gate == Gate.CHOOSE_DATABASE || s.database == null -> ChooseDatabase(s)
                    numbering == "open" || numbering.isEmpty() && online && s.phone?.phone?.isEmpty() == true -> NumberNeeded(s, { numbering = "open" }) { numbering = "done" }
                    !settings.lockAsked && canLock -> LockOffer(unlock)
                    offerColors -> Colors(null) { work.launch { try { wallet.colorsDone() } catch (_: Failure) { /* the server doesn't know, so it is offered again */ } } }
                    else -> { val pages = "${s.who} ${s.database?.id}"; SideEffect { if (open[0] != pages) { kept.removeState(open[0]); open[0] = pages } }; kept.SaveableStateProvider(pages) { Pages(s) } }
                }
                Notices(voice)
            }
        }
    }
}

/** What was just done, with Undo where there is one. On the main screens it is at the top: at the bottom it would lie on the open card's buttons just when they are needed. On the other pages it is above the page's own buttons. */
@Composable
private fun BoxScope.Notices(voice: Voice) {
    val lift by animateIntAsState(if (voice.low) LocalFeet.current.run { high + bar } else 0, label = "notice")
    SnackbarHost(voice.host, Modifier.align(if (voice.low) Alignment.BottomCenter else Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).offset { IntOffset(0, -lift) }.padding(horizontal = 12.dp, vertical = 4.dp).widthIn(max = 600.dp)) { said ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = stringResource(R.string.close)) { said.dismiss() }.background(shades.up).border(1.5.dp, shades.edge, RoundedCornerShape(16.dp)).heightIn(56.dp)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words(said.visuals.message, 15, 600, modifier = Modifier.weight(1f), line = 21)
            said.visuals.actionLabel?.let { QuietButton(it, { said.performAction() }, fill = shades.accent, ink = shades.onAccent, high = 44.dp) }
        }
    }
}

/** What the app keeps can't be opened. It must not look as if the person had been signed out. */
@Composable
private fun Stuck(again: () -> Unit) = Page(stringResource(R.string.stuck), null) {
    Words(stringResource(R.string.stuck_text), 16, 500, line = 23)
    Gap(20)
    MainButton(stringResource(R.string.try_again), again)
}

/** The app is locked. It asks at once, and again when the person taps. */
@Composable
private fun Locked(unlock: ((Boolean) -> Unit) -> Unit) {
    val lock = LocalLock.current
    val ask = { unlock { if (it) lock.open() } }
    LaunchedEffect(Unit) { ask() }
    Column(Modifier.fillMaxSize().padding(28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Sign(Icons.lock, 44, shades.word)
        Gap(18)
        Words(stringResource(R.string.locked), 22, 800, tight = -2f)
        Gap(24)
        MainButton(stringResource(R.string.unlock), ask, Modifier.widthIn(max = 300.dp))
    }
}

package com.alphaassets.wfa.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Failure
import com.alphaassets.core.Shown
import com.alphaassets.core.Waiting
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Heading
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// What the pages with a list have in common.

/** Pulled down, what it holds sends what waits and asks the server again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Pull(paths: List<String>, content: @Composable BoxScope.() -> Unit) {
    val wallet = LocalWallet.current
    val scope = rememberCoroutineScope()
    val pull = rememberPullToRefreshState()
    var pulling by remember { mutableStateOf(false) }
    PullToRefreshBox(pulling, { scope.launch { pulling = true; try { wallet.refresh(paths) } finally { pulling = false } } }, Modifier.fillMaxSize(), state = pull,
        indicator = { PullToRefreshDefaults.Indicator(pull, pulling, Modifier.align(Alignment.TopCenter).statusBarsPadding(), containerColor = shades.up, color = shades.ink) }, content = content)
}

/** From when this is, while the server can't be asked. */
@Composable
fun asOf(shown: Shown<*>): String? {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    return if ((shown.failure != null || !online) && shown.at > 0) stringResource(R.string.offline_as_of, moment(shown.at)) else null
}

/** A page that is one answer of the server. [content] is asked for once the answer is there. [head]: what picks another answer, such as another month, stays above it meanwhile. */
@Composable
fun ListPage(title: String, shown: Shown<*>, paths: List<String>, onBack: () -> Unit, end: @Composable RowScope.() -> Unit = {}, head: (@Composable ColumnScope.() -> Unit)? = null, content: LazyListScope.() -> Unit) = Page(title, onBack, scroll = false, end = end) {
    val from = asOf(shown)
    val list = rememberLazyListState()
    Pull(paths) {
        // Whoever is at the top stays there: what comes later and belongs above, such as a question, would otherwise be out of sight.
        SideEffect { if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Names that no page uses for a line of its own: the list stays with the name it showed first.
            if (head != null) item("page head") { Column(Modifier.fillMaxWidth(), content = head) }
            if (from != null) item("page from") { Words(from, 14, 600, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20) }
            if (shown.value == null) item("page nothing") { Column(Modifier.fillMaxWidth()) { Nothing(shown) } } else content()
        }
    }
}

/** What the + in the bar does on each page that has the bar under it. */
class Pluses {
    class One(val says: String, val act: () -> Unit)
    private val all = mutableStateMapOf<Any, One>()
    operator fun get(page: Any) = all[page]
    fun put(page: Any, one: One) { all[page] = one }
    /** Only its own: the page may be open again already. */
    fun drop(page: Any, one: One) { if (all[page] === one) all.remove(page) }
}

/** The page's name in [Pluses]. Null: the page has no bar under it, so it has no + either. */
val LocalPlus = compositionLocalOf<Pair<Any, Pluses>?> { null }

/** What the + in the bar does while this page is open. It draws nothing. [Place.listed] says which pages have the bar. */
@Composable
fun Plus(says: String, onClick: () -> Unit) {
    val (page, all) = LocalPlus.current ?: return
    val act by rememberUpdatedState(onClick)
    DisposableEffect(page, all, says) {
        val one = Pluses.One(says) { act() }
        all.put(page, one)
        onDispose { all.drop(page, one) }
    }
}

/** Which month a page is about, between the arrows to the ones around it. [year]: it goes from year to year. */
@Composable
fun Pager(month: String, before: Boolean, after: Boolean, onBefore: () -> Unit, onAfter: () -> Unit, year: Boolean = false) = Row(Modifier.fillMaxWidth().heightIn(48.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(Icons.left, stringResource(if (year) R.string.year_before else R.string.month_before), onBefore, enabled = before)
    Words(month, 18, 800, modifier = Modifier.weight(1f).semantics { heading() }, tight = -1f, line = 25, align = TextAlign.Center)
    IconButton(Icons.right, stringResource(if (year) R.string.year_after else R.string.month_after), onAfter, enabled = after)
}

/** The name of a part of a page. */
@Composable
fun Title(text: String) = Heading(text, 18, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 2.dp), 25)

/** One line of a list: what it is, what there is to know about it in up to so many [lines], and its figure. [small]: a few words under the figure. [end]: a sign after all of it. */
@Composable
fun Item(title: String, sub: String = "", amount: String = "", modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, small: String = "", lines: Int = 3, end: (@Composable () -> Unit)? = null, start: (@Composable () -> Unit)? = null) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(shades.panel).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).heightIn(58.dp).padding(14.dp, 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    start?.invoke()
    Beside({
        if (amount.isNotEmpty() || small.isNotEmpty()) Column(horizontalAlignment = Alignment.End) {
            if (amount.isNotEmpty()) Words(amount, 15, 700, line = 20, align = TextAlign.End)
            if (small.isNotEmpty()) Words(small, 13, 500, shades.sub, line = 18, align = TextAlign.End)
        }
    }, Modifier.weight(1f), middle = true) {
        Column {
            Words(title, 15, 700, line = 20, lines = 2)
            if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18, lines = lines)
        }
    }
    end?.invoke()
}

/** A name and its figure, in a box of several. [strong]: what the others add up to. */
@Composable
fun Fact(name: String, value: String, small: String = "", strong: Boolean = false, color: Color = Color.Unspecified) = Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { }) {
    Beside({ Words(value, 15, if (strong) 800 else 600, color, line = 20, align = TextAlign.End) }) { Words(name, 15, if (strong) 800 else 500, line = 20) }
    if (small.isNotEmpty()) Words(small, 13, 500, shades.sub, line = 18)
}

/** What was added on this phone and isn't on the server yet, newest first. */
@Composable
fun unsent(kind: String): List<Waiting> {
    val wallet = LocalWallet.current
    val waiting by wallet.waiting.collectAsStateWithLifecycle()
    val session by wallet.session.collectAsStateWithLifecycle()
    return waiting.filter { it.kind == kind && it.database == session?.database?.id }.asReversed()
}

@Composable
fun Unsaved(change: Waiting, modifier: Modifier = Modifier) {
    val go = LocalGo.current
    Item(change.title, listOf(change.detail, stringResource(R.string.not_sent)).filter { it.isNotEmpty() }.joinToString(". "), modifier = modifier, onClick = { go(Place.Unsent) }) { Sign(Icons.clock, 22, shades.word) }
}

/** A page with nothing on it yet: what it is for, and how to start. */
@Composable
fun Empty(text: String, button: String, onClick: () -> Unit, enabled: Boolean = true) = Column(Modifier.fillMaxWidth().padding(4.dp, 12.dp)) {
    Words(text, 16, 500, shades.sub, line = 23)
    Gap(18)
    MainButton(button, onClick, enabled = enabled)
}

/** Asks first, and names what goes or what is recorded. */
@Composable
fun Sure(title: String, text: String, yes: String, doing: Doing, onClose: () -> Unit, no: String = stringResource(R.string.keep_it), onYes: () -> Unit) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    Sheet(onClose, title, text) {
        Refusal(doing)
        if (doing.problem != null) Gap(10)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(yes, onYes, enabled = online, busy = doing.busy)
        Gap(8)
        QuietButton(no, onClose, Modifier.fillMaxWidth())
    }
}

/** What a form's way back does. Once something was filled in ([changed]) it asks first: one wrong tap mustn't lose it. */
@Composable
fun leaving(changed: Boolean, onBack: () -> Unit): () -> Unit {
    var asking by rememberSaveable { mutableStateOf(false) }
    BackHandler(changed) { asking = true }
    if (asking) Sheet({ asking = false }, stringResource(R.string.leave_title), stringResource(R.string.leave_text)) {
        MainButton(stringResource(R.string.stay_here), { asking = false })
        Gap(8)
        QuietButton(stringResource(R.string.leave), { asking = false; onBack() }, Modifier.fillMaxWidth())
    }
    return { if (changed) asking = true else onBack() }
}

/** One of the things behind a page's three dots. */
class Option(val name: String, val icon: ImageVector, val go: () -> Unit)

/** What else can be done with the thing this page shows. All of it changes the server's list, so it needs a connection. */
@Composable
fun More(title: String, all: List<Option>) {
    if (all.isEmpty()) return
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    IconButton(Icons.more, stringResource(R.string.more), { open = true })
    if (open) Sheet({ open = false }, title) {
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        all.forEach { QuietButton(it.name, { open = false; it.go() }, Modifier.fillMaxWidth().padding(bottom = 8.dp), it.icon, enabled = online, high = 54.dp) }
    }
}

/** One thing that was recorded, and the way to take it back. [path]: where the server deletes it. [more]: what else can be done with it. */
@Composable
fun Recorded(title: String, sub: String, path: String, delete: String, ask: String, asks: String, done: String, icon: ImageVector = Icons.trash, more: (@Composable ColumnScope.() -> Unit)? = null, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    var sure by remember { mutableStateOf(false) }
    if (sure) Sure(ask, asks, delete, doing, onClose) { doing.go({ wallet.change("DELETE", path) }) { voice.say(done); onClose() } }
    else Sheet(onClose, title, sub) { more?.invoke(this); QuietButton(delete, { sure = true }, Modifier.fillMaxWidth(), icon, high = 54.dp) }
}

/** Switches that move under the finger. Each goes back when the server says no. They hold until a new answer [from] the server is there. */
class Flips(private val moved: Map<String, Boolean>, private val set: (String, Boolean, suspend () -> Unit) -> Unit) {
    fun on(key: String, now: Boolean) = moved[key] ?: now
    fun turn(key: String, to: Boolean, what: suspend () -> Unit) = set(key, to, what)
}

@Composable
fun rememberFlips(from: Any?): Flips {
    val (work, voice, res) = Triple(LocalWork.current, LocalVoice.current, LocalResources.current)
    var moved by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    LaunchedEffect(from) { moved = emptyMap() }
    return Flips(moved) { key, to, what ->
        moved = moved + (key to to)
        work.launch(Dispatchers.Main.immediate) { try { what() } catch (e: Failure) { moved = moved - key; voice.say(e.sentence(res)) } }
    }
}

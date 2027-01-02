package com.alphaassets.wfa.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.BottomBar
import com.alphaassets.core.Currencies
import com.alphaassets.core.Currency
import com.alphaassets.core.Paths
import com.alphaassets.core.Settings
import com.alphaassets.core.Tongue
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.Speech
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import kotlinx.coroutines.launch

/** Which currency everything is counted in. Nothing is ever converted: once there are amounts, another one only corrects what they are called. */
@Composable
fun CurrencyPage(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val shown = known<Currencies>(Paths.CURRENCY)
    val doing = rememberDoing()
    var asked by rememberSaveable { mutableStateOf("") }
    val all = shown.value
    fun set(code: String) = doing.go({ wallet.change("POST", Paths.CURRENCY, body("main" to code, "rename" to (all?.locked == true))) }) { asked = ""; voice.say(res.getString(R.string.saved)) }
    ListPage(stringResource(R.string.main_currency), shown, listOf(Paths.CURRENCY), onBack) {
        if (all == null) return@ListPage
        item("text") { Words(stringResource(R.string.main_currency_text), 15, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 6.dp), line = 22); if (asked.isEmpty()) Refusal(doing) }
        items(all.choices.sortedByDescending { it.code == all.main }, key = { it.code }) { c ->
            Item(c.name, c.code, onClick = if (c.code == all.main || !online || doing.busy) null else ({ if (all.locked) asked = c.code else set(c.code) }), start = { Sign(if (c.code == all.main) Icons.check else Icons.globe, 22, if (c.code == all.main) shades.word else shades.sub) })
        }
    }
    if (asked.isNotEmpty()) Sure(stringResource(R.string.really_in, asked), stringResource(R.string.really_in_text, asked), stringResource(R.string.yes_they_are, asked), doing, { asked = "" }, stringResource(R.string.not_now)) { set(asked) }
}

/** One of the currencies there are: its code and its name. */
@Composable
fun OneCurrency(title: String, all: Currencies?, picked: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    val first = listOf(all?.main ?: picked, "USD", "EUR", "SAR", "AED", "GBP", "KWD")
    val choices = all?.choices.orEmpty().ifEmpty { listOf(Currency(picked)) }.sortedBy { c -> first.indexOf(c.code).takeIf { it >= 0 } ?: first.size }
    OneOf(title, "", choices.map { it.code to listOf(it.code, it.name).filter { word -> word.isNotEmpty() }.joinToString(", ") }, picked, onClose, onPick = onPick)
}

/** The language of the app on this phone. The pages start anew in it, each where it was. */
@Composable
fun Languages(onClose: () -> Unit) {
    val context = LocalContext.current
    val wallet = LocalWallet.current
    OneOf(stringResource(R.string.language), stringResource(R.string.language_text), listOf(null to stringResource(R.string.like_the_phone)) + Tongue.entries.map { it to it.own }, Speech.picked(context), onClose) { tongue ->
        val before = Tongue.now
        Speech.pick(context, tongue)
        onClose()
        if (Tongue.now != before) { wallet.speaksAnew(); context.page()?.recreate() }
    }
}

private tailrec fun Context.page(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.page()

/** Its button, for whoever isn't signed in yet and may not read what is there. */
@Composable
fun LanguageButton() {
    var open by rememberSaveable { mutableStateOf(false) }
    QuietButton(Tongue.now.own, { open = true }, icon = Icons.speech)
    if (open) Languages { open = false }
}

private val PLACES = Tab.entries.filter { it != Tab.WALLET }
private val NAMES = PLACES.map { it.name }

/** The person's own pages in the bar. Whoever never chose keeps what was there until 2.7: the bills, and the two of their own. The budget, a page of its own until 2.9, is the bills. */
fun Settings.own(): List<Tab> = BottomBar.own(buttons?.map { if (it == "BUDGET") Tab.BILLS.name else it } ?: (listOf(Tab.BILLS.name) + (bar + Tab.MESSAGES.name + Tab.REPORTS.name).filter { it != Tab.BILLS.name && it in NAMES }.distinct().take(2)), NAMES).map(Tab::valueOf)

/** What stands before the wallet and after the menu. */
fun Settings.sides(): Pair<List<Tab>, List<Tab>> = BottomBar.sides(own().map { it.name }, recent, NAMES).let { (before, after) -> before.map(Tab::valueOf) to after.map(Tab::valueOf) }

/** Everything in the bar but the + and the menu. */
fun Settings.tabs(): List<Tab> = sides().let { (before, after) -> before + Tab.WALLET + after }

/** The person's own places at the bottom. The wallet, the + and the menu always stay, and the bar itself shows every change at once. */
@Composable
fun BarPage(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val own = settings.own()
    fun set(to: List<Tab>) = doing.go({ wallet.set { it.copy(buttons = to.map(Tab::name)) } })
    Page(stringResource(R.string.bottom_buttons), onBack) {
        Words(stringResource(R.string.bottom_buttons_text), 16, 500, line = 23)
        Gap(12)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            for ((icon, name) in listOf(Icons.purse to R.string.wallet, Icons.plus to R.string.add_button, Icons.menu to R.string.menu)) MenuRow(icon, stringResource(name), stringResource(R.string.always_there)) { Sign(Icons.lock, 18, shades.sub) }
        }
        Refusal(doing, Modifier.padding(top = 10.dp))
        Title(stringResource(R.string.your_own_buttons)); Gap(4)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            own.forEachIndexed { i, tab -> MenuRow(tab.icon, stringResource(tab.title)) {
                if (i > 0) IconButton(Icons.up, stringResource(R.string.move_up, stringResource(tab.title)), { set(own.toMutableList().apply { add(i - 1, removeAt(i)) }) }, size = 20, color = shades.sub)
                Toggle(true, { set(own - tab) }, stringResource(R.string.button_at_bottom, stringResource(tab.title)))
            } }
            BottomBar.filler(own.map { it.name }, settings.recent, NAMES)?.let(Tab::valueOf)?.let { MenuRow(it.icon, stringResource(it.title), stringResource(R.string.fills_place)) { Sign(Icons.clock, 18, shades.sub) } }
            if (own.isEmpty()) MenuRow(Icons.info, stringResource(R.string.no_own_buttons))
        }
        Title(stringResource(R.string.other_pages))
        if (own.size == BottomBar.MOST) Words(stringResource(R.string.most_buttons), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20)
        Gap(4)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            for (tab in PLACES - own.toSet()) MenuRow(tab.icon, stringResource(tab.title)) { Toggle(false, { set(own + tab) }, stringResource(R.string.button_at_bottom, stringResource(tab.title)), enabled = own.size < BottomBar.MOST) }
        }
        Gap(24)
    }
}

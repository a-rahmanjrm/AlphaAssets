package com.alphaassets.wfa.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Budget
import com.alphaassets.core.BudgetItem
import com.alphaassets.core.Category
import com.alphaassets.core.Currencies
import com.alphaassets.core.Money
import com.alphaassets.core.NextMonth
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.core.nth
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BrandMark
import com.alphaassets.wfa.design.Drawn
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.serialization.json.JsonObject

private const val PICK = "pick"
private const val FORM = "form"
private val KINDS = listOf("need" to R.string.needs_group, "want" to R.string.wants_group, "save" to R.string.savings_group)

/** Adds something that is paid every month, or something for the plan of the [next] one, or changes the one with [id]: its category, then everything about it. */
@Composable
fun ItemPage(id: Int?, next: Boolean, onBack: () -> Unit) {
    val categories = known<List<Category>>(Paths.CATEGORIES)
    val list = if (next) known<NextMonth>(Paths.NEXT_MONTH) else known<Budget>(Paths.BUDGET)
    // Next month's items are the same thing with less to know about them.
    val item = when (val v = list.value) { is Budget -> v.items.find { it.id == id }; is NextMonth -> v.items.find { it.id == id }?.let { BudgetItem(it.id, it.category, it.description, it.amount) }; else -> null }
    val all = categories.value
    if (all != null && (id == null || item != null)) Filling(item, next, all, onBack)
    else Page(title(id != null, next), onBack) { Nothing(if (all == null) categories else list) }
}

@Composable
private fun title(there: Boolean, next: Boolean) = stringResource(if (there) R.string.edit_item else if (next) R.string.add_to_next_month else R.string.add_budget_item)

@Composable
private fun Filling(item: BudgetItem?, next: Boolean, all: List<Category>, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val ticks = rememberTicks(null)
    var step by rememberSaveable { mutableStateOf(if (item == null) PICK else FORM) }
    var category by rememberSaveable { mutableStateOf(item?.category.orEmpty()) }
    val name = rememberTextFieldState(item?.description.orEmpty())
    val main = Money.main
    val currencies = if (next) null else known<Currencies>(Paths.CURRENCY).value
    /** The price as it is written: in [currency], at the person's own [rate] or the published one. */
    val firstPrice = if (item?.foreign == true) item.foreignAmount else item?.amount
    val firstCurrency = if (item?.foreign == true) item.currency else main
    val firstRate = item?.fxRate?.takeIf { item.foreign && (item.fxOwn || item.isChecked) }
    var amount by rememberSaveable { mutableStateOf(firstPrice) }
    var currency by rememberSaveable { mutableStateOf(firstCurrency) }
    var rate by rememberSaveable { mutableStateOf(firstRate) }
    val foreign = currency != main
    val samePrice = currency == firstCurrency && firstPrice != null && amount?.compareTo(firstPrice) == 0 && (rate == firstRate || rate != null && firstRate != null && rate?.compareTo(firstRate) == 0)
    var day by rememberSaveable { mutableStateOf(item?.billingDay ?: 0) }
    var paid by rememberSaveable { mutableStateOf(item?.paidAmount ?: BigDecimal.ZERO) }
    var auto by rememberSaveable { mutableStateOf(item?.isSubscription == true) }
    var icon by rememberSaveable { mutableStateOf(item?.icon.orEmpty()) }
    var asked by rememberSaveable { mutableStateOf("") }
    /** It is on the server now, and its day has passed: was it paid? */
    var added by rememberSaveable { mutableStateOf<Int?>(null) }
    val now = all.find { it.name == category } ?: Category(category, "need")
    val what = name.text.toString().trim()
    val changed = added == null && if (item == null) what.isNotEmpty() || amount != null || day != 0 else
        category != item.category || what != item.description || !samePrice || day != item.billingDay || paid.compareTo(item.paidAmount ?: BigDecimal.ZERO) != 0 || auto != item.isSubscription || icon != item.icon.orEmpty()
    val leave = leaving(step == FORM && changed, onBack)
    val again = step == PICK && category.isNotEmpty()              // the form was on the screen already, so the way back leads there
    BackHandler(again) { step = FORM }
    fun save() {
        val price = when {
            !foreign -> body("amount" to amount, "currency" to main.takeIf { item?.foreign == true })
            samePrice -> body()               // the price didn't change: neither does what it came to
            else -> body("currency" to currency, "foreign_amount" to amount, "fx_rate" to rate)
        }
        val fields = if (next) body("category" to category, "description" to what, "amount" to amount) else JsonObject(body("category" to category, "description" to what, "billing_day" to day,
            "is_subscription" to (auto || now.auto), "paid_amount" to paid.takeIf { item != null && !item.isChecked }, "icon" to icon) + price)
        val path = if (next) "/api/next-month" else "/api/budget"
        doing.go({ if (item == null) wallet.change("POST", path, fields) else wallet.change("PUT", "$path/${item.id}", fields) }) { answer ->
            if (answer.json.word("past_due") == "true") added = answer.json.word("id").toIntOrNull()
            if (added == null) { voice.say(res.getString(if (item == null) R.string.item_added else R.string.saved)); onBack() }
        }
    }

    if (step == PICK) WhichCategory(all, category, { if (again) step = FORM else onBack() }) { category = it; auto = item?.isSubscription == true; step = FORM }
    else Page(title(item != null, next), leave, Modifier.imePadding(), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        // What has gone by its category's name so far may keep doing so.
        MainButton(stringResource(R.string.save), ::save, enabled = online && amount != null && (what.isNotEmpty() || item?.description?.isEmpty() == true), busy = doing.busy)
        Gap(12)
    }) {
        Panel(Modifier.fillMaxWidth(), PaddingValues(14.dp, 10.dp), { step = PICK }) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                CategoryMark(category)
                Beside({ Words(stringResource(R.string.change), 15, 700, shades.word) }, Modifier.weight(1f), middle = true) {
                    Column {
                        Words(categoryName(category), 15, 700, line = 21)
                        Words(needName(now.need), 13, 500, shades.sub, line = 18)
                    }
                }
            }
        }
        if (item == null && now.presets.isNotEmpty()) {
            Gap(12)
            Choices("", now.presets.map { it to it.name }, now.presets.find { it.name == what }) { name.setTextAndPlaceCursorAtEnd(it.name); auto = it.subscription }
        } else Gap(8)
        Field(name, stringResource(R.string.what_is_it), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), hint = now.presets.firstOrNull()?.name.orEmpty())
        Gap(8)
        if (!next) {
            val brand = Drawn.brands?.of(what, icon)
            Panel(Modifier.fillMaxWidth(), PaddingValues(14.dp, 10.dp), { asked = "icon" }) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    if (brand != null) BrandMark(brand, 40) else CategoryMark(category)
                    Beside({ Words(stringResource(R.string.change), 15, 700, shades.word) }, Modifier.weight(1f), middle = true) {
                        Column {
                            Words(stringResource(R.string.bill_icon), 13, 600, shades.sub, line = 18)
                            Words(brand?.name ?: stringResource(R.string.icon_category), 15, 700, line = 21)
                        }
                    }
                }
            }
            Gap(8)
        }
        Two({ Pick(stringResource(R.string.amount), amount?.let { a -> if (foreign) Money.of(currency, a) else Money.amount(a) }.orEmpty(), { asked = "amount" }, it, "0.00") },
            if (next) null else ({ Pick(stringResource(R.string.its_due_day), if (day == 0) "" else nth(day), { asked = "day" }, it, stringResource(R.string.none)) }))
        if (currencies != null || foreign) {
            Gap(8)
            val known = currencies?.find(currency)
            Two({ Pick(stringResource(R.string.priced_in), currency, { asked = "currency" }, it) }, if (!foreign) null else ({ Pick(stringResource(R.string.one_in, currency, main), rate?.let { r -> Money.plain(r, 4) }.orEmpty(), { asked = "rate" }, it,
                known?.sellRate?.let { r -> Money.plain(r, 4) } ?: stringResource(R.string.type_the_rate)) }))
            if (foreign) {
                val cost = amount?.let { a -> rate?.let { r -> (a * r).setScale(2, java.math.RoundingMode.HALF_UP) } ?: currencies?.cost(currency, a) }
                Words(listOfNotNull(cost?.let { stringResource(R.string.price_about, Money.egp(it)) }, if (known?.sellRate != null) stringResource(R.string.price_rate_follows, known.rateFrom) else stringResource(R.string.price_no_rate)).joinToString(" "),
                    13, 500, shades.sub, Modifier.padding(4.dp, 8.dp), line = 18)
            }
        }
        if (!next) {
            if (item != null && !item.isChecked) { Pick(stringResource(R.string.paid_so_far_name), paid.takeIf { it.signum() > 0 }?.let(Money::amount).orEmpty(), { asked = "paid" }, hint = "0.00"); Gap(8) }
            Gap(2)
            Column(Modifier.padding(horizontal = 4.dp)) {
                if (now.auto) Words(stringResource(R.string.auto_charged), 15, 600, line = 21) else ToggleRow(stringResource(R.string.auto_charged), auto, { auto = it })
                Words(stringResource(R.string.auto_charged_text), 13, 500, shades.sub, line = 18)
            }
        }
        Gap(16)
    }

    val close = { asked = "" }
    when (asked) {
        "icon" -> IconSheet(what, category, icon, close) { icon = it; close() }
        "amount" -> AskNumber(stringResource(R.string.amount), amount, close, Accepts(min = if (next) BigDecimal.ZERO else BigDecimal("0.01")), if (foreign) currency else "") { amount = it }
        "currency" -> OneCurrency(stringResource(R.string.priced_in), currencies, currency, close) { if (it != currency) { currency = it; rate = null } }
        "rate" -> RateSheet(currency, rate, currencies?.find(currency)?.sellRate, close) { rate = it }
        "paid" -> AskNumber(stringResource(R.string.paid_so_far_name), paid.takeIf { it.signum() > 0 }, close) { paid = it }
        "day" -> OneOf(stringResource(R.string.its_due_day), "", listOf(0 to stringResource(R.string.none)) + (1..31).map { it to "$it" }, day, close) { day = it }
    }
    added?.let { id ->
        Sheet({ added = null; onBack() }, stringResource(R.string.paid_already, what), stringResource(R.string.paid_already_text, nth(day))) {
            MainButton(stringResource(R.string.yes_paid), { ticks.set(id, what, true); added = null; onBack() })
            Gap(8)
            QuietButton(stringResource(R.string.not_yet), { voice.say(res.getString(R.string.item_added)); added = null; onBack() }, Modifier.fillMaxWidth())
        }
    }
}

/** What kind of thing it is. People can add categories of their own. */
@Composable
private fun WhichCategory(all: List<Category>, now: String, onBack: () -> Unit, onPick: (String) -> Unit) {
    var own by rememberSaveable { mutableStateOf(false) }
    val columns = if (LocalDensity.current.fontScale > 1.25f) 1 else 2
    Page(stringResource(R.string.choose_category), onBack, foot = {
        QuietButton(stringResource(R.string.own_category), { own = true }, Modifier.fillMaxWidth().padding(vertical = 10.dp), Icons.plus)
    }) {
        for ((need, title) in KINDS) {
            val some = all.filter { it.need == need }.ifEmpty { continue }
            Title(stringResource(title)); Gap(4)
            some.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                    row.forEach { category ->
                        val on = category.name == now
                        Row(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(if (on) shades.accent else shades.panel).selectable(on, role = Role.RadioButton) { onPick(category.name) }.heightIn(56.dp).padding(14.dp, 8.dp),
                            Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Sign(Icons.category(category.name), 22, if (on) shades.onAccent else shades.word)
                            Words(categoryName(category.name), 15, 700, if (on) shades.onAccent else shades.ink, Modifier.weight(1f), line = 20, lines = 2)
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
                Gap(8)
            }
        }
        Gap(8)
    }
    if (own) OwnCategories(all, { own = false }, onPick)
}

/** A category of the person's own, and the ones there are already. */
@Composable
private fun OwnCategories(all: List<Category>, onClose: () -> Unit, onPick: (String) -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val name = rememberTextFieldState()
    var need by rememberSaveable { mutableStateOf("need") }
    var going by rememberSaveable { mutableStateOf<Int?>(null) }
    val own = all.filter { it.ownId != null }
    own.find { it.ownId == going }?.let { category ->
        return Sure(stringResource(R.string.remove_name, category.name), stringResource(R.string.remove_category_text), stringResource(R.string.remove), doing, { going = null }) {
            doing.go({ wallet.change("DELETE", "/api/categories/${category.ownId}") }) { voice.say(res.getString(R.string.category_removed)); going = null }
        }
    }
    fun add() = doing.go({ wallet.change("POST", "/api/categories", body("name" to name.text.toString().trim(), "need" to need)) }) { onClose(); onPick(it.json.word("name")) }
    Sheet(onClose, stringResource(R.string.own_category)) {
        Field(name, stringResource(R.string.name), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), limit = 40, hint = stringResource(R.string.category_hint))
        Gap(14)
        Choices(stringResource(R.string.kind_of_spending), KINDS.map { (kind, _) -> kind to needName(kind) }, need) { need = it }
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.add_category), ::add, enabled = online && name.text.isNotBlank(), busy = doing.busy)
        if (own.isNotEmpty()) {
            Title(stringResource(R.string.yours)); Gap(4)
            own.forEach { category -> Item(category.name, needName(category.need), stringResource(R.string.remove), Modifier.padding(bottom = 6.dp), { going = category.ownId }) { CategoryMark(category.name) } }
        }
    }
}

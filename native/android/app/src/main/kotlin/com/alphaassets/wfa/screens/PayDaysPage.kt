package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Life
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.PayDays
import com.alphaassets.core.PaySource
import com.alphaassets.wfa.R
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
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.serialization.json.Json

private const val DAY = "day"
private const val GIVE = "give"
private const val ADD = "add"
private const val NONE = -1
private val saver = Saver<PayDays, String>({ Json.encodeToString(it) }, { Json.decodeFromString<PayDays>(it) })

/** How often the person is paid, and which paycheck starts their month. Spending, the budget list, donation and the limits follow from it. */
@Composable
fun PayDaysPage(onBack: () -> Unit) {
    val shown = known<PayDays>(Paths.PAYDAYS)
    val now = shown.value
    if (now == null) Page(stringResource(R.string.how_paid), onBack) { Nothing(shown) } else Paid(now, onBack)
}

@Composable
private fun Paid(saved: PayDays, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val life = known<Life>(Paths.LIFE).value?.lifePlan == true
    val doing = rememberDoing()
    val done = stringResource(R.string.saved)
    /** What the page started from. Someone else's change in the meantime doesn't touch what was typed. */
    val start by rememberSaveable(stateSaver = saver) { mutableStateOf(saved.toEdit()) }
    var form by rememberSaveable(stateSaver = saver) { mutableStateOf(start) }
    var asked by rememberSaveable { mutableStateOf("") }
    val close = { asked = "" }
    val leave = leaving(form != start, onBack)
    Page(stringResource(R.string.how_paid), leave, foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), { doing.go({ wallet.change("PUT", Paths.PAYDAYS, form.toSend(start)) }) { voice.say(done); onBack() } }, enabled = online && form.whole, busy = doing.busy)
        Gap(12)
    }) {
        Words(stringResource(R.string.how_paid_text), 15, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 14.dp), line = 21)
        Choices(stringResource(R.string.how_often), listOf(PayDays.ONCE to stringResource(R.string.paid_once), PayDays.MANY to stringResource(R.string.paid_many)), form.times) { form = form.copy(times = it) }
        when (form.times) {
            PayDays.ONCE -> Pick(stringResource(R.string.usual_pay_day), day(form.day), { asked = DAY }, hint = stringResource(R.string.pick_a_day), small = stringResource(R.string.pay_day_note))
            PayDays.MANY -> Several(form, life, { form = it }) { asked = it }
        }
        if (form.times == PayDays.ONCE || form.times == PayDays.MANY && form.sources.isNotEmpty()) {
            Gap(8)
            Pick(stringResource(R.string.give_from_each), if (form.give.signum() == 0) "" else Money.plain(form.give) + "%", { asked = GIVE }, hint = "0%")
            Title(stringResource(R.string.what_this_does))
            Panel(Modifier.fillMaxWidth()) { Effects(form, life) }
        }
        Gap(16)
    }
    when {
        asked == DAY -> OneOf(stringResource(if (form.times == PayDays.ONCE) R.string.usual_pay_day else R.string.month_starts_day), "", (1..31).map { it to "$it" }, form.day, close) { form = form.copy(day = it) }
        asked == GIVE -> AskNumber(stringResource(R.string.give_from_each), form.give, close, Accepts(BigDecimal.ZERO, BigDecimal(100)), "%") { form = form.copy(give = it) }
        asked == ADD -> OneSource(PaySource(), life, null, close) { form = form.copy(sources = form.sources + it.copy(main = form.sources.isEmpty())) }
        asked.isNotEmpty() -> asked.toInt().let { n ->
            form.sources.getOrNull(n)?.let { one ->
                OneSource(one, life, { form = form.copy(sources = form.sources.filterIndexed { i, _ -> i != n }); asked = "" }, close) { new -> form = form.copy(sources = form.sources.mapIndexed { i, old -> if (i == n) new else old }) }
            }
        }
    }
}

@Composable
private fun day(day: Int): String = if (day > 0) stringResource(R.string.day_of_month, day) else ""

/** The paychecks one by one, and the one that starts the month. */
@Composable
private fun ColumnScope.Several(form: PayDays, life: Boolean, onChange: (PayDays) -> Unit, onAsk: (String) -> Unit) {
    Title(stringResource(R.string.your_paychecks))
    if (form.sources.size < 2) Words(stringResource(R.string.two_paychecks), 14, 500, shades.sub, Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp), line = 20)
    form.sources.forEachIndexed { n, one ->
        val facts = listOfNotNull(if (one.day > 0) stringResource(R.string.day_of_month, one.day) else stringResource(R.string.day_changes), if (one.shares) null else stringResource(if (life) R.string.no_share else R.string.no_share_donation))
        Item(one.name, facts.joinToString(", "), modifier = Modifier.padding(bottom = 6.dp), onClick = { onAsk("$n") }, end = { Sign(Icons.edit, 20, shades.sub) })
    }
    QuietButton(stringResource(R.string.add_pay_source), { onAsk(ADD) }, Modifier.fillMaxWidth(), Icons.plus)
    if (form.sources.isEmpty()) return
    Gap(16)
    val main = form.sources.indexOfFirst { it.main }
    Choices(stringResource(R.string.what_starts_month), form.sources.mapIndexed { n, one -> n to one.name } + (NONE to stringResource(R.string.a_day_i_choose)), main) { n -> onChange(form.copy(sources = form.sources.mapIndexed { i, one -> one.copy(main = i == n) })) }
    if (main == NONE) Pick(stringResource(R.string.month_starts_day), day(form.day), { onAsk(DAY) }, hint = stringResource(R.string.pick_a_day))
    else if (form.sources[main].day == 0) Words(stringResource(R.string.main_needs_day, form.sources[main].name), 14, 600, shades.word, Modifier.padding(4.dp, 0.dp, 4.dp, 4.dp), line = 20)
}

/** One of several paychecks. */
@Composable
private fun OneSource(one: PaySource, life: Boolean, onRemove: (() -> Unit)?, onClose: () -> Unit, onDone: (PaySource) -> Unit) {
    val name = rememberTextFieldState(one.name)
    var day by rememberSaveable { mutableStateOf(one.day) }
    var shares by rememberSaveable { mutableStateOf(one.shares) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val called = name.text.toString().trim()
    Sheet(onClose, stringResource(if (onRemove == null) R.string.add_pay_source else R.string.a_pay_source), foot = {
        Gap(8)
        MainButton(stringResource(R.string.done), { onDone(one.copy(name = called, day = day, shares = shares)); onClose() }, enabled = called.isNotEmpty())
        if (onRemove != null) { Gap(8); QuietButton(stringResource(R.string.remove), onRemove, Modifier.fillMaxWidth(), Icons.trash) }
    }, stays = true) {
        Field(name, stringResource(R.string.name), Modifier.imePadding(), KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), limit = 40, hint = stringResource(R.string.pay_source_hint))
        Gap(8)
        Pick(stringResource(R.string.pay_usual_day), day(day), { picking = true }, hint = stringResource(R.string.day_changes))
        Gap(8)
        ToggleRow(stringResource(if (life) R.string.takes_part else R.string.takes_part_donation), shares, { shares = it })
    }
    if (picking) OneOf(stringResource(R.string.pay_usual_day), "", listOf(0 to stringResource(R.string.day_changes)) + (1..31).map { it to "$it" }, day, { picking = false }) { day = it }
}

/** What the answers do to each part of the app. */
@Composable
private fun Effects(form: PayDays, life: Boolean) {
    val donation = stringResource(if (life) R.string.donation_and_life else R.string.donation)
    val main = form.sources.any { it.main }
    @Composable fun line(name: String, text: String) { Words(name, 15, 700, line = 21); Words(text, 14, 500, shades.sub, Modifier.padding(bottom = 8.dp), line = 20) }
    line(stringResource(R.string.spending), when { form.times == PayDays.ONCE -> stringResource(R.string.does_spending_once); main -> stringResource(R.string.does_spending_main); else -> stringResource(R.string.does_spending_day, form.day.coerceAtLeast(1)) })
    line(stringResource(R.string.budget_list), when { form.times == PayDays.ONCE -> stringResource(R.string.does_budget_once); main -> stringResource(R.string.does_budget_main); else -> stringResource(R.string.does_budget_day, form.day.coerceAtLeast(1)) })
    line(donation, stringResource(if (form.times == PayDays.ONCE) R.string.does_donation_once else R.string.does_donation_many))
    line(stringResource(R.string.monthly_limits), stringResource(R.string.does_limits))
}

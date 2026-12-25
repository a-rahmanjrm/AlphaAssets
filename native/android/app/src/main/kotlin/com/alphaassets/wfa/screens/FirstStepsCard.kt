package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.FirstStep
import com.alphaassets.core.FirstSteps
import com.alphaassets.core.Life
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

private const val HIDE = "hide"
private const val PAY_DAY = "payday"
private const val DAY = "day"
private const val GIVE = "give"

/** What a new database still needs, each one tap away. It goes when all of it is done, or when the person puts it away. */
@Composable
fun FirstStepsCard(setup: FirstSteps, onBank: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val doing = rememberDoing()
    var asked by rememberSaveable { mutableStateOf("") }
    val close = { asked = ""; doing.problem = null }
    Panel(Modifier.fillMaxWidth(), PaddingValues(top = 6.dp, bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Words(stringResource(R.string.first_steps, setup.steps.count { it.done }, setup.steps.size), 18, 800, modifier = Modifier.weight(1f).semantics { heading() }, tight = -1f, line = 25)
            QuietButton(stringResource(R.string.hide_it), { asked = HIDE }, ink = shades.word)
        }
        setup.steps.forEachIndexed { i, step ->
            val place = lead(step.href)
            One(i + 1, step, when {
                step.done -> null
                step.key == "bank" -> onBank
                step.key == "cash" -> { { go(Place.Count) } }
                step.key == PAY_DAY -> { { asked = PAY_DAY } }
                step.key == "bills" -> { { go(Place.Item()) } }
                place != null -> { { go(place) } }
                else -> null
            })
        }
    }
    when (asked) {
        HIDE -> Sure(stringResource(R.string.hide_steps_ask), stringResource(R.string.hide_steps_text), stringResource(R.string.hide_it), doing, close, stringResource(R.string.not_now)) { doing.go({ wallet.change("POST", "${Paths.SETUP}/hide") }) { close() } }
        PAY_DAY -> PayDaySheet(close)
    }
}

@Composable
private fun One(number: Int, step: FirstStep, onClick: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).heightIn(56.dp).padding(16.dp, 8.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    Box(Modifier.size(30.dp).clip(RoundedCornerShape(10.dp)).background(if (step.done) shades.accent else shades.up), Alignment.Center) {
        if (step.done) Sign(Icons.check, 18, shades.onAccent) else Words("$number", 15, 800, shades.ink)
    }
    Column(Modifier.weight(1f)) {
        Words(step.title, 16, 700, if (step.done) shades.sub else shades.ink, line = 22)
        Words(if (step.done) stringResource(R.string.done) else step.detail, 14, 500, shades.sub, line = 20)
    }
    if (onClick != null) Sign(Icons.right, 18, shades.sub)
}

/** The day the money comes, and what is given from it. The share is only sent when the person picked one: it may have been set on its own page before. */
@Composable
private fun PayDaySheet(onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val life = known<Life>(Paths.LIFE).value
    var day by rememberSaveable { mutableIntStateOf(0) }
    var give by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var asked by rememberSaveable { mutableStateOf("") }
    val share = give ?: life?.settings?.paycheckDonationPercent
    val plan = life?.lifePlan == true
    Sheet(onClose, stringResource(R.string.your_pay_day)) {
        Pick(stringResource(R.string.usual_pay_day), if (day > 0) stringResource(R.string.day_of_month, day) else "", { asked = DAY }, hint = stringResource(R.string.pick_a_day))
        Gap(8)
        Pick(stringResource(R.string.give_from_each), share?.let { Money.plain(it) + "%" }.orEmpty(), { asked = GIVE }, hint = "–")
        Words(stringResource(R.string.give_later, stringResource(if (plan) R.string.life else R.string.savings), stringResource(if (plan) R.string.plan_settings else R.string.paycheck_settings)), 14, 500, shades.sub, Modifier.padding(4.dp, 8.dp), line = 20)
        Gap(8)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.save), {
            val fields = listOfNotNull("pay_day" to day, give?.let { "paycheck_donation_percent" to it })
            doing.go({ wallet.change("POST", "${Paths.LIFE}/settings", body(*fields.toTypedArray())); voice.say(res.getString(R.string.pay_day_saved, day)) }) { onClose() }
        }, enabled = day > 0 && online, busy = doing.busy)
    }
    when (asked) {
        DAY -> OneOf(stringResource(R.string.usual_pay_day), "", (1..31).map { it to "$it" }, day, { asked = "" }) { day = it }
        GIVE -> AskNumber(stringResource(R.string.give_from_each), share, { asked = "" }, Accepts(BigDecimal.ZERO, BigDecimal(100)), "%") { give = it }
    }
}

/** Says it once when the last step was just done, wherever that was. That step has its own "Saved", which comes first. */
@Composable
fun AllSet(setup: FirstSteps?) {
    val voice = LocalVoice.current
    val said = stringResource(R.string.all_set)
    var showing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(setup) {
        if (setup?.finished == true && showing) voice.say(said, after = true)
        if (setup != null) showing = setup.show
    }
}

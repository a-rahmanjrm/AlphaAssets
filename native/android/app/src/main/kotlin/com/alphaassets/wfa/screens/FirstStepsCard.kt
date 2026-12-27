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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alphaassets.core.FirstStep
import com.alphaassets.core.FirstSteps
import com.alphaassets.core.Paths
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Heading
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

private const val HIDE = "hide"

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
            Heading(stringResource(R.string.first_steps, setup.steps.count { it.done }, setup.steps.size), 18, Modifier.weight(1f), 25)
            QuietButton(stringResource(R.string.hide_it), { asked = HIDE }, ink = shades.word)
        }
        setup.steps.forEachIndexed { i, step ->
            val place = lead(step.href)
            One(i + 1, step, when {
                step.done -> null
                step.key == "bank" -> onBank
                step.key == "cash" -> { { go(Place.Count) } }
                step.key == "payday" -> { { go(Place.PayDays) } }
                step.key == "bills" -> { { go(Place.Item()) } }
                place != null -> { { go(place) } }
                else -> null
            })
        }
    }
    if (asked == HIDE) Sure(stringResource(R.string.hide_steps_ask), stringResource(R.string.hide_steps_text), stringResource(R.string.hide_it), doing, close, stringResource(R.string.not_now)) { doing.go({ wallet.change("POST", "${Paths.SETUP}/hide") }) { close() } }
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

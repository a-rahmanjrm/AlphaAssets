package com.alphaassets.wfa.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Answers
import com.alphaassets.core.BankEntry
import com.alphaassets.core.BankList
import com.alphaassets.core.BankPick
import com.alphaassets.core.Tongue
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Drawn
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.UpTo
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

/** A bank's name in the language that is spoken. */
fun called(bank: BankEntry): String = bank.called(Tongue.now == Tongue.AR)

/** The square with a bank's icon: its letters where the picture is missing, a bank where none is known, and someone for a loan that is from a [person]. */
@Composable
fun BankMark(code: String, size: Int = 40, person: Boolean = false) {
    val bank = Drawn.banks?.get(code)
    val picture = bank?.let(Drawn::bank)
    val shape = RoundedCornerShape((size * .34f).dp)
    if (picture != null) return Image(picture, null, Modifier.size(size.dp).clip(shape).border(1.dp, Color.Gray.copy(alpha = .35f), shape))
    Box(Modifier.size(size.dp).clip(shape).background(shades.up).clearAndSetSemantics { }, Alignment.Center) {
        // A picture made of letters: it doesn't grow with the text. The bank's name next to it does.
        if (bank != null) UpTo(1f) { OneLine(bank.short, size / 3, 8, 800, shades.word, Modifier.padding(horizontal = 3.dp)) }
        else Sign(if (person) Icons.person else Icons.bank, size * 21 / 40, shades.word)
    }
}

/** A bank's icon for the corner of a big card. Without a bank the card keeps its own sign. */
fun corner(code: String): (@Composable () -> Unit)? = if (Drawn.banks?.get(code) == null) null else ({ BankMark(code, 44) })

/** Something that can be picked besides the banks: its [mark] is the bank whose icon it shows. */
class Choice(val code: String, val mark: String, val name: String, val sub: String)

/** Every bank by country, Egypt and the Gulf first, looked for in English or Arabic. [first]: what else can be picked. [now]: what is picked already. [none]: what to say when no bank has the name. */
@Composable
fun EveryBank(first: List<Choice>, now: String?, onBack: () -> Unit, none: String, fits: (BankEntry) -> Boolean = { true }, able: Boolean = true, foot: @Composable ColumnScope.() -> Unit = {}, onPick: (String) -> Unit) {
    val typed = rememberTextFieldState()
    val text = typed.text.toString()
    val list = Drawn.banks
    val palestine = stringResource(R.string.palestine)
    fun land(code: String) = if (code == "PS") palestine else Tongue.now.land(code)
    val found = remember(list, text) { list?.groups(text, ::land, fits).orEmpty() }
    Page(stringResource(R.string.which_bank), onBack, Modifier.imePadding(), scroll = false, foot = foot) {
        Field(typed, stringResource(R.string.search_banks), keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), limit = 60)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable fun row(code: String, mark: String, name: String, sub: String) =
                Item(name, sub, onClick = { if (able) onPick(code) }, end = if (code == now) ({ Sign(Icons.check, 22, shades.word) }) else null) { BankMark(mark) }
            if (text.isBlank()) items(first, key = { "first ${it.code}" }) { row(it.code, it.mark, it.name, it.sub) }
            if (found.isEmpty()) item("none") { Words(none, 16, 500, shades.sub, Modifier.padding(4.dp), line = 23) }
            for ((where, banks) in found) {
                item("in $where") { Title(when (where) { BankList.REGION -> stringResource(R.string.rest_of_region); BankList.WORLD -> stringResource(R.string.rest_of_world); else -> land(where) }) }
                items(banks, key = { it.code }) { bank ->
                    val more = listOfNotNull(land(bank.country).takeIf { where == BankList.REGION || where == BankList.WORLD }, if (bank.islamic) stringResource(R.string.islamic_bank) else null)
                    row(bank.code, bank.code, called(bank), listOf(bank.called(Tongue.now != Tongue.AR), more.joinToString(", ")).filter { it.isNotEmpty() }.joinToString("\n"))
                }
            }
        }
    }
    BackHandler(onBack = onBack)
}

/** The bank of a certificate or a loan: found by itself, none, or one from the list. [own]: the one it shows by itself. */
@Composable
fun BankPicker(now: String, own: String, onBack: () -> Unit, onPick: (String) -> Unit) {
    val found = Drawn.banks?.get(own)
    val none = Choice(if (found == null) "" else BankList.NONE, "", stringResource(R.string.no_bank), stringResource(R.string.general_bank_icon))
    EveryBank(listOfNotNull(found?.let { Choice("", own, stringResource(R.string.found_by_itself), called(it)) }, none), now, onBack, stringResource(R.string.no_bank_named), onPick = onPick)
}

/** A bank's name with its icon in front. The icon follows what is typed; a tap on it opens the list. */
@Composable
fun BankField(text: TextFieldState, label: String, mark: String, keyboard: KeyboardOptions, hint: String = "", onChoose: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(shades.panel), verticalAlignment = Alignment.CenterVertically) {
    val bank = Drawn.banks?.get(mark)
    val says = if (bank == null) stringResource(R.string.choose_the_bank) else stringResource(R.string.bank_is, called(bank))
    Row(Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onChoose).heightIn(62.dp).padding(start = 12.dp, end = 4.dp).semantics { contentDescription = says }, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        BankMark(mark, 44)
        Sign(Icons.down, 16, shades.sub)
    }
    Field(text, label, Modifier.weight(1f), keyboard, limit = 80, hint = hint)
}

val pickSaver = Saver<BankPick, String>({ Answers.encodeToString(it) }, { Answers.decodeFromString(it) })

/** [code] was picked: its name is written where nothing, or another bank's name, stood. Someone's own words stay. */
fun TextFieldState.take(code: String): BankPick {
    val list = Drawn.banks
    val bank = list?.get(code)
    if (bank != null && (text.isBlank() || list.find(text.toString()).isNotEmpty())) setTextAndPlaceCursorAtEnd(called(bank))
    return BankPick(code, text.toString())
}

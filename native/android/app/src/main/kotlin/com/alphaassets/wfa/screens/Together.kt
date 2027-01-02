package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.DebtReport
import com.alphaassets.core.Lent
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Person
import com.alphaassets.core.Question
import com.alphaassets.core.Together
import com.alphaassets.core.body
import com.alphaassets.core.bySize
import com.alphaassets.core.firstName
import com.alphaassets.core.whatsapp
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Message
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.coroutines.delay

// A debt two people of this server keep together: what the other one wrote, asking them, and what the two agree on.

/** What somebody wrote about a debt between them and this person. It counts here only after a yes. */
@Composable
fun QuestionCard(ask: Question, people: List<Person>, modifier: Modifier = Modifier) = Panel(modifier.fillMaxWidth()) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val door = LocalDoor.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val session by wallet.session.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var whose by rememberSaveable(ask.id) { mutableStateOf(ask.person?.uid.orEmpty()) }
    var have by rememberSaveable(ask.id) { mutableStateOf(ask.there) }
    var own by rememberSaveable(ask.id) { mutableStateOf<BigDecimal?>(null) }
    var sheet by rememberSaveable(ask.id) { mutableStateOf("") }
    val person = people.find { it.uid == whose }
    val can = online && !doing.busy
    // Only for somebody there is something with can it be there already.
    val maybeThere = ask.there || person != null && person.balance.signum() != 0
    fun answer(yes: Boolean, vararg more: Pair<String, Any?>) = doing.go({
        val reply = wallet.change("POST", "${Paths.ASKS}/${ask.id}", body("yes" to yes, *more)).json
        val (name, balance) = reply.word("full_name") to reply.amount("balance")
        voice.say(when (balance?.signum()) {
            null -> res.getString(R.string.saved)
            0 -> res.getString(R.string.saved_settled, name)
            1 -> res.getString(R.string.saved_owes_you, name, Money.egp(balance))
            else -> res.getString(R.string.saved_you_owe, name, Money.egp(balance.abs()))
        })
    }) { sheet = "" }
    Words(listOf(ask.from, number(ask.phone)).filter { it.isNotEmpty() }.joinToString(" · "), 15, 800, line = 21)
    Words(ask.text, 16, 600, modifier = Modifier.padding(top = 2.dp), line = 22)
    val about = listOf(ask.detail, ask.description).filter { it.isNotEmpty() }.joinToString(" · ")
    if (about.isNotEmpty()) Words(about, 14, 500, shades.sub, Modifier.padding(top = 2.dp), line = 20)
    if (ask.elsewhere) Words(stringResource(R.string.belongs_to_database, ask.workspace?.name.orEmpty()), 14, 500, shades.sub, line = 20)
    if (ask.new && !ask.elsewhere) {
        Gap(8)
        if (ask.person?.sure == true) Words(stringResource(R.string.in_your_list, ask.person?.fullName.orEmpty()), 14, 600, shades.sub, line = 20)
        else Pick(stringResource(R.string.who_in_your_list), person?.fullName ?: stringResource(R.string.someone_new), { sheet = "who" }, fill = shades.up)
        if (ask.ownAmount) { Gap(8); Pick(stringResource(R.string.how_much_in, ask.myCurrency), own?.let(Money::amount).orEmpty(), { sheet = "own" }, hint = "0.00", fill = shades.up) }
        if (maybeThere) ToggleRow(stringResource(R.string.have_it_already), have, { have = it }, 14, 500)
    }
    Gap(10)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    @Composable fun yes(text: Int, enabled: Boolean = can, what: () -> Unit) = QuietButton(stringResource(text), what, fill = shades.accent, ink = shades.onAccent, enabled = enabled)
    @Composable fun no(text: Int, what: () -> Unit) = QuietButton(stringResource(text), what, fill = shades.up, enabled = can)
    val there = session?.databases?.find { it.id == ask.workspace?.id }
    Abreast {
        when {
            ask.elsewhere -> yes(R.string.open_that_database, can && there != null) {
                // The pages of the other database have to be there before one of them can be opened.
                doing.go({ wallet.choose(there!!); delay(400); door.page = Place.Debts })
            }
            ask.new -> {
                no(R.string.no_answer) { sheet = "no" }
                yes(R.string.yes_right, can && (!ask.ownAmount || own != null)) { answer(true, "uid" to whose, "have" to (have && maybeThere), "amount" to own) }
            }
            ask.ask == Question.DUE -> { no(R.string.keep_my_day) { answer(false) }; yes(R.string.use_that_day) { answer(true) } }
            ask.hasRow && ask.ask != Question.DUE_NO -> { no(R.string.keep_mine) { answer(false) }; yes(R.string.delete_mine_too) { answer(true) } }
            else -> no(R.string.all_right) { answer(true) }
        }
    }
    if (ask.first && !ask.elsewhere) { Gap(8); QuietButton(stringResource(R.string.no_and_block), { sheet = "block" }, Modifier.fillMaxWidth(), fill = shades.up, enabled = can) }
    val close = { sheet = ""; doing.problem = null }
    when (sheet) {
        "who" -> Sheet(close, stringResource(R.string.who_in_your_list)) {
            Choices("", listOf("" to stringResource(R.string.someone_new)) + people.filter { !it.isArchived || it.uid == whose }.bySize().map { it.uid to it.fullName }, whose) { whose = it; sheet = "" }
        }
        "own" -> AskNumber(stringResource(R.string.how_much_in, ask.myCurrency), own, close, Accepts(min = BigDecimal("0.01"))) { own = it }
        "no" -> Sure(stringResource(R.string.say_no_ask), stringResource(R.string.say_no_text), stringResource(R.string.yes_say_no), doing, close, stringResource(R.string.not_now)) { answer(false) }
        "block" -> Sure(stringResource(R.string.block_ask), stringResource(R.string.block_text), stringResource(R.string.yes_block), doing, close, stringResource(R.string.not_now)) { answer(false, "block" to true) }
    }
}

/** What this person and the other one agree on, or that they could. */
@Composable
fun Kept(shared: Together?, doing: Doing, onFind: () -> Unit, onAsk: () -> Unit) = Panel(Modifier.fillMaxWidth()) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    @Composable fun button(text: Int, what: () -> Unit) { Gap(10); QuietButton(stringResource(text), what, Modifier.fillMaxWidth(), fill = shades.up, enabled = online && !doing.busy) }
    if (shared == null) {
        Words(stringResource(R.string.together_text), 15, 500, shades.sub, line = 21)
        button(R.string.ask_to_confirm, onFind)
        return@Panel
    }
    Words(stringResource(R.string.kept_with, shared.username), 16, 700, line = 22)
    if (shared.phone.isNotEmpty()) Words(number(shared.phone), 14, 500, shades.sub, line = 20)
    Gap(4)
    Fact(stringResource(R.string.both_agree), if (shared.agreed.signum() == 0) stringResource(R.string.nothing_open) else owes(shared.agreed).replaceFirstChar(Char::uppercase))
    if (shared.waiting.signum() != 0) Fact(stringResource(R.string.waits_for_answer), Money.egp(shared.waiting.abs()))
    if (shared.rest.signum() != 0) { Fact(stringResource(R.string.never_asked), Money.egp(shared.rest.abs())); button(R.string.ask_about_it, onAsk) }
}

/** What became of an entry on the other side. */
@Composable
fun state(shared: String, newDay: Boolean): String = when {
    newDay -> stringResource(R.string.tag_new_day)
    shared == "waiting" -> stringResource(R.string.tag_waiting)
    shared == "agreed" -> stringResource(R.string.tag_agreed)
    shared == "declined" -> stringResource(R.string.tag_declined)
    shared == "closed" -> stringResource(R.string.tag_closed)
    else -> ""
}

/** Finds the other person's account, says what they will see, and asks them. [known]: their username, when their number was found by itself. */
@Composable
fun Connect(person: Person, known: String, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val doing = rememberDoing()
    var found by rememberSaveable { mutableStateOf(known) }
    if (found.isEmpty()) return Sheet(onClose, stringResource(R.string.are_they_here), stringResource(R.string.are_they_here_text)) {
        val online by wallet.online.collectAsStateWithLifecycle()
        val who = rememberTextFieldState(person.phoneShown)
        val can = who.text.isNotBlank() && online
        fun find() { if (can) doing.go({ wallet.find(who.text.toString()) }) { if (it == null) doing.problem = res.getString(R.string.nobody_found) else found = it } }
        Field(who, stringResource(R.string.username_or_number), keyboard = lastTyped, done = { find() }, limit = 64)
        Gap(8)
        QuietButton(stringResource(R.string.from_contacts), rememberContact { _, picked -> who.edit { replace(0, length, picked) } }, Modifier.fillMaxWidth(), Icons.person)
        Gap(12)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.find), ::find, enabled = can, busy = doing.busy)
    }
    val text = listOf(if (person.balance.signum() != 0) stringResource(R.string.asked_to_confirm, Money.egp(person.balance.abs())) else "", stringResource(R.string.what_they_see)).filter { it.isNotEmpty() }.joinToString(" ")
    Sure(stringResource(R.string.keep_with_ask, found), text, stringResource(R.string.yes_ask_them), doing, onClose, stringResource(R.string.not_now)) {
        doing.go({
            val asked = wallet.change("POST", "/api/persons/${person.uid}/connect", body("who" to found)).json.word("asked") == "true"
            voice.say(res.getString(if (asked) R.string.they_are_asked else R.string.now_connected))
        }) { onClose() }
    }
}

/** How somebody is called in this person's own list, and their number. */
@Composable
fun NameAndNumber(person: Person, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.name_and_number)) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val saved = stringResource(R.string.saved)
    val doing = rememberDoing()
    val name = rememberTextFieldState(person.fullName)
    val phone = rememberTextFieldState(person.phoneShown)
    val pick = rememberContact { _, picked -> phone.edit { replace(0, length, picked) } }
    val can = name.text.isNotBlank() && online
    fun go() { if (can) doing.go({ wallet.change("PUT", "/api/persons/${person.uid}", body("full_name" to name.text.toString().trim(), "phone" to phone.text.toString().trim())); voice.say(saved) }) { onClose() } }
    Field(name, stringResource(R.string.name), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next), limit = 80)
    Gap(8)
    NumberField(phone, stringResource(R.string.phone_optional), done = { go() })
    Gap(8)
    QuietButton(stringResource(R.string.from_contacts), pick, Modifier.fillMaxWidth(), Icons.person)
    Words(stringResource(R.string.name_and_number_text), 14, 500, shades.sub, Modifier.padding(4.dp, 10.dp), line = 20)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    MainButton(stringResource(R.string.save), ::go, enabled = can, busy = doing.busy)
}

/** The message with what is between the two, as [person] would get it. It leaves the phone only when the person sends it in WhatsApp. [waiting]: something isn't on the server yet, so it isn't in here. */
@Composable
fun ReportSheet(person: Person, entries: List<Lent>, waiting: Boolean, onClose: () -> Unit) {
    val open = rememberBrowser()
    val said = DebtReport.text(person.fullName, entries, LocalWallet.current.today(), DebtReport.Words(
        stringResource(R.string.report_title), stringResource(R.string.report_hi), stringResource(R.string.report_you_got), stringResource(R.string.report_you_paid), stringResource(R.string.report_i_got), stringResource(R.string.report_i_paid),
        stringResource(R.string.report_up_to), stringResource(R.string.report_total), stringResource(R.string.report_left), stringResource(R.string.report_left_for_me), stringResource(R.string.report_even), stringResource(R.string.report_by), stringResource(R.string.report_was_due), stringResource(R.string.report_thanks)))
    val about = listOfNotNull(stringResource(R.string.report_sheet_text), stringResource(R.string.report_no_number).takeIf { person.phone.isEmpty() }, stringResource(R.string.report_waiting).takeIf { waiting })
    Sheet(onClose, stringResource(R.string.report_sheet, firstName(person.fullName)), about.joinToString(" "), foot = {
        Gap(12)
        MainButton(stringResource(R.string.send_whatsapp), { open(whatsapp(person.phone, said)); onClose() })
        Gap(8)
        CopyButton(R.string.copy_message, Modifier.fillMaxWidth()) { said }
    }) { Panel(Modifier.fillMaxWidth()) { Message(said) } }
}

/** Opens WhatsApp at somebody who owes this person something, with a few friendly words. They are sent only when the person sends them. */
@Composable
fun rememberReminder(person: Person): () -> Unit {
    val open = rememberBrowser()
    val today = LocalWallet.current.today()
    val day = person.nextDue?.day
    val words = listOfNotNull(stringResource(R.string.remind_words, Money.egp(person.balance)), day?.let { stringResource(R.string.remind_day, days.short(it, today)) }).joinToString(" ")
    return { open(whatsapp(person.phone, words)) }
}

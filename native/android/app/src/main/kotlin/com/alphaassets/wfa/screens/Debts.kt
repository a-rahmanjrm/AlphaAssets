package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Question
import com.alphaassets.core.Questions
import com.alphaassets.core.GAVE
import com.alphaassets.core.GOT
import com.alphaassets.core.Lent
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Person
import com.alphaassets.core.PersonHistory
import com.alphaassets.core.Waiting
import com.alphaassets.core.between
import com.alphaassets.core.body
import com.alphaassets.core.bySize
import com.alphaassets.core.initials
import com.alphaassets.core.sameName
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.FaceOr
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Portrait
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.low
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.tiny
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Money between you and the people you know. */
@Composable
fun Debts(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<List<Person>>(Paths.PEOPLE)
    val all = shown.value.orEmpty()
    val (away, people) = all.bySize().partition { it.isArchived }
    val unsent = unsent(Waiting.DEBT)
    val asks = questions()
    var archived by rememberSaveable { mutableStateOf(false) }
    val add = { go(Place.AddDebt()) }
    ListPage(stringResource(R.string.debts), shown, listOf(Paths.PEOPLE, Paths.ASKS), onBack, { Plus(stringResource(R.string.money_with_someone), add) }) {
        if (asks.isNotEmpty()) {
            item("asks") { Title(stringResource(R.string.waiting_for_you)) }
            items(asks, key = { "ask ${it.id}" }) { QuestionCard(it, all, Modifier.animateItem()) }
            item("after asks") { Gap(8) }
        }
        if (all.isEmpty() && unsent.isEmpty()) { item("empty") { Empty(stringResource(R.string.debts_empty), stringResource(R.string.add_first), add) }; return@ListPage }
        item("both") {
            val (owed, owe) = all.between()
            Abreast(Modifier.padding(bottom = 4.dp)) { Side(stringResource(R.string.owed_to_you), owed); Side(stringResource(R.string.you_owe), owe) }
        }
        items(unsent, key = { it.key }) { Unsaved(it, Modifier.animateItem()) }
        val (owing, even) = people.partition { it.balance.signum() != 0 }
        for ((title, those) in listOf(R.string.outstanding_debts to owing, R.string.everyone_else to even)) if (those.isNotEmpty()) {
            item("title $title") { Title(stringResource(title)) }
            items(those, key = { it.uid }) { OnePerson(it, Modifier.animateItem()) }
        }
        if (away.isNotEmpty()) {
            item("archived") { QuietButton(stringResource(if (archived) R.string.hide_archived else R.string.show_archived, away.size), { archived = !archived }, Modifier.fillMaxWidth().padding(top = 8.dp), Icons.archive) }
            if (archived) items(away, key = { it.uid }) { OnePerson(it, Modifier.animateItem()) }
        }
    }
}

/** What others wrote and this person hasn't answered. An older server knows nothing of it, and isn't asked. */
@Composable
private fun questions(): List<Question> {
    val session by LocalWallet.current.session.collectAsStateWithLifecycle()
    return if (session?.phone == null) emptyList() else known<Questions>(Paths.ASKS).value?.asks.orEmpty()
}

@Composable
private fun Side(name: String, amount: BigDecimal) = Panel(Modifier, PaddingValues(14.dp, 12.dp)) {
    Words(name, 14, 600, shades.sub, line = 19)
    OneLine(Money.amount(amount), 20, 12, 800, shades.ink, align = TextAlign.Start)
}

@Composable
private fun OnePerson(person: Person, modifier: Modifier) {
    val go = LocalGo.current
    val settled = person.balance.signum() == 0
    val today = LocalWallet.current.today()
    val about = listOfNotNull(stringResource(when { settled -> R.string.settled; person.balance.signum() > 0 -> R.string.owes_you; else -> R.string.you_owe }), person.nextDue?.day?.let { stringResource(R.string.due_by, days.short(it, today)) },
        stringResource(R.string.waits_for_them).takeIf { (person.user?.waiting ?: 0) > 0 }).joinToString(", ")
    Item(person.fullName, about, if (settled) "" else Money.amount(person.balance.abs()), modifier, { go(Place.Person(person.uid)) }) { Portrait(person.fullName, person.face) }
}

/** "owes you EGP 650.00", "you owe them EGP 650.00" or "settled", to go on after a name. */
@Composable
fun owes(balance: BigDecimal): String = when (balance.signum()) { 0 -> stringResource(R.string.settled_small); 1 -> stringResource(R.string.owes_you_small, Money.egp(balance)); else -> stringResource(R.string.you_owe_small, Money.egp(balance.abs())) }

/** One person: what is open between you, and how it came to that. [ask]: the account that has their number, to offer keeping it together. */
@Composable
fun PersonPage(uid: String, ask: String, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val people = known<List<Person>>(Paths.PEOPLE)
    val history = known<PersonHistory>(Paths.person(uid))
    val doing = rememberDoing()
    var sheet by rememberSaveable { mutableStateOf(if (ask.isEmpty()) "" else "connect") }
    var entry by remember { mutableStateOf<Lent?>(null) }
    var dating by remember { mutableStateOf<Lent?>(null) }
    val session by wallet.session.collectAsStateWithLifecycle()
    /** The server knows about numbers, days and keeping a debt together. */
    val able = session?.phone != null
    val shared = history.value?.person?.shared
    val person = people.value?.find { it.uid == uid }
    val name = person?.fullName ?: history.value?.person?.fullName.orEmpty()
    val balance = person?.balance
    val open = balance != null && balance.signum() != 0
    val unsent = unsent(Waiting.DEBT).filter { change -> (Json.parseToJsonElement(change.body) as? JsonObject)?.let { it.word("uid") == uid || sameName(it.word("name"), name) } == true }
    fun archive(to: Boolean, undo: Boolean = true): Unit = doing.go({ wallet.change("POST", "/api/persons/$uid/archive", body("archived" to to)) }) {
        voice.say(res.getString(if (to) R.string.archived else R.string.restored), if (undo) res.getString(R.string.undo) else null) { archive(!to, false) }
    }
    ListPage(name, history, listOf(Paths.PEOPLE, Paths.person(uid)), onBack, {
        if (person != null) More(name, listOfNotNull(
            Option(stringResource(R.string.name_and_number), Icons.edit) { sheet = "name" }.takeIf { able },
            Option(stringResource(if (person.face.isNullOrEmpty()) R.string.face_add else R.string.face_change), Icons.person) { sheet = "face" }.takeIf { person.face != null },
            Option(stringResource(R.string.disconnect), Icons.close) { sheet = "disconnect" }.takeIf { shared != null },
            if (person.isArchived) Option(stringResource(R.string.restore), Icons.restore) { archive(false) } else Option(stringResource(R.string.archive), Icons.archive) { archive(true) },
            Option(stringResource(R.string.delete), Icons.trash) { sheet = "delete" }))
    }) {
        item("card") {
            BigCard(if (balance == null) name else stringResource(when { !open -> R.string.settled; balance.signum() > 0 -> R.string.owes_you; else -> R.string.you_owe }), Icons.debts, balance?.abs(), if (person?.isArchived == true) stringResource(R.string.archived) else "",
                listOfNotNull(Act(stringResource(R.string.add_money)) { go(Place.AddDebt(uid)) }, Act(stringResource(R.string.part_paid_back)) { sheet = "part" }.takeIf { open }, Act(stringResource(R.string.all_paid_back)) { sheet = "all" }.takeIf { open }),
                face = person?.takeIf { it.face != null }?.let { one -> {
                    val says = stringResource(if (one.face.isNullOrEmpty()) R.string.face_add else R.string.face_change)
                    Box(Modifier.clip(RoundedCornerShape(19.dp)).clickable(onClickLabel = says, role = Role.Button) { sheet = "face" }.semantics { contentDescription = says }) { Portrait(name, one.face, 56) }
                } })
            Refusal(doing, Modifier.padding(top = 8.dp))
        }
        if (able && person != null && history.value != null) item("together") {
            Kept(shared, doing, { sheet = "connect" }) { doing.go({ wallet.change("POST", "/api/persons/$uid/ask"); voice.say(res.getString(R.string.they_are_asked)) }) }
            if (person.phone.isNotEmpty() && person.balance.signum() > 0) QuietButton(stringResource(R.string.remind_whatsapp), rememberReminder(person), Modifier.fillMaxWidth().padding(top = 6.dp), Icons.messages)
        }
        item("history") { Title(stringResource(R.string.history)) }
        items(unsent, key = { it.key }) { Unsaved(it, Modifier.animateItem()) }
        val lent = history.value?.transactions.orEmpty()
        if (lent.isEmpty() && unsent.isEmpty()) item("none") { Words(stringResource(R.string.nothing_recorded), 16, 500, shades.sub, Modifier.padding(4.dp), line = 23) }
        items(lent, key = { it.id }) { one ->
            val what = stringResource(if (one.gave) R.string.you_gave else R.string.you_got)
            Item(one.description.ifEmpty { what }, listOf(what.takeIf { one.description.isNotEmpty() }, near(one.txnDate), one.dueDate?.let { stringResource(R.string.due_by, days.short(it, wallet.today())) }).filter { !it.isNullOrEmpty() }.joinToString(", ").replaceFirstChar(Char::uppercase),
                (if (one.gave) "+" else "${Money.MINUS}") + Money.amount(one.amount), Modifier.animateItem(), { entry = one }, state(one.shared, one.dueAsk != null))
        }
    }
    val close = { sheet = ""; doing.problem = null }
    if (balance != null && open) when (sheet) {
        "part" -> PaidBack(uid, name, balance.abs(), close)
        "all" -> Sure(stringResource(R.string.all_paid_back_ask), stringResource(R.string.all_paid_back_text, Money.egp(balance.abs()), name), stringResource(R.string.yes_all_paid), doing, close, stringResource(R.string.not_now)) {
            doing.go({ wallet.change("POST", "/api/persons/$uid/settle") }) { voice.say(res.getString(R.string.settled)); close() }
        }
    }
    if (sheet == "delete") Sure(stringResource(R.string.delete_name, name), stringResource(R.string.delete_person_text), stringResource(R.string.delete), doing, close) {
        doing.go({ wallet.change("DELETE", "/api/persons/$uid") }) { voice.say(res.getString(R.string.deleted)); close(); onBack() }
    }
    if (sheet == "disconnect") Sure(stringResource(R.string.disconnect_ask), stringResource(R.string.disconnect_text), stringResource(R.string.disconnect), doing, close, stringResource(R.string.not_now)) {
        doing.go({ wallet.change("DELETE", "/api/persons/$uid/connect") }) { voice.say(res.getString(R.string.disconnected)); close() }
    }
    if (person != null && sheet == "name") NameAndNumber(person, close)
    if (person != null && sheet == "face") FaceSheet(person, close)
    if (person != null && sheet == "connect") Connect(person, ask, close)
    dating?.let { one ->
        fun save(day: LocalDate?) = doing.go({ wallet.change("PUT", "/api/debt-transaction/${one.id}/due", body("due" to day?.toString().orEmpty())) }) { voice.say(res.getString(if (day == null) R.string.saved else R.string.reminded_that_morning)) }
        DaySheet(one.dueDate, { dating = null }, later = true, from = one.txnDate, onNone = if (one.dueDate == null) null else { { save(null) } }) { save(it) }
    }
    entry?.let { one ->
        // Only what is still open is paid back some day.
        val dated = able && balance != null && balance.signum() == (if (one.gave) 1 else -1)
        Recorded(stringResource(if (one.gave) R.string.you_gave_amount else R.string.you_got_amount, Money.egp(one.amount)), listOfNotNull(one.txnDate?.let(days::full), one.description.ifEmpty { null }).joinToString(". "), "/api/debt-transaction/${one.id}",
            stringResource(R.string.delete), stringResource(R.string.delete_entry), stringResource(R.string.delete_entry_text, name) + if (one.shared == "agreed") " " + stringResource(R.string.they_are_told) else "", stringResource(R.string.deleted), more = if (!dated) null else { {
                QuietButton(one.dueDate?.let { stringResource(R.string.change_that_day, days.short(it, wallet.today())) } ?: stringResource(R.string.day_to_pay_back), { entry = null; dating = one }, Modifier.fillMaxWidth(), Icons.clock, high = 54.dp)
                Gap(8)
            } }) { entry = null }
    }
}

/** A part of what is open was given back, whichever way it goes. */
@Composable
private fun PaidBack(uid: String, name: String, open: BigDecimal, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val sum = rememberSum(open, Accepts(min = BigDecimal("0.01"), max = open))
    val amount = sum.value.value
    val line = when {
        amount == null || amount.signum() <= 0 -> ""
        amount > open -> stringResource(R.string.no_more_than, Money.egp(open))
        amount.compareTo(open) == 0 -> stringResource(R.string.settles_it)
        else -> stringResource(R.string.left_after_this, Money.egp(open - amount))
    }
    val done = stringResource(R.string.payment_recorded)
    AmountSheet(stringResource(R.string.part_paid_back), stringResource(R.string.name_left, name, Money.amount(open)), sum, stringResource(R.string.record_payment), doing, onClose, line) { paid ->
        doing.go({ wallet.change("POST", "/api/persons/$uid/pay", body("amount" to paid)) }) { voice.say(done); onClose() }
    }
}

/** Money given to someone, or got from them. [uid]: who it is with, when that is known already. */
@Composable
fun AddDebt(uid: String, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val people = known<List<Person>>(Paths.PEOPLE).value.orEmpty()
    val entry = rememberEntry()
    var who by rememberSaveable { mutableStateOf(uid) }
    /** Someone who isn't in the list yet. */
    var new by rememberSaveable { mutableStateOf("") }
    var gave by rememberSaveable { mutableStateOf(true) }
    var naming by rememberSaveable { mutableStateOf(false) }
    /** The number of someone new, when it is known. */
    var phone by rememberSaveable { mutableStateOf("") }
    var due by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var dating by rememberSaveable { mutableStateOf(false) }
    val session by wallet.session.collectAsStateWithLifecycle()
    val go = LocalGo.current
    val person = people.find { it.uid == who }
    val name = person?.fullName ?: new
    val amount = entry.sum.value.value
    Adding(stringResource(R.string.money_with_someone), Place.AddDebt(), entry, onClose, name.isNotEmpty(), if (person?.user != null) stringResource(R.string.they_are_asked) else "", why = stringResource(R.string.what_is_it_for), said = { answer ->
        answer.json.amount("balance")?.let { balance -> voice.say(when (balance.signum()) {
            0 -> res.getString(R.string.saved_settled, name)
            1 -> res.getString(R.string.saved_owes_you, name, Money.egp(balance))
            else -> res.getString(R.string.saved_you_owe, name, Money.egp(balance.abs()))
        }) } ?: voice.say(res.getString(R.string.saved))
        // Whoever has this number has an account here, too: the two could keep the debt together.
        (answer.json["match"] as? JsonObject)?.word("username")?.let { other -> voice.say(res.getString(R.string.is_here_too, name), res.getString(R.string.ask_them), after = true) { go(Place.Person(answer.json.word("uid"), other)) } }
    }, add = { sum ->
        wallet.add(Waiting.DEBT, "POST", "/api/debt-transaction", body("uid" to who, "name" to name, "type" to if (gave) GAVE else GOT, "amount" to sum, "date" to entry.day.value, "description" to entry.note.value, "phone" to phone, "due" to due?.toString().orEmpty()),
            res.getString(R.string.entry_title, name, Money.egp(sum)), res.getString(if (gave) R.string.you_gave else R.string.you_got))
    }) {
        AddCard(name.ifEmpty { stringResource(R.string.who) }, Icons.debts, entry.sum.value, Modifier.padding(horizontal = 20.dp), known = name.isNotEmpty(), full = true) {
            val now = person?.balance ?: BigDecimal.ZERO
            val after = if (amount == null) now else if (gave) now + amount else now - amount
            Words(when {
                name.isEmpty() -> stringResource(R.string.pick_someone)
                amount != null && amount.signum() != 0 -> stringResource(R.string.then, owes(after)).replaceFirstChar(Char::uppercase)
                person == null -> stringResource(R.string.new_person)
                else -> owes(now).replaceFirstChar(Char::uppercase)
            }, 14, 600, shades.front.sub, line = 19)
            Row(Modifier.fillMaxWidth().padding(top = if (low) 5.dp else 8.dp, end = 8.dp, bottom = if (low) 7.dp else 12.dp), Arrangement.spacedBy(8.dp)) {
                Way(stringResource(R.string.i_gave), stringResource(R.string.they_owe_me), gave, Modifier.weight(1f)) { gave = true }
                Way(stringResource(R.string.i_got), stringResource(R.string.i_owe_them), !gave, Modifier.weight(1f)) { gave = false }
            }
        }
        Gap(if (low) 6 else fit(8, 12))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            item("new") { Square(if (person == null && new.isNotEmpty()) new.substringBefore(' ') else stringResource(R.string.someone_else), person == null && new.isNotEmpty(), { naming = true }) { color -> if (person == null && new.isNotEmpty()) Words(initials(new), 17, 800, color) else Sign(Icons.plus, 24, color) } }
            items(people.filter { !it.isArchived || it.uid == who }.bySize(), key = { it.uid }) { one -> Square(one.fullName.substringBefore(' ').ifEmpty { one.fullName }, one.uid == who, { who = one.uid; new = ""; phone = "" }, one.fullName) { color -> FaceOr(one.face, Modifier.fillMaxSize().padding(if (one.uid == who) 3.dp else 0.dp).clip(RoundedCornerShape(17.dp))) { Words(initials(one.fullName), 17, 800, color) } } }
        }
        Gap(fit(4, 8))
        if (session?.phone != null) QuietButton(due?.let { stringResource(R.string.due_by_big, days.short(it, wallet.today())) } ?: stringResource(R.string.day_to_pay_back), { dating = true }, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp), Icons.clock, high = if (low) 44.dp else 46.dp)
    }
    if (naming) Who(people, new, phone, session?.phone != null, { naming = false }) { picked, typed, number -> who = picked?.uid.orEmpty(); new = if (picked == null) typed else ""; phone = number; naming = false }
    if (dating) DaySheet(due, { dating = false }, later = true, from = entry.day.value, onNone = { due = null }) { due = it }
}

/** One of the two ways money goes, on the card. */
@Composable
private fun Way(name: String, means: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val look = shades.front
    Column(modifier.clip(RoundedCornerShape(13.dp)).background(if (on) look.ink else look.act).selectable(on, role = Role.RadioButton, onClick = onClick).heightIn(48.dp).padding(8.dp, 5.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Words(name, 15, 800, if (on) look.bg else look.ink, line = 20, lines = 1)
        if (!tiny) OneLine(means, 12, 8, 600, if (on) look.bg else look.sub)
    }
}

/** Whose name it is: someone in the list, also when they were archived, or someone new, whose [phone] number can go with it when the server is [able] to keep it. */
@Composable
private fun Who(people: List<Person>, start: String, phone: String, able: Boolean, onClose: () -> Unit, onPick: (Person?, String, String) -> Unit) = Sheet(onClose, stringResource(R.string.who)) {
    val text = rememberTextFieldState(start)
    val number = rememberTextFieldState(phone)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val contacts = rememberContact { name, picked -> text.edit { replace(0, length, name) }; number.edit { replace(0, length, picked) } }
    val typed = text.text.toString().trim()
    val there = people.find { sameName(it.fullName, typed) }
    fun done() { if (typed.isNotEmpty()) onPick(there, typed, number.text.toString().trim()) }
    Field(text, stringResource(R.string.name), Modifier.focusRequester(focus), KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), ::done, limit = 80)
    Gap(10)
    if (able && typed.isEmpty()) QuietButton(stringResource(R.string.from_contacts), contacts, Modifier.fillMaxWidth().padding(bottom = 10.dp), Icons.person)
    val like = people.filter { it == there || typed.isNotEmpty() && it.fullName.contains(typed, ignoreCase = true) }.bySize().take(6)
    if (like.isNotEmpty()) Choices("", like.map { it to it.fullName }, there) { onPick(it, it.fullName, "") }
    if (typed.isNotEmpty() && there == null) Words(stringResource(R.string.new_person), 14, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 12.dp), line = 20)
    if (able && typed.isNotEmpty() && there == null) { NumberField(number, stringResource(R.string.phone_optional), done = ::done); Gap(10) }
    MainButton(stringResource(R.string.done), ::done, enabled = typed.isNotEmpty())
}

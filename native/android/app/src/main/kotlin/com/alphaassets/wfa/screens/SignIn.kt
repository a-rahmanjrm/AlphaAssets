package com.alphaassets.wfa.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Address
import com.alphaassets.core.AddressProblem
import com.alphaassets.core.Block
import com.alphaassets.core.Failure
import com.alphaassets.core.Session
import com.alphaassets.core.Welcome
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Abreast
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Busy
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.type

private enum class Step { ADDRESS, SIGN_IN, SIGN_UP, FORGOT, RESET, PRIVACY, TERMS }

/** For names, codes and passwords: what is typed stays as it is typed. [lastTyped]: for the last field of a form. */
val asTyped = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Next)
val lastTyped = asTyped.copy(imeAction = ImeAction.Done)

/** Everything before someone is signed in: the server's address, signing in, a new account, a forgotten password. */
@Composable
fun SignedOut(session: Session?) {
    if (session != null) { Starting(session); return }
    val wallet = LocalWallet.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    var step by rememberSaveable { mutableStateOf(if (settings.server.isEmpty()) Step.ADDRESS else Step.SIGN_IN) }
    var server by rememberSaveable { mutableStateOf(settings.server) }
    var from by rememberSaveable { mutableStateOf(Step.SIGN_UP) }
    var done by rememberSaveable { mutableStateOf("") }
    val once by wallet.once.collectAsStateWithLifecycle()
    val name = rememberTextFieldState(settings.username)
    val phone = rememberTextFieldState()      // here, so it is still there after reading the terms
    fun read(what: Step) { from = step; step = what }
    BackHandler(step != Step.ADDRESS && step != Step.SIGN_IN) { step = when (step) { Step.PRIVACY, Step.TERMS -> from; Step.RESET -> Step.FORGOT; else -> Step.SIGN_IN } }
    val waits = stringResource(R.string.signup_waits)
    val saved = stringResource(R.string.password_saved)
    if (once.codes.isNotEmpty()) return SaveCodes(once.codes) { done = waits; step = Step.SIGN_IN }
    when (step) {
        Step.ADDRESS -> AskAddress(server, settings.emptied) { server = it; step = Step.SIGN_IN }
        Step.SIGN_IN -> Page(stringResource(R.string.sign_in), null, end = { LanguageButton() }) {
            Beside({ QuietButton(stringResource(R.string.change), { step = Step.ADDRESS }, fill = shades.up) }, Modifier.fillMaxWidth(), middle = true) { Words(server.substringAfter("://"), 15, 600, shades.sub, lines = 2) }
            Gap(14)
            if (done.isNotEmpty()) { Problem(done); Gap(14) } else if (settings.emptied) { Problem(stringResource(R.string.started_over)); Gap(14) }
            if (once.confirm.isNotEmpty()) { ConfirmNumber(once.confirm); Gap(14) }
            SignInForm(server, name) {
                Gap(20)
                QuietButton(stringResource(R.string.create_account), { done = ""; name.edit { replace(0, length, "") }; step = Step.SIGN_UP }, Modifier.fillMaxWidth())
                Gap(8)
                QuietButton(stringResource(R.string.forgot_password), { done = ""; step = Step.FORGOT }, Modifier.fillMaxWidth())
            }
            Gap(24)
        }
        Step.SIGN_UP -> SignUp(server, name, phone, { read(Step.PRIVACY) }, { read(Step.TERMS) }, { step = Step.SIGN_IN })
        Step.FORGOT -> Forgot(server, name, { step = Step.RESET }, { step = Step.SIGN_IN }) { done = saved; step = Step.SIGN_IN }
        Step.RESET -> Reset(server, { step = Step.FORGOT }) { name.edit { replace(0, length, it) }; done = saved; step = Step.SIGN_IN }
        Step.PRIVACY, Step.TERMS -> Reading(server, step == Step.PRIVACY) { step = from }
    }
}

/** The sign-in worked and the first answer didn't come: nothing is lost, it only has to be asked for again. */
@Composable
private fun Starting(session: Session) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(session.token) { doing.go({ wallet.start() }) }
    if (doing.busy) return Busy()
    Page(stringResource(R.string.almost_there), null) {
        Words(stringResource(R.string.signed_in_no_data), 16, 500, line = 23)
        Gap(14)
        Refusal(doing)
        Gap(18)
        MainButton(stringResource(R.string.try_again), { doing.go({ wallet.start() }) })
        Gap(8)
        QuietButton(stringResource(R.string.sign_out), { leaving = true }, Modifier.fillMaxWidth())
    }
    if (leaving) SignOutSheet { leaving = false }
}

@Composable
private fun AskAddress(before: String, emptied: Boolean, onFound: (String) -> Unit) {
    val wallet = LocalWallet.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val text = rememberTextFieldState(before)
    fun go() {
        val read = Address.read(text.text.toString())
        val address = read.address
        if (address == null) { doing.problem = from.getString(when (read.problem) { AddressProblem.EMPTY -> R.string.address_empty; AddressProblem.NEEDS_HTTPS -> R.string.address_https; else -> R.string.address_wrong }); return }
        doing.go({ try { wallet.welcome(address) } catch (_: Failure) { null } }) { if (it == null) doing.problem = from.getString(R.string.address_silent) else onFound(address) }
    }
    Page(stringResource(R.string.your_server), null, end = { LanguageButton() }) {
        if (emptied) { Problem(stringResource(R.string.started_over)); Gap(16) }
        Words(stringResource(R.string.address_text), 16, 500, line = 23)
        Gap(16)
        Field(text, stringResource(R.string.address), keyboard = lastTyped.copy(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), done = { go() }, hint = "https://money.example.com")
        Gap(12)
        Refusal(doing)
        Gap(12)
        MainButton(stringResource(R.string.go_on), ::go, busy = doing.busy)
    }
}

/** Name and password, then the code when this account uses two steps. [fixed]: the person whose sign-in ended. [more] stays away while the code is asked. */
@Composable
fun ColumnScope.SignInForm(server: String, name: TextFieldState, fixed: Boolean = false, more: @Composable ColumnScope.() -> Unit = {}) {
    val wallet = LocalWallet.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val password = remember { TextFieldState() }
    val code = remember { TextFieldState() }
    var second by remember { mutableStateOf(false) }
    var letters by remember { mutableStateOf(false) }
    /** Whose changes still wait on this phone, when someone else is about to sign in. */
    var asking by remember { mutableStateOf<String?>(null) }
    fun send() = doing.go({
        try { wallet.signIn(server, name.text.toString(), password.text.toString(), code.text.toString().takeIf { second }); null } catch (e: Failure.Refused) { if (e.code == Failure.TWO_STEP) e else throw e }
    }) { asked -> if (asked != null) { if (second) doing.problem = asked.sentence(from); second = true } }
    fun go() {
        val owner = wallet.session.value?.user?.username
        if (owner != null && !owner.equals(name.text.toString().trim(), ignoreCase = true) && wallet.waiting.value.isNotEmpty()) asking = owner else send()
    }
    if (!second) {
        Field(name, stringResource(R.string.username), keyboard = asTyped, fills = ContentType.Username, limit = 60)
        Gap(10)
        Field(password, stringResource(R.string.password), keyboard = lastTyped, done = { go() }, secret = true, fills = ContentType.Password)
    } else {
        Words(stringResource(R.string.code_title), 20, 800, tight = -2f, modifier = Modifier.semantics { heading() })
        Words(stringResource(if (letters) R.string.code_recovery else R.string.code_text), 15, 500, shades.sub, line = 22)
        Gap(12)
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Field(code, stringResource(if (letters) R.string.recovery_code else R.string.code), Modifier.focusRequester(focus), keyboard = lastTyped.copy(keyboardType = if (letters) KeyboardType.Ascii else KeyboardType.Number), done = { go() }, limit = 40)
    }
    Gap(12)
    Refusal(doing)
    Gap(12)
    MainButton(stringResource(R.string.sign_in), ::go, busy = doing.busy, enabled = if (second) code.text.isNotBlank() else name.text.isNotBlank() && password.text.isNotEmpty())
    if (second) {
        Gap(12)
        QuietButton(stringResource(if (letters) R.string.use_app_code else R.string.use_recovery_code), { letters = !letters; code.edit { replace(0, length, "") } }, Modifier.fillMaxWidth())
        Gap(8)
        QuietButton(stringResource(R.string.start_again), { second = false; doing.problem = null; code.edit { replace(0, length, "") } }, Modifier.fillMaxWidth())
    }
    asking?.let { owner ->
        Sheet({ asking = null }, stringResource(R.string.changes_wait_title), stringResource(R.string.changes_wait_other, owner)) {
            MainButton(stringResource(R.string.keep_them_for, owner), { asking = null; send() })
            Gap(8)
            QuietButton(stringResource(R.string.remove_them), { asking = null; doing.go({ wallet.waiting.value.forEach { wallet.remove(it) } }) { send() } }, Modifier.fillMaxWidth())
        }
    }
    val waiting by wallet.waiting.collectAsStateWithLifecycle()
    if (fixed && !second && waiting.isNotEmpty()) { Gap(8); Words(stringResource(R.string.waiting_is_safe), 14, 500, shades.sub, line = 20) }
    if (!second) more()
}

/** The sign-in ended: on another device, by a new password, or after a month without use. What the phone has stays. */
@Composable
fun SignInAgain(session: Session) {
    val name = rememberTextFieldState(session.user?.username.orEmpty())
    var leaving by remember { mutableStateOf(false) }
    Page(stringResource(R.string.sign_in_again), null) {
        Words(stringResource(R.string.sign_in_again_text), 16, 500, line = 23)
        Gap(16)
        SignInForm(session.server, name, fixed = true)
        Gap(16)
        QuietButton(stringResource(R.string.sign_out), { leaving = true }, Modifier.fillMaxWidth())
    }
    if (leaving) SignOutSheet { leaving = false }
}

/** A new password, twice. Null while they differ. */
@Composable
fun newPassword(first: TextFieldState, second: TextFieldState, rules: String, done: () -> Unit) {
    Field(first, stringResource(R.string.new_password), keyboard = asTyped, secret = true, fills = ContentType.NewPassword)
    if (rules.isNotEmpty()) Words(rules, 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), line = 20) else Gap(10)
    Field(second, stringResource(R.string.password_twice), keyboard = lastTyped, done = done, secret = true, fills = ContentType.NewPassword)
}

@Composable
private fun SignUp(server: String, name: TextFieldState, phone: TextFieldState, onPrivacy: () -> Unit, onTerms: () -> Unit, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val about = welcome(server)
    val (first, second) = remember { TextFieldState() to TextFieldState() }
    var agreed by rememberSaveable { mutableStateOf(false) }
    fun go() {
        val terms = about?.termsVersion ?: return
        if (!agreed) { doing.problem = from.getString(R.string.agree_first); return }
        if (first.text.toString() != second.text.toString()) { doing.problem = from.getString(R.string.passwords_differ); return }
        doing.go({ wallet.signUp(server, name.text.toString(), first.text.toString(), terms, phone.text.toString()) })
    }
    Page(stringResource(R.string.create_account), onBack) {
        Words(stringResource(R.string.signup_text), 16, 500, line = 23)
        Gap(16)
        Field(name, stringResource(R.string.username), keyboard = asTyped, fills = ContentType.NewUsername, limit = 60)
        Words(about?.usernameRules.orEmpty(), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), line = 20)
        NumberField(phone, mine = true, last = false)
        Words(stringResource(R.string.phone_text), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), line = 20)
        newPassword(first, second, about?.passwordRules.orEmpty(), ::go)
        Gap(14)
        Agree(agreed, { agreed = it }, onPrivacy, onTerms)
        Gap(14)
        Refusal(doing)
        Gap(12)
        MainButton(stringResource(R.string.create_account), ::go, busy = doing.busy, enabled = about != null && name.text.isNotBlank() && phone.text.isNotBlank() && first.text.isNotEmpty())
        Gap(24)
    }
}

/** What the server says about itself: its rules and its texts. Null until it answered. [quiet]: the page can do without them, and says itself what needs the server. */
@Composable
fun welcome(server: String, quiet: Boolean = false): Welcome? {
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    var about by remember(server) { mutableStateOf<Welcome?>(null) }
    val doing = rememberDoing()
    if (quiet) LaunchedEffect(server, online) { if (about == null) try { about = wallet.welcome(server) } catch (_: Failure) { /* once more when there is a connection */ } }
    else LaunchedEffect(server) { doing.go({ wallet.welcome(server) }) { about = it } }
    return about
}

@Composable
private fun Agree(agreed: Boolean, onAgree: (Boolean) -> Unit, onPrivacy: () -> Unit, onTerms: () -> Unit) {
    Abreast {
        QuietButton(stringResource(R.string.read_privacy), onPrivacy)
        QuietButton(stringResource(R.string.read_terms), onTerms)
    }
    Gap(6)
    Row(Modifier.fillMaxWidth().heightIn(56.dp).clip(RoundedCornerShape(14.dp)).toggleable(agreed, role = Role.Checkbox, onValueChange = onAgree).padding(4.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(if (agreed) shades.accent else shades.panel).then(if (agreed) Modifier else Modifier.border(2.dp, shades.edge, RoundedCornerShape(8.dp))), Alignment.Center) {
            if (agreed) Sign(Icons.check, 18, shades.onAccent)
        }
        Words(stringResource(R.string.i_accept), 15, 600, line = 21)
    }
}

@Composable
private fun Forgot(server: String, name: TextFieldState, onLink: () -> Unit, onBack: () -> Unit, onDone: () -> Unit) {
    val wallet = LocalWallet.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val about = welcome(server)
    val code = rememberTextFieldState()
    val (first, second) = remember { TextFieldState() to TextFieldState() }
    fun go() {
        if (first.text.toString() != second.text.toString()) { doing.problem = from.getString(R.string.passwords_differ); return }
        doing.go({ wallet.forgot(server, name.text.toString(), code.text.toString(), first.text.toString()) }) { onDone() }
    }
    Page(stringResource(R.string.forgot_password), onBack) {
        Words(stringResource(R.string.forgot_text), 16, 500, line = 23)
        Gap(16)
        Field(name, stringResource(R.string.username), keyboard = asTyped, fills = ContentType.Username, limit = 60)
        Gap(10)
        Field(code, stringResource(R.string.recovery_code), keyboard = asTyped, limit = 60)
        Gap(10)
        newPassword(first, second, about?.passwordRules.orEmpty(), ::go)
        Gap(12)
        Words(stringResource(R.string.signs_out_all), 14, 500, shades.sub, line = 20)
        Gap(12)
        Refusal(doing)
        Gap(12)
        MainButton(stringResource(R.string.save_password), ::go, busy = doing.busy, enabled = name.text.isNotBlank() && code.text.isNotBlank() && first.text.isNotEmpty())
        Gap(20)
        val contact = about?.contact.orEmpty()
        Words(if (contact.isEmpty()) stringResource(R.string.no_codes) else stringResource(R.string.no_codes_contact, contact), 14, 500, shades.sub, line = 20)
        Gap(8)
        QuietButton(stringResource(R.string.have_link), onLink, Modifier.fillMaxWidth())
        Gap(24)
    }
}

@Composable
private fun Reset(server: String, onBack: () -> Unit, onDone: (String) -> Unit) {
    val wallet = LocalWallet.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val about = welcome(server)
    val link = rememberTextFieldState()
    var whose by rememberSaveable { mutableStateOf("") }
    val (first, second) = remember { TextFieldState() to TextFieldState() }
    fun look() = doing.go({ wallet.reset(server, link.text.toString()) }) { whose = it }
    fun go() {
        if (first.text.toString() != second.text.toString()) { doing.problem = from.getString(R.string.passwords_differ); return }
        doing.go({ wallet.reset(server, link.text.toString(), first.text.toString()) }) { onDone(it) }
    }
    Page(stringResource(R.string.set_password), onBack) {
        if (whose.isEmpty()) {
            Words(stringResource(R.string.link_text), 16, 500, line = 23)
            Gap(16)
            Field(link, stringResource(R.string.reset_link), keyboard = lastTyped.copy(keyboardType = KeyboardType.Uri), done = { look() }, limit = 500)
        } else {
            Words(stringResource(R.string.for_account, whose), 16, 500, line = 23)
            Gap(16)
            newPassword(first, second, about?.passwordRules.orEmpty(), ::go)
            Gap(12)
            Words(stringResource(R.string.signs_out_all), 14, 500, shades.sub, line = 20)
        }
        Gap(12)
        Refusal(doing)
        Gap(12)
        if (whose.isEmpty()) MainButton(stringResource(R.string.go_on), ::look, busy = doing.busy, enabled = link.text.isNotBlank())
        else MainButton(stringResource(R.string.save_password), ::go, busy = doing.busy, enabled = first.text.isNotEmpty())
        Gap(24)
    }
}

/** The recovery codes. The server shows them this once, so nothing else is on the screen until they are saved. [replace]: there were others before. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun SaveCodes(codes: List<String>, replace: Boolean = false, onSaved: () -> Unit = {}) = Page(stringResource(R.string.codes_title), null) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    BackHandler { }                                              // leaving by accident would lose them
    Words(stringResource(R.string.codes_new) + if (replace) " " + stringResource(R.string.codes_replace) else "", 16, 500, line = 23)
    Gap(16)
    Panel(Modifier.fillMaxWidth()) {
        SelectionContainer { FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Arrangement.spacedBy(8.dp)) { codes.forEach { Words(it, 18, 700, tight = 3f) } } }
    }
    Gap(10)
    CopyButton(R.string.copy, Modifier.fillMaxWidth()) { codes.joinToString("\n") }
    Gap(18)
    MainButton(stringResource(R.string.saved_my_codes), { onSaved(); doing.go({ wallet.codesSaved() }) })
    Gap(24)
}

/** The privacy policy or the terms, in the server's own words. */
@Composable
fun Reading(server: String, privacy: Boolean, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val about = welcome(server)
    Page(stringResource(if (privacy) R.string.privacy else R.string.terms), onBack) {
        if (about == null) { Words(stringResource(R.string.loading), 16, 500, shades.sub); return@Page }
        (if (privacy) about.privacy else about.terms).forEach { Paragraph(it) }
        Gap(24)
    }
}

@Composable
private fun Paragraph(block: Block) = CompositionLocalProvider(LocalLayoutDirection provides if (block.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
    val text = buildAnnotatedString { block.parts.forEach { p -> if (p.bold) withStyle(SpanStyle(fontWeight = FontWeight(800), fontFamily = type(16, 800).fontFamily)) { append(p.text) } else append(p.text) } }
    val style = if (block.kind == "heading") type(19, 800, 26, -1f) else type(16, 500, 25)
    Row(Modifier.fillMaxWidth().padding(top = if (block.kind == "heading") 20.dp else 8.dp, start = if (block.kind == "item") 6.dp else 0.dp).then(if (block.kind == "heading") Modifier.semantics { heading() } else Modifier), Arrangement.spacedBy(10.dp)) {
        if (block.kind == "item") Text("–", color = shades.sub, style = style)
        Text(text, Modifier.weight(1f), color = shades.ink, style = style)
    }
}

/** New texts: they are read and accepted before the app goes on. */
@Composable
fun NewTerms(session: Session) {
    val wallet = LocalWallet.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val about = welcome(session.server)
    var agreed by rememberSaveable { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf("") }
    var leaving by remember { mutableStateOf(false) }
    if (reading.isNotEmpty()) return Reading(session.server, reading == "privacy") { reading = "" }
    Page(stringResource(R.string.terms_title), null) {
        Words(stringResource(R.string.terms_text), 16, 500, line = 23)
        Gap(18)
        Agree(agreed, { agreed = it }, { reading = "privacy" }, { reading = "terms" })
        Gap(14)
        Refusal(doing)
        Gap(12)
        MainButton(stringResource(R.string.go_on), { if (agreed) doing.go({ wallet.agree(about!!.termsVersion) }) else doing.problem = from.getString(R.string.agree_first) }, busy = doing.busy, enabled = about != null)
        Gap(20)
        Words(stringResource(R.string.terms_no), 14, 500, shades.sub, line = 20)
        Gap(8)
        QuietButton(stringResource(R.string.sign_out), { leaving = true }, Modifier.fillMaxWidth())
    }
    if (leaving) SignOutSheet { leaving = false }
}

/** This server asks for two steps on this account, and it has only one yet. */
@Composable
fun TwoStepNeeded() {
    var leaving by remember { mutableStateOf(false) }
    Page(stringResource(R.string.two_step), null) {
        Words(stringResource(R.string.two_step_must), 16, 500, line = 23)
        Gap(16)
        TwoStepSetup()
        Gap(12)
        QuietButton(stringResource(R.string.sign_out), { leaving = true }, Modifier.fillMaxWidth())
        Gap(24)
    }
    if (leaving) SignOutSheet { leaving = false }
}

/** Password, then the key for an authenticator app, then the 6 numbers it shows. The recovery codes come after it, see [SaveCodes]. */
@Composable
fun ColumnScope.TwoStepSetup() {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    val from = LocalResources.current
    val doing = rememberDoing()
    val password = remember { TextFieldState() }
    val code = remember { TextFieldState() }
    val ready by wallet.once.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    DisposableEffect(activity) { onDispose { if (activity?.isChangingConfigurations != true) wallet.shownOnce() } }
    if (ready.key.isEmpty()) {
        fun go() = doing.go({ wallet.twoStepStart(password.text.toString()) })
        Words(stringResource(R.string.two_step_text), 15, 500, shades.sub, line = 22)
        Gap(14)
        Field(password, stringResource(R.string.your_password), keyboard = lastTyped, done = { go() }, secret = true, fills = ContentType.Password)
        Gap(12)
        Refusal(doing)
        Gap(12)
        MainButton(stringResource(R.string.set_up), ::go, busy = doing.busy, enabled = password.text.isNotEmpty())
        return
    }
    fun go() = doing.go({ wallet.twoStepConfirm(code.text.toString()) })
    Words(stringResource(R.string.two_step_one), 16, 700, line = 23)
    Gap(10)
    QuietButton(stringResource(R.string.open_authenticator), {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, ready.link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) { doing.problem = from.getString(R.string.no_authenticator) }
    }, Modifier.fillMaxWidth(), Icons.shield)
    Gap(8)
    Panel(Modifier.fillMaxWidth()) { SelectionContainer { Words(ready.key, 17, 700, tight = 3f, line = 25) } }
    Gap(8)
    CopyButton(R.string.copy_key, Modifier.fillMaxWidth()) { ready.key.replace(" ", "") }
    Gap(20)
    Words(stringResource(R.string.two_step_two), 16, 700, line = 23)
    Gap(10)
    Field(code, stringResource(R.string.code), keyboard = lastTyped.copy(keyboardType = KeyboardType.Number), done = { go() }, limit = 10)
    Gap(12)
    Refusal(doing)
    Gap(12)
    MainButton(stringResource(R.string.turn_on), ::go, busy = doing.busy, enabled = code.text.isNotBlank())
}

/** Offered once, after the first sign-in. */
@Composable
fun LockOffer(unlock: ((Boolean) -> Unit) -> Unit) {
    val wallet = LocalWallet.current
    val lock = LocalLock.current
    val doing = rememberDoing()
    Page(stringResource(R.string.lock_offer), null) {
        Words(stringResource(R.string.lock_offer_text), 16, 500, line = 23)
        Gap(14)
        Refusal(doing)
        Gap(8)
        MainButton(stringResource(R.string.turn_on), { unlock { if (it) { lock.open(); doing.go({ wallet.set { s -> s.copy(lock = true, lockAsked = true) } }) } } })
        Gap(8)
        QuietButton(stringResource(R.string.not_now), { doing.go({ wallet.set { it.copy(lockAsked = true) } }) }, Modifier.fillMaxWidth())
    }
}

/** Signing out, with a word about the changes that didn't reach the server yet. [everywhere]: on the person's other devices too, which only the server can do. */
@Composable
fun SignOutSheet(everywhere: Boolean = false, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val waiting by wallet.waiting.collectAsStateWithLifecycle()
    val link by wallet.bank.link.collectAsStateWithLifecycle()
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val can = online || !everywhere
    fun go(keep: Boolean) = doing.go({ if (everywhere) wallet.signOutEverywhere(keep) else wallet.signOut(keep) })
    val text = stringResource(if (everywhere) R.string.out_everywhere_text else R.string.sign_out_text)
    Sheet(onClose, stringResource(if (everywhere) R.string.out_everywhere_ask else R.string.sign_out_title), if (waiting.isEmpty()) text else pluralStringResource(R.plurals.sign_out_waiting, waiting.size, waiting.size)) {
        if (everywhere && waiting.isNotEmpty()) Words(text, 15, 500, shades.sub, Modifier.padding(bottom = 14.dp), line = 21)
        if (link?.ended == false) Words(stringResource(R.string.sign_out_messages), 15, 500, shades.sub, Modifier.padding(bottom = 14.dp), line = 21)
        Refusal(doing, Modifier.padding(bottom = 10.dp))
        if (!can) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        if (waiting.isEmpty()) MainButton(stringResource(R.string.sign_out), { go(false) }, enabled = can, busy = doing.busy)
        else {
            MainButton(stringResource(R.string.sign_out_keep), { go(true) }, enabled = can, busy = doing.busy)
            Gap(8)
            QuietButton(stringResource(R.string.sign_out_remove), { go(false) }, Modifier.fillMaxWidth(), enabled = can)
        }
        Gap(8)
        QuietButton(stringResource(R.string.stay), onClose, Modifier.fillMaxWidth())
    }
}

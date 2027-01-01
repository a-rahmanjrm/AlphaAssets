package com.alphaassets.core

import java.io.IOException
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The same promises against the real server code. Runs only with the practice server's address:
 * SANDBOX=http://127.0.0.1:5099 ./gradlew :core:test --tests '*PracticeServerTest*'
 */
class PracticeServerTest {
    private val address = System.getenv("SANDBOX").orEmpty()
    private enum class Cut { NONE, BEFORE, AFTER }
    @Volatile private var cut = Cut.NONE
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        if (cut == Cut.BEFORE) throw IOException("cut before it was sent")
        val answer = chain.proceed(chain.request())
        if (cut == Cut.AFTER) { answer.close(); throw IOException("the answer was lost") }
        answer
    }.build()

    /** A new phone. */
    private suspend fun phone(phone: Inbox = Inbox.None, now: () -> Long = System::currentTimeMillis, tell: (News) -> Unit = {}) =
        Wallet(MemoryKeep(), Client(http), CoroutineScope(SupervisorJob() + Dispatchers.Default), Dispatchers.Default, "Test phone", phone, tell, now).also { it.load() }

    private suspend fun nour(phone: Inbox = Inbox.None, now: () -> Long = System::currentTimeMillis, tell: (News) -> Unit = {}): Wallet {
        val w = phone(phone, now, tell)
        w.signIn(address, "nour", "sandbox-pass-9")
        if (w.session.value!!.database == null) w.choose(w.session.value!!.databases[0])
        return w
    }

    private suspend inline fun <reified T> Wallet.now(path: String): T { val page = page<T>(path); assertTrue("${page.shown.value.failure}", page.refresh()); return page.shown.value.value!! }

    @Test fun `every way of losing the connection leaves exactly one entry`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        for (way in Cut.entries) {
            val shop = "Kiosk ${UUID.randomUUID().toString().take(8)}"
            cut = way
            w.add(Waiting.SPENDING, "POST", "/api/spending", body("source" to "cash", "amount" to BigDecimal("12.50"), "day" to w.today(), "category" to "Groceries", "merchant" to shop), shop)
            cut = Cut.NONE
            w.send(atOnce = true); w.send(atOnce = true)
            val found = w.now<Spending>("/api/spending").items.filter { it.label == shop }
            assertEquals("$way", listOf("12.50"), found.map { Money.amount(it.amount) })
        }
        assertTrue(w.waiting.value.isEmpty())
    }

    /** The page opens with what the phone kept, which is from before the last count. It has to end with what the server has, from the first count on. */
    @Test fun `every count of the cash is there when the page is opened again`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val path = "/api/dashboard/cash"
        fun read(from: JsonObject?) = mapOf("200" to (from?.get("200")?.jsonPrimitive?.int ?: 0))
        suspend fun open(): Int {
            val page = w.page<JsonObject>(path)
            val kept = read(page.shown.value.value)
            val first = recount(mapOf("200" to 0), emptyMap(), kept)
            assertTrue(page.refresh())
            return recount(first, kept, read(page.shown.value.value)).getValue("200")
        }
        open()
        for (count in listOf(10, 20, 30)) { w.change("POST", path, body("denominations" to mapOf("200" to count))); assertEquals(count, open()) }
        w.change("POST", Paths.CASH_ADD, body("denominations" to mapOf("200" to 3), "note" to ""))
        assertEquals("cash that was received isn't counted away", 33, open())
    }

    @Test fun `a card purchase takes its amount off once and has its category`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val before = w.now<Dashboard>("/api/dashboard").cards.first { it.name == "Gold Card" }
        val shop = "Diner ${UUID.randomUUID().toString().take(8)}"
        val amount = BigDecimal((13_000..90_000).random()).movePointLeft(2)          // not one the server already knows from a bank message
        cut = Cut.AFTER
        w.add(Waiting.SPENDING, "POST", "/api/cc/transaction", body("card_id" to before.id, "amount" to amount, "type" to "Debit", "description" to shop, "date" to w.today()), shop, category = "Eating Out & Fun")
        cut = Cut.NONE
        w.send(atOnce = true)
        val after = w.now<Dashboard>("/api/dashboard").cards.first { it.id == before.id }
        assertEquals(0, (before.available - after.available).compareTo(amount))
        assertEquals("Eating Out & Fun", w.now<Spending>("/api/spending").items.single { it.label == shop }.category)
    }

    @Test fun `a ticked bill stays ticked, however often it is sent`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val bill = w.now<Budget>("/api/budget").items.first { it.description == "Netflix" }
        suspend fun tick(to: Boolean) = w.add(Waiting.BILL, "POST", "/api/budget/${bill.id}/check", body("to" to to), "Netflix")
        cut = Cut.AFTER; tick(true); cut = Cut.NONE; tick(true)
        w.send(atOnce = true)
        assertTrue(w.now<Budget>("/api/budget").items.first { it.id == bill.id }.isChecked)
        tick(false)
        assertTrue(!w.now<Budget>("/api/budget").items.first { it.id == bill.id }.isChecked)
    }

    @Test fun `the server asks when it may already have it`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val spending = w.now<Spending>("/api/spending")
        val known = spending.items.first { item -> item.source == "sms" && spending.banks.any { it.id == item.accountId } }
        val fields = arrayOf("source" to "bank", "account_id" to known.accountId, "amount" to known.amount, "day" to known.day, "category" to "Other")
        val asked = w.add(Waiting.SPENDING, "POST", "/api/spending", body(*fields), "Other") as Added.NeedsYou
        assertNotNull(asked.change.same)
        assertTrue(asked.change.same!!.label.isNotEmpty())
        w.remove(asked.change)
    }

    @Test fun `every way of losing the connection leaves each bank message there once`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val told = CopyOnWriteArrayList<News>()
        val phone = Phone()
        val w = nour(phone) { told += it }
        w.bank.connect()
        val bank = w.bank.link.value!!.senders.first()
        val shop = "KIOSK ${UUID.randomUUID().toString().take(8).uppercase()}"
        val day = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yy 'at' HH:mm"))
        // Close to what the card has: the server keeps a message waiting whose limit is far from it.
        val limit = w.now<Dashboard>("/api/dashboard").cards.first { it.name == "Gold Card" }.available.toInt() - 10
        suspend fun comes(text: String) = w.bank.received(listOf(phone.gets(text, System.currentTimeMillis(), bank)))
        for (way in Cut.entries) {
            cut = way
            comes("Your credit card ending with#1111 was charged for EGP ${way.ordinal + 1}.25 at $shop on $day. Card available limit is EGP $limit.00.")
            assertEquals("$way", if (way == Cut.NONE) 0 else 1, w.bank.texts.value.size)
            cut = Cut.NONE
            assertTrue(w.bank.send(atOnce = true))
        }
        comes("Your OTP is 482913 for EGP 99.00 at $shop")
        assertEquals("nothing was missed", 0, w.bank.search())
        val there = w.now<BankMessages>("/api/bank-sms").let { it.applied + it.pending + it.ignored }.filter { shop in it.rawText }
        assertEquals(listOf("1.25", "2.25", "3.25"), there.map { Money.amount(it.amount!!) }.sorted())
        assertEquals(listOf("1.25", "2.25", "3.25"), w.now<Spending>("/api/spending").items.filter { shop in it.label.uppercase() }.map { Money.amount(it.amount) }.sorted())
        assertTrue("the server's own sentence", told.filterIsInstance<News.Recorded>().first().sentence.let { "1.25" in it && !it.startsWith("WFA") })

        val other = nour(Phone())
        other.bank.connect()
        comes("Your credit card ending with#1111 was charged for EGP 4.25 at $shop on $day. Card available limit is EGP $limit.00.")
        assertTrue("another phone took over, and the message waits", w.bank.link.value!!.ended && told.last() is News.Ended && w.bank.texts.value.size == 1)
        w.bank.disconnect()
        assertTrue(w.now<Senders>("/api/bank-sms/senders").phoneLinked)
        other.signOut(keepWaiting = false)
        assertFalse(w.now<Senders>("/api/bank-sms/senders").phoneLinked)
    }

    @Test fun `a whole pay day, undone and done again`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        suspend fun life() = w.now<Life>(Paths.LIFE)
        suspend fun home() = w.now<Dashboard>(Paths.DASHBOARD)
        suspend fun budget() = w.now<Budget>(Paths.BUDGET)
        suspend fun undo() { while (true) w.change("POST", "/api/paycheck/${life().undoRunId ?: return}/undo") }
        life().runs.filter { it.status == Run.PENDING }.forEach { w.change("POST", "/api/paycheck/${it.id}/skip") }
        undo()
        budget().items.first { !it.isChecked }.let { w.change("POST", "/api/budget/${it.id}/check", body("to" to true)) }
        val bank = home().banks.first { it.isPrimary }.id
        val (backup, given) = life().position.backup to budget().donation.target
        for (time in 1..2) {
            val due = w.ask(Paths.readiness(bank)).read<Readiness>()
            assertTrue("an undone paycheck doesn't count", due.cycle.first && !due.recordedToday && due.rows.isNotEmpty())
            suspend fun pay(said: Checked) = w.change("POST", "/api/dashboard/payroll", body("mode" to "paycheck", "account_id" to bank, "paycheck_amount" to BigDecimal("38000"),
                "balance_after" to BigDecimal("99125.40"), "description" to "Salary", "precheck" to said.body(due.rows)))
            val refused = runCatching { pay(Checked()) }.exceptionOrNull() as Failure.Refused
            assertEquals("the rows the app shows as open are the ones the server wants", due.rows.filter { !Checked().done(it) }.map { it.key }, (refused.answer["blockers"] as JsonArray).map { it.jsonPrimitive.content })

            val said = due.rows.filter { !Checked().done(it) }.fold(Checked()) { so, row -> if (row.typed) so.type(row, row.amount) else so.tick(row, true) }
            val answer = pay(said).json
            val run = answer.getValue("run_id").jsonPrimitive.int
            val split = Answers.decodeFromJsonElement(Split.serializer(), answer.getValue("split"))
            assertEquals("the preview is the same", split.expenses, w.ask(Paths.split(BigDecimal("38000"))).read<Split>().expenses)
            assertEquals(Run.PENDING, life().runs.first { it.id == run }.status)
            w.change("POST", "/api/paycheck/apply", body("run_id" to run, "amount" to BigDecimal("38000")))

            val after = life()
            assertEquals(run to Run.APPLIED, after.undoRunId to after.runs[0].status)
            assertEquals(0, after.position.backup.compareTo(backup + split.toBackup))
            assertEquals(0, home().banks.first { it.id == bank }.balance.compareTo(BigDecimal("99125.40") - split.life))
            assertTrue("a new month: every item is unpaid again", budget().items.none { it.isChecked })
            assertEquals("the donation month has this paycheck's share, and what was left", 0, budget().donation.target.compareTo(split.donation + due.rows.first { it.key == Check.DONATION }.amount))
            assertTrue("one paycheck a day", w.ask(Paths.readiness(bank)).read<Readiness>().recordedToday)
            if (time == 1) {
                undo()
                assertEquals(0, life().position.backup.compareTo(backup)); assertEquals(0, budget().donation.target.compareTo(given))
                assertEquals(Run.UNDONE, life().runs.first { it.id == run }.status)
            }
        }
    }

    @Test fun `every kind of loan means the same to the server`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        for ((kind, methods) in Loan.METHODS) for (method in methods) for (late in listOf(false, true)) {
            val terms = LoanTerms(kind, method, BigDecimal("60000"), BigDecimal("18"), BigDecimal("9000"), 12, BigDecimal("5000"), w.today(), 10, late = late, counts = kind !in Loan.CARRIED)
            val loan = w.question("${Paths.LOANS}/preview", terms.body("Test", "", "", adding = true)).read<Offer>().loan
            assertEquals(kind to method, loan.kind to loan.method)
            assertEquals("$kind $method: the notice about interest", loan.riba, terms.riba)
            assertEquals("$kind $method: counted in Free to spend", loan.inDisc, terms.counts)
        }
    }

    @Test fun `a loan is paid once though the answer was lost, and can be undone, settled and deleted`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val name = "Loan ${UUID.randomUUID().toString().take(8)}"
        suspend fun bank() = w.now<Dashboard>(Paths.DASHBOARD).banks.first { it.isPrimary }
        suspend fun loan() = w.now<Loans>(Paths.LOANS).summary.loans.first { it.name == name }
        suspend fun undo(answer: Reply) = w.change("DELETE", "${Paths.LOANS}/payments/${answer.json.getValue("payment_id").jsonPrimitive.int}")
        w.change("POST", Paths.LOANS, LoanTerms(principal = BigDecimal("12000"), rate = BigDecimal("12"), months = 12, start = w.today().minusMonths(2), dueDay = 10, bank = bank().id).body(name, "", "", adding = true))
        val (new, there) = loan() to bank().balance
        assertTrue("this month is due", new.due.signum() > 0)
        val pay = body("kind" to Loan.DUE, "amount" to new.due, "day" to w.today(), "account_id" to new.accountId, "lower_bank" to true)
        cut = Cut.AFTER
        assertTrue(runCatching { w.change("POST", "${Paths.loan(new.id)}/pay", pay) }.isFailure)
        cut = Cut.NONE
        val answer = w.change("POST", "${Paths.loan(new.id)}/pay", pay)
        assertEquals("one payment", listOf(Loan.DUE), w.ask(Paths.loan(new.id)).read<LoanDetail>().history.map { it.kind })
        assertEquals("off the bank once", 0, bank().balance.compareTo(there - new.due))
        assertTrue(loan().paidThisMonth && loan().owed < new.owed)
        undo(answer)
        assertEquals(0, bank().balance.compareTo(there)); assertEquals(0, loan().owed.compareTo(new.owed))

        val close = arrayOf("figure" to BigDecimal("11500"), "fee" to BigDecimal("50"))
        val offer = w.question("${Paths.loan(new.id)}/settle", body(*close, "preview" to true)).read<Settlement>()
        assertEquals(0, offer.total.compareTo(BigDecimal("11550")))
        assertTrue("asking changes nothing", loan().open)
        val settled = w.change("POST", "${Paths.loan(new.id)}/settle", body(*close, "day" to w.today()))
        assertFalse(loan().open)
        undo(settled)
        assertTrue(loan().open)
        w.change("DELETE", Paths.loan(new.id))
        assertTrue(w.now<Loans>(Paths.LOANS).summary.loans.none { it.name == name })
        assertEquals("deleting moves no money", 0, bank().balance.compareTo(there))
    }

    @Test fun `the wedding plan changes one thing at a time`() = runBlocking<Unit> {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val name = "Lamp ${UUID.randomUUID().toString().take(8)}"
        suspend fun plan() = w.now<Marriage>(Paths.MARRIAGE)
        suspend fun lamp() = plan().purchases.first { it.name == name }
        w.change("POST", "${Paths.MARRIAGE}/plan", body("enabled" to true))
        val before = plan()
        w.change("POST", "${Paths.MARRIAGE}/settings", body("monthly_saving" to BigDecimal("4321")))
        val after = plan()
        assertEquals(0, after.settings.monthlySaving.compareTo(BigDecimal("4321")))
        assertEquals("the rest stays", before.settings.copy(monthlySaving = after.settings.monthlySaving), after.settings)

        w.change("POST", "${Paths.MARRIAGE}/purchases", body("name" to name, "category" to "Furniture", "room" to "", "estimate" to BigDecimal("700"), "planned_month" to ""))
        assertTrue(plan().unscheduled.any { it.name == name })
        val month = after.months[1].month!!
        val path = "${Paths.MARRIAGE}/purchases/${lamp().id}"
        w.change("PUT", path, body("planned_month" to month))
        assertEquals("only its month", Triple(month, "700.00", "Furniture"), lamp().let { Triple(it.plannedMonth, Money.amount(it.estimate), it.category) })
        w.change("POST", "$path/purchase", body("actual" to BigDecimal("650")))
        assertEquals(true to "650.00", lamp().let { it.bought to Money.amount(it.cost) })
        assertEquals(0, plan().summary.spent.compareTo(before.summary.spent + BigDecimal("650")))
        w.change("POST", "$path/unpurchase")
        assertEquals(false to "700.00", lamp().let { it.bought to Money.amount(it.cost) })
        w.change("DELETE", path)
        assertTrue(plan().purchases.none { it.name == name })

        suspend fun then() = plan().months.first { it.month == month }.let { it.savedCustom to Money.amount(it.saved) }
        w.change("PUT", "${Paths.MARRIAGE}/savings/$month", body("amount" to BigDecimal("100")))
        assertEquals(true to "100.00", then())
        w.change("PUT", "${Paths.MARRIAGE}/savings/$month", body("amount" to null))
        assertEquals(false to "4,321.00", then())
        w.change("POST", "${Paths.MARRIAGE}/settings", body("monthly_saving" to before.settings.monthlySaving))
        w.change("POST", "${Paths.MARRIAGE}/plan", body("enabled" to (before.purchases.isNotEmpty())))
    }

    private suspend fun refused(what: suspend () -> Unit) = try { what(); null } catch (e: Failure) { e }

    @Test fun `an account from its sign-up to its end, with a shared database`() = runBlocking<Unit> {
        assumeTrue(address.isNotEmpty())
        val owner = nour()
        val name = "guest" + UUID.randomUUID().toString().take(8)
        val guest = phone()
        guest.signUp(address, name, "first-pass-77", guest.welcome(address).termsVersion, "010" + (10_000_000..99_999_999).random())
        assertEquals(8, guest.once.value.codes.size)
        assertEquals("This account isn't active yet", refused { guest.signIn(address, name, "first-pass-77") }?.message)

        suspend fun account() = owner.now<List<ServerUser>>(Paths.USERS).find { it.username == name }
        owner.lookForVisitors()
        assertEquals(true to true, account()!!.let { it.waits to it.canManage })
        assertTrue(owner.visitors.value.people > 0)
        val path = "${Paths.USERS}/${account()!!.id}"
        owner.change("POST", "$path/approve")
        owner.change("PUT", "$path/limit", body("max_workspaces" to 5))
        assertEquals(5 to false, account()!!.let { it.limit to it.waits })

        guest.signIn(address, name, "first-pass-77")
        val steps = guest.now<FirstSteps>(Paths.SETUP)
        assertEquals("their first database is there and empty", listOf("bank", "cash", "payday", "bills"), steps.steps.filter { !it.done }.map { it.key })
        assertTrue(steps.show)

        owner.newDatabase("Trip $name")
        val trip = owner.session.value!!.database!!
        val there = "${Paths.DATABASES}/${trip.id}"
        suspend fun shared() = owner.now<List<SharedDatabase>>(Paths.DATABASES).first { it.id == trip.id }
        owner.change("POST", "$there/members", body("username" to name))
        assertEquals(listOf(name), shared().invites.map { it.inviteeName })
        guest.lookForVisitors()
        val invite = guest.visitors.value.invites.single()
        assertEquals("nour" to trip.name, invite.fromName to invite.workspaceName)
        guest.answer(invite, yes = true)
        assertEquals(listOf(name) to 0, shared().let { d -> d.members.filter { !it.owner }.map { it.username } to d.invites.size })
        owner.changeDatabases("PUT", there, body("name" to "Tour $name"))
        guest.start()
        assertEquals("Tour $name", guest.session.value!!.databases.first { it.id == trip.id }.name)
        guest.changeDatabases("DELETE", "$there/members/${guest.session.value!!.user!!.id}")
        assertTrue(guest.session.value!!.databases.none { it.id == trip.id })
        owner.changeDatabases("DELETE", there)
        assertTrue(owner.session.value!!.databases.none { it.id == trip.id })

        val other = phone()
        other.signIn(address, name, "first-pass-77")
        guest.changePassword("first-pass-77", "second-pass-88")
        assertTrue("this phone stays", guest.start())
        assertTrue("the others don't", refused { other.start() } is Failure.SignedOut)
        owner.resetLink(account()!!, "sandbox-pass-9")
        assertEquals("whose it is", name, guest.reset(address, owner.once.value.reset))
        guest.reset(address, owner.once.value.reset, "third-pass-99")
        assertTrue(refused { guest.start() } is Failure.SignedOut)
        assertEquals(Gate.SIGN_IN_AGAIN, guest.gate.value)
        guest.signIn(address, name, "third-pass-99")
        other.signIn(address, name, "third-pass-99")
        assertEquals(2, guest.now<List<Device>>(Paths.DEVICES).size)
        other.signOutEverywhere(keepWaiting = false)
        assertTrue(refused { guest.start() } is Failure.SignedOut)

        guest.signIn(address, name, "third-pass-99")
        owner.change("POST", "$path/role", body("role" to "admin", "password" to "sandbox-pass-9"))
        guest.start()
        assertEquals("an admin sees everyone, and can't touch the owner", true to false, guest.session.value!!.user!!.runs to guest.now<List<ServerUser>>(Paths.USERS).first { it.username == "nour" }.canManage)
        owner.change("POST", "$path/suspend")
        assertTrue(refused { guest.start() } is Failure.SignedOut)
        owner.change("POST", "$path/restore")
        guest.signIn(address, name, "third-pass-99")
        assertEquals("That password is not right", refused { guest.deleteAccount("not-the-password") }?.message)
        guest.deleteAccount("third-pass-99")
        assertEquals(null, guest.session.value)
        assertEquals(null, account())
        assertEquals("$name deleted their account", owner.now<List<UserAction>>(Paths.USER_LOG).first().let { "${it.actor} ${it.action}" })
    }

    @Test fun `a debt that two people keep together`() = runBlocking<Unit> {
        assumeTrue(address.isNotEmpty())
        val owner = nour()
        val name = "friend" + UUID.randomUUID().toString().take(8)
        val number = "010" + (10_000_000..99_999_999).random()
        val friend = phone()
        friend.signUp(address, name, "first-pass-77", friend.welcome(address).termsVersion, number)
        assertTrue("the owner shows their number, so the code can be sent", friend.once.value.confirm.startsWith("https://wa.me/"))
        friend.codesSaved()
        val waiting = owner.now<List<ServerUser>>(Paths.USERS).first { it.username == name }
        assertTrue(waiting.phoneCode!! in friend.once.value.confirm)
        owner.change("POST", "${Paths.USERS}/${waiting.id}/approve", body("phone_confirmed" to true))
        friend.signIn(address, name, "first-pass-77")
        assertTrue(friend.once.value.confirm.isEmpty() && friend.session.value!!.phone!!.confirmed)
        if (friend.session.value!!.databases.isEmpty()) friend.newDatabase("Mine") else friend.choose(friend.session.value!!.databases[0])

        val day = owner.today().plusDays(20)
        val reply = (owner.add(Waiting.DEBT, "POST", "/api/debt-transaction", body("uid" to "", "name" to "Friend $name", "type" to GAVE, "amount" to BigDecimal("150.50"), "date" to owner.today(), "description" to "Books", "phone" to number, "due" to day.toString()), "x") as Added.Sent).reply.json
        val uid = (reply["uid"] as JsonPrimitive).content
        assertEquals(name, ((reply["match"] as JsonObject)["username"] as JsonPrimitive).content)
        assertEquals(name to null, owner.find(number) to owner.find("nobody.like.this"))
        owner.change("POST", "/api/persons/$uid/connect", body("who" to name))
        assertEquals("150.50" to "0.00", owner.now<PersonHistory>(Paths.person(uid)).person.shared!!.let { Money.amount(it.waiting) to Money.amount(it.agreed) })

        val ask = friend.now<Questions>(Paths.ASKS).asks.single()
        assertEquals(listOf(true, true, null, "150.50"), listOf(ask.new, ask.first, ask.workspace, Money.amount(ask.amount)))
        friend.change("POST", "${Paths.ASKS}/${ask.id}", body("yes" to true, "uid" to "", "have" to false, "amount" to null))
        val theirs = friend.now<List<Person>>(Paths.PEOPLE).single()
        assertEquals("they owe it now" to day, Pair("they owe it now".takeIf { theirs.balance == BigDecimal("150.50").negate() || theirs.balance.compareTo(BigDecimal("-150.50")) == 0 }, theirs.nextDue!!.day))
        assertEquals("150.50" to "0.00", owner.now<PersonHistory>(Paths.person(uid)).person.shared!!.let { Money.amount(it.agreed) to Money.amount(it.waiting) })
        assertTrue(friend.now<Questions>(Paths.ASKS).asks.isEmpty())
        friend.deleteAccount("first-pass-77")
        assertNull("nobody is there to keep it with", owner.now<PersonHistory>(Paths.person(uid)).person.shared)
        owner.change("DELETE", "/api/persons/$uid")
    }

    @Test fun `two steps, from the key to the recovery codes`() = runBlocking<Unit> {
        assumeTrue(address.isNotEmpty())
        val owner = nour()
        val name = "twostep" + UUID.randomUUID().toString().take(8)
        val w = phone()
        w.signUp(address, name, "first-pass-77", w.welcome(address).termsVersion, "010" + (10_000_000..99_999_999).random())
        w.codesSaved()
        val path = "${Paths.USERS}/${owner.now<List<ServerUser>>(Paths.USERS).first { it.username == name }.id}"
        owner.change("POST", "$path/approve")
        w.signIn(address, name, "first-pass-77")
        assertEquals("That password is not right", refused { w.twoStepStart("not-the-password") }?.message)
        w.twoStepStart("first-pass-77")
        val key = w.once.value.key
        assertTrue(w.once.value.link.startsWith("otpauth://totp/"))
        w.twoStepConfirm(sixNumbers(key))
        assertEquals("the key is gone, the codes are there", "" to 8, w.once.value.let { it.key to it.codes.size })
        val codes = w.once.value.codes
        w.codesSaved()
        assertEquals(true to 8, w.session.value!!.let { it.twoStep.on to it.codesLeft })

        val other = phone()
        assertEquals(Failure.TWO_STEP, (refused { other.signIn(address, name, "first-pass-77") } as Failure.Refused).code)
        other.signIn(address, name, "first-pass-77", codes[0])
        assertEquals("each works once", 7, other.session.value!!.codesLeft)
        other.newCodes("first-pass-77")
        assertTrue(other.once.value.codes.size == 8 && other.once.value.codes.none { it in codes })
        val fresh = other.once.value.codes
        other.codesSaved()
        other.twoStepOff("first-pass-77", fresh[0])
        assertFalse(other.session.value!!.twoStep.on)
        owner.change("DELETE", path, body("password" to "sandbox-pass-9"))
        assertTrue("deleted by the owner", refused { w.start() } is Failure.SignedOut)
    }

    /** What an authenticator app shows for this key now. */
    private fun sixNumbers(key: String): String {
        val bits = key.filter { it != ' ' }.map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(it).toString(2).padStart(5, '0') }.joinToString("")
        val secret = bits.chunked(8).filter { it.length == 8 }.map { it.toInt(2).toByte() }.toByteArray()
        val hash = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret, "HmacSHA1")) }.doFinal(ByteBuffer.allocate(8).putLong(System.currentTimeMillis() / 30_000).array())
        val at = hash.last().toInt() and 15
        return "%06d".format((ByteBuffer.wrap(hash, at, 4).int and Int.MAX_VALUE) % 1_000_000)
    }

    @Test fun `the bills of the day and new alerts, each told once`() = runBlocking<Unit> {
        assumeTrue(address.isNotEmpty())
        val told = CopyOnWriteArrayList<News>()
        fun heard() = told.toList().also { told.clear() }
        val ten = LocalDateTime.now().toLocalDate().atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val w = nour(now = { ten }) { told += it }
        assumeTrue("The practice paycheck comes today. Late in a month it opens the next one, where a bill of this day is due a month later: start the server with --payday", w.now<Budget>(Paths.BUDGET).installmentPeriod == YearMonth.from(w.today()))
        val name = "Water " + UUID.randomUUID().toString().take(8)
        w.reminders.bills(true); w.reminders.morning(); w.reminders.alerts(true); w.reminders.look(); heard()
        w.reminders.bills(true)
        w.change("POST", Paths.BUDGET, body("category" to "Utility Bills", "description" to name, "amount" to BigDecimal("75.5"), "billing_day" to w.today().dayOfMonth))
        val item = w.now<Budget>(Paths.BUDGET).items.first { it.description == name }
        w.reminders.morning()
        val bill = heard().filterIsInstance<News.Today>().single().also { assertEquals(w.session.value!!.database!!.id, it.database) }.bills.single { it.name == name }
        assertEquals(listOf(Due.BUDGET, item.id, BigDecimal("75.5"), w.today()), listOf(bill.kind, bill.id, bill.amount.stripTrailingZeros(), bill.due))
        w.reminders.morning(); assertEquals(emptyList<News.Today>(), heard().filterIsInstance<News.Today>())
        w.reminders.paid(w.session.value!!.database!!.id, item.id, name, "")!!.join()
        assertTrue(w.now<Budget>(Paths.BUDGET).items.first { it.id == item.id }.isChecked)
        assertFalse(bill.key in heard().filterIsInstance<News.Left>().last { it.bills != null }.bills!!)

        val limit = w.change("POST", "${Paths.ALERTS}/limits", body("kind" to "savings_below", "target" to "", "period" to "", "amount" to BigDecimal("7654321"), "warn_at" to 80)).json.getValue("id").jsonPrimitive.int
        w.reminders.look()
        val alert = heard().filterIsInstance<News.Warning>().single().alerts.single()
        assertEquals("Savings is below EGP 7,654,321", alert.title)
        w.reminders.look(); assertEquals(emptyList<News.Warning>(), heard().filterIsInstance<News.Warning>())
        w.change("POST", "${Paths.ALERTS}/${alert.id}/read")
        w.reminders.look(); assertFalse(alert.id in heard().filterIsInstance<News.Left>().last { it.alerts != null }.alerts!!)
        w.change("DELETE", "${Paths.ALERTS}/limits/$limit"); w.change("DELETE", "${Paths.BUDGET}/${item.id}")
    }

    @Test fun `colors, the copy and a wrong password`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        w.choose(Look("own", listOf(Tone.of("#7A3E9D"), Tone.of("#FFC04F"), Tone.of("#101018"))))
        assertEquals("own", nour().settings.value.look!!.set)
        w.choose(Look("blue"))
        assertEquals("blue", nour().settings.value.look!!.set)
        assertTrue(w.copyAll(listOf("/api/dashboard", "/api/reports?kind=month")))
        assertEquals("PK", w.copy()!!.decodeToString(0, 2))
        val wrong = runCatching { w.signIn(address, "nour", "not-the-password") }.exceptionOrNull() as Failure.Refused
        assertEquals(401 to "Wrong username or password", wrong.status to wrong.message)
        val code = runCatching { w.signIn(address, "lina", "sandbox-pass-9") }.exceptionOrNull() as Failure.Refused
        assertEquals(Failure.TWO_STEP, code.code)
        assertEquals("a failed try signs nobody out", "nour", w.session.value!!.user!!.username)
        assertEquals("AlphaAssets", w.welcome(address).app)
    }
}

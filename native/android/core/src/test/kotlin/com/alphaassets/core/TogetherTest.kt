package com.alphaassets.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Debts two people keep together. The answers are the practice server's own, see tools/record_samples.py. */
class TogetherTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()

    @Test fun `what waits for an answer`() {
        val (lent, paid) = read<Questions>("nour-asks").asks
        assertEquals(listOf("sami", "2,000.00", "Concert tickets", "They say they gave you EGP 2,000, so you owe it to them."), listOf(lent.from, Money.amount(lent.amount), lent.description, lent.text))
        assertTrue(lent.new && !lent.elsewhere && !lent.hasRow && !lent.ownAmount && !lent.first)
        assertEquals(Question.Whose("SAE", "Sami Example", sure = true), lent.person)
        assertEquals("They say they paid you back EGP 400.", paid.text)
        assertTrue(Reply("""{"asks": [{"id": 1, "ask": "new", "from": "mona", "text": "x", "amount": 5, "person": null, "workspace": {"id": 2, "name": "Shop", "open": false}, "first": true}]}""", null, null).read<Questions>().asks.single().let { it.elsewhere && it.first && it.person == null })
    }

    @Test fun `what the two agree on, and what became of each entry`() {
        val history = read<PersonHistory>("nour-person-shared")
        val shared = history.person.shared!!
        assertEquals(listOf("sami", "1,500.00", "220.00", "0.00"), listOf(shared.username, Money.amount(shared.agreed), Money.amount(shared.waiting), Money.amount(shared.rest)))
        assertEquals(listOf("waiting" to false, "agreed" to true), history.transactions.map { it.shared to (it.dueDate != null) })
        assertTrue(history.transactions.all { it.dueAsk == null })
        val sami = read<List<Person>>("nour-persons-shared").single { it.user != null }
        assertEquals(Linked("sami", 1) to "+20 10 0000 0002", sami.user to sami.phoneShown)
        assertTrue(sami.nextDue!!.let { it.owedToMe && it.day!! > LocalDate.of(2026, 12, 1) && Money.amount(it.amount) == "1,500.00" })
    }

    @Test fun `a server from before there were numbers`() {
        assertNull("nothing about numbers is asked or shown", read<Start>("nour-start").phone)
        assertTrue(read<List<Person>>("nour-persons").all { it.phone.isEmpty() && it.user == null && it.nextDue == null })
        assertNull(read<PersonHistory>("nour-person").person.shared)
        assertTrue(read<List<ServerUser>>("nour-users").all { it.phone == null && !it.phoneConfirmed })
    }

    @Test fun `numbers, the person's own and those to confirm`() {
        assertEquals(MyPhone("+20 10 0000 0001", confirmed = true, shown = true), read<Start>("nour-start-number").phone)
        val new = read<List<ServerUser>>("nour-users-number").single { it.waits }
        assertEquals("+20 10 0000 0005", new.phone)
        assertTrue(!new.phoneConfirmed && new.phoneCode!!.length == 6)
        assertFalse(read<List<ServerUser>>("nour-users-number").any { it.phoneConfirmed && it.phoneCode != null })
    }

    @Test fun `a link that opens WhatsApp`() {
        assertEquals("https://wa.me/201000000002?text=Hello%2C%20EGP%201%2C720.00%20%26%20more%3F", whatsapp("+20 10 0000 0002", "Hello, EGP 1,720.00 & more?"))
        assertEquals("https://wa.me/201000000002?text=%D8%A3%D9%87%D9%84%D9%8B%D8%A7", whatsapp("+201000000002", "أهلًا"))
    }
}

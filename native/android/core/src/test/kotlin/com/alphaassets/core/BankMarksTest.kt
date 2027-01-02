package com.alphaassets.core

import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of banks that the server and the web page read too. */
class BankMarksTest {
    private val list = OnPhone.decodeFromString<BankList>(File("../../../static/shared/banks.json").readText())
    private fun codes(typed: String, land: (String) -> String = { it }) = list.groups(typed, land).values.flatten().map { it.code }

    @Test fun `found in what is written, as the server and the web page do`() {
        val cases = OnPhone.parseToJsonElement(File("../../../tests/bank_names.json").readText()).jsonObject["cases"] as JsonArray
        assertTrue(cases.size > 30)
        for (case in cases) { val (text, currency, code) = case.jsonArray.map { it.jsonPrimitive.content }; assertEquals("$text ($currency)", code, list.find(text, currency)) }
    }

    @Test fun `Egypt first, then the Gulf, then the rest`() {
        val all = list.groups("", { it })
        assertEquals(listOf("EG", "AE", "SA", "QA", "KW", "BH", "OM", BankList.REGION, BankList.WORLD), all.keys.toList())
        assertEquals(139, all.values.sumOf { it.size }); assertEquals("nbe", all.getValue("EG")[0].code)
        assertEquals(list.banks.map { it.code }, all.values.flatten().map { it.code })
    }

    @Test fun `looked for in both alphabets, and by country`() {
        assertEquals(listOf("saib", "saib_sa"), codes("SAIB"))
        assertEquals(listOf("alrajhi"), codes("الراجحى")); assertEquals(listOf("credit_agricole_eg", "credit_agricole"), codes("crédit agricole"))
        assertEquals(setOf("nbk", "kfh", "boubyan"), codes("kuwait") { if (it == "KW") "Kuwait" else it }.toSet().intersect(setOf("nbk", "kfh", "boubyan", "cib")))
        assertTrue(codes("no such bank").isEmpty())
        assertTrue(list.groups("vodafone", { it }, { it.type != "wallet" }).isEmpty())
    }

    @Test fun `what is shown`() {
        assertEquals("nbe", list.shown("nbe", "CIB", "", "EGP", "hdb"))
        assertEquals("", list.shown(BankList.NONE, "CIB", "", "EGP", "hdb"))
        assertEquals("cib", list.shown("", "CIB", "", "EGP", "hdb"))
        assertEquals("a name nobody knows isn't the account's bank", "", list.shown("", "My uncle's shop", "", "EGP", "hdb"))
        assertEquals("hdb", list.shown("", " ", "3 years", "EGP", "hdb"))
        assertEquals("qnb", list.shown("", "", "QNB 3 years", "EGP", "hdb"))
        assertNull(list[""]); assertNull(list[BankList.NONE]); assertEquals("NBK", list["nbk"]?.short)
    }

    @Test fun `a bank written later takes the place of the one picked`() {
        val pick = BankPick("nbe", "My savings")
        assertEquals("nbe", pick.now("My savings ", list)); assertEquals("its own words don't change it", "nbe", pick.now("My savings 2027", list))
        assertEquals("", pick.now("CIB", list)); assertEquals("nbe", pick.now("CIB", null))
        assertEquals("", BankPick(BankList.NONE, "My uncle").now("QNB", list)); assertEquals("", BankPick().now("QNB", list))
    }
}

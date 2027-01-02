package com.kilombino.kilowallet.app

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 1.8.13 (Android's CoinLabelsTest): coin labels, kept as JSON in the settings and exchanged as BIP-329. */
class CoinLabelsTest {
    private val a = "a".repeat(64) + ":0"
    private val b = "b".repeat(64) + ":12"

    private class MemPrefs : Prefs {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
    }

    @AfterTest fun clear() { CoinLabels.attach(MemPrefs()) }

    @Test fun keptAndReadBack() {
        val m = mapOf(a to "from the exchange", b to "salary")
        assertEquals(m, CoinLabels.decode(CoinLabels.encode(m)))
        // bad keys or empty labels never come back
        assertEquals(mapOf(a to "x"), CoinLabels.decode("""{"$a":"x","nope":"y","$b":""}"""))
        assertEquals(emptyMap(), CoinLabels.decode("not json"))
        assertEquals(emptyMap(), CoinLabels.decode(null))
    }

    @Test fun oneShortLine() {
        assertEquals("two words", CoinLabels.clean("  two \n  words "))
        assertEquals(CoinLabels.MAX, CoinLabels.clean("x".repeat(500)).length)
        assertTrue(CoinLabels.isOutpoint(a)); assertFalse(CoinLabels.isOutpoint("abc:1")); assertFalse(CoinLabels.isOutpoint("a".repeat(64)))
    }

    @Test fun bip329OutAndIn() {
        val text = CoinLabels.toBip329(mapOf(b to "salary", a to "from the exchange"))
        val lines = text.trimEnd().lines()
        assertEquals(2, lines.size)
        // sorted by ref, one JSON object per line, type "output", in the BIP's key order
        assertEquals("""{"type":"output","ref":"$a","label":"from the exchange"}""", lines[0])
        assertEquals(mapOf(a to "from the exchange", b to "salary"), CoinLabels.fromBip329(text))
        assertEquals("", CoinLabels.toBip329(emptyMap()))
        // quotes and backslashes stay JSON
        assertEquals(mapOf(a to "say \"hi\" \\ ok"), CoinLabels.fromBip329(CoinLabels.toBip329(mapOf(a to "say \"hi\" \\ ok"))))
    }

    @Test fun bip329FromOtherWallets() {
        // Sparrow and others write tx, addr, xpub… records too, and may write refs in capitals:
        // only outputs are coins here; lines that aren't JSON are skipped.
        val file = """
            {"type":"tx","ref":"${"c".repeat(64)}","label":"rent"}
            {"type":"addr","ref":"bc1qexample","label":"cold"}
            {"type":"output","ref":"${"D".repeat(64)}:3","label":"  change  ","spendable":true}
            not json at all
            {"type":"output","ref":"bad","label":"x"}
            {"type":"output","ref":"$a","label":""}
        """.trimIndent()
        assertEquals(mapOf("d".repeat(64) + ":3" to "change"), CoinLabels.fromBip329(file))
    }

    @Test fun inTheSettingsAndTheBackup() {
        val p = MemPrefs()
        CoinLabels.attach(p)
        CoinLabels.set(a, "  salary\n")
        assertEquals("salary", CoinLabels.get(a))
        assertEquals(mapOf(a to "salary"), CoinLabels.decode(p.get(CoinLabels.KEY)))
        assertEquals(1, CoinLabels.importBip329("""{"type":"output","ref":"$b","label":"gift"}"""))
        assertEquals(mapOf(a to "salary", b to "gift"), CoinLabels.all.value)
        CoinLabels.set(a, " ")
        assertNull(CoinLabels.get(a))
        // a restore: the file's labels take their place; read back by a new start
        CoinLabels.replaceAll(mapOf(a to "back", "bad" to "x"))
        CoinLabels.attach(p)
        assertEquals(mapOf(a to "back"), CoinLabels.all.value)
        CoinLabels.replaceAll(emptyMap())
        assertNull(p.get(CoinLabels.KEY))
    }
}

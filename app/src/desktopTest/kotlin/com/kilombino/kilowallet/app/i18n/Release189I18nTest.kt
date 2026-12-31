package com.kilombino.kilowallet.app.i18n

import com.kilombino.kilowallet.core.kilojoin.RoundView
import com.kilombino.kilowallet.core.wallet.MovementTags
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 1.8.9: the pools' new texts and the movement chips, in every language the app has. */
class Release189I18nTest {
    private val dir = File("src/commonMain/composeResources/files/i18n")
    private val codes = I18n.LANGUAGES.map { it.first }.filter { it != I18n.EN }

    @BeforeTest fun tables() {
        I18n.loader = { l -> File(dir, "$l.json").takeIf { it.exists() }?.readText() }
        runBlocking { codes.forEach { I18n.ensure(it) } }
    }

    @AfterTest fun english() { I18n.lang.value = I18n.EN }

    @Test fun spanish() {
        I18n.lang.value = I18n.ES
        assertEquals("2/5 · mín. 3 personas", I18n.tr(RoundView.peopleLine(2, 5, 3)))
        assertEquals("2/5 · mín. 3", I18n.tr(RoundView.peopleShort(2, 5, 3)))
        assertEquals("Enviado · esperando confirmación", I18n.tr(RoundView.AWAITING))
        assertEquals("Hecho · Confirmado · 1 conf.", I18n.tr(RoundView.confirmedLabel(1)))
        assertEquals("Hecho · Confirmado", I18n.tr(RoundView.confirmedLabel(6)))
        assertEquals("MINERÍA", I18n.tr(MovementTags.MINING))
        assertEquals("PROPIO", I18n.tr(MovementTags.SELF))
        assertEquals("EXTERNO", I18n.tr(MovementTags.EXTERNAL))
        assertEquals("POOL", I18n.tr(MovementTags.POOL))
    }

    @Test fun everyLanguageHasThem() {
        for (l in codes) {
            val o = Json.parseToJsonElement(File(dir, "$l.json").readText()).jsonObject
            listOf("awaiting confirmation", "Done", "{0} conf", "min {0} people", "min {0}", "MINING", "SELF", "EXTERNAL", "POOL")
                .forEach { k -> assertTrue(o.containsKey(k), "$l lacks \"$k\"") }
            I18n.lang.value = l
            // Translated, and the numbers kept.
            val people = I18n.tr(RoundView.peopleLine(2, 5, 3))
            assertTrue(people.startsWith("2/5 · ") && "3" in people && people != RoundView.peopleLine(2, 5, 3), "$l: $people")
            val done = I18n.tr(RoundView.confirmedLabel(1))
            assertTrue("1" in done && done != RoundView.confirmedLabel(1), "$l: $done")
            assertTrue(I18n.tr(RoundView.AWAITING) != RoundView.AWAITING, l)
        }
    }

    @Test fun chipsNeverSayAWordIosNeverShows() {
        val banned = Regex("spam|coin ?join|poolcoin|mix|mezcl|xbt", RegexOption.IGNORE_CASE)
        for (l in listOf(I18n.EN) + codes) {
            I18n.lang.value = l
            listOf(MovementTags.HOT, MovementTags.WATCH, MovementTags.JAM, MovementTags.SELF, MovementTags.EXTERNAL,
                MovementTags.LIGHTNING, MovementTags.ARK, MovementTags.POOL, MovementTags.MINING, MovementTags.JB,
                RoundView.AWAITING, RoundView.confirmedLabel(2), RoundView.peopleLine(2, 5, 3))
                .map { I18n.tr(it) }.forEach { assertTrue(!banned.containsMatchIn(it), "$l: $it") }
        }
    }
}

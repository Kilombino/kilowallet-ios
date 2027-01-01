package com.kilombino.kilowallet.app.i18n

import com.kilombino.kilowallet.core.wallet.MovementTags
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 1.8.12 (Kilombino TG 20335): the movement chips' words in every language. */
class Release1812I18nTest {
    private val dir = File("src/commonMain/composeResources/files/i18n")
    private val codes = I18n.LANGUAGES.map { it.first }.filter { it != I18n.EN }
    private val tags = listOf(MovementTags.HOT, MovementTags.WATCH, MovementTags.JAM, MovementTags.SELF, MovementTags.EXTERNAL,
        MovementTags.LIGHTNING, MovementTags.ARK, MovementTags.POOL, MovementTags.MINING, MovementTags.JB)

    @BeforeTest fun tables() {
        I18n.loader = { l -> File(dir, "$l.json").takeIf { it.exists() }?.readText() }
        runBlocking { codes.forEach { I18n.ensure(it) } }
    }

    @AfterTest fun english() { I18n.lang.value = I18n.EN }

    @Test fun joinBlaketIsANameAndTheOthersKeepTheirTranslations() {
        I18n.lang.value = I18n.ES
        assertEquals("MINERÍA", I18n.tr(MovementTags.label(MovementTags.MINING)))
        assertEquals("PROPIO", I18n.tr(MovementTags.label(MovementTags.SELF)))
        assertEquals("EXTERNO", I18n.tr(MovementTags.label(MovementTags.EXTERNAL)))
        assertEquals("POOL", I18n.tr(MovementTags.label(MovementTags.POOL)))
        for (l in listOf(I18n.EN) + codes) {
            I18n.lang.value = l
            assertEquals("JOINBLAKET", I18n.tr(MovementTags.label(MovementTags.JB)), l)
        }
    }

    /** Each chip is one line (no wrapping inside it): short enough in every language for a 360 dp screen. */
    @Test fun everyChipIsShortInEveryLanguage() {
        val banned = Regex("spam|coin ?join|poolcoin|mix|mezcl|xbt", RegexOption.IGNORE_CASE)
        for (l in listOf(I18n.EN) + codes) {
            I18n.lang.value = l
            for (t in tags) {
                val w = I18n.tr(MovementTags.label(t))
                assertTrue(w.length <= 14 && '\n' !in w, "$l: $w")
                assertTrue(!banned.containsMatchIn(w), "$l: $w")
            }
        }
    }
}

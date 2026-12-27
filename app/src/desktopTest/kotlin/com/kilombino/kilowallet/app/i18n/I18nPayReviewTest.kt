package com.kilombino.kilowallet.app.i18n

import com.kilombino.kilowallet.core.ln.PayReview
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** As Android 1.8.2: the PAY refusals in every language. */
class I18nPayReviewTest {
    private val dir = File("src/commonMain/composeResources/files/i18n")

    @Test fun everyRefusalIsTranslated() {
        I18n.loader = { l -> File(dir, "$l.json").takeIf { it.exists() }?.readText() }
        val codes = I18n.LANGUAGES.map { it.first }.filter { it != I18n.EN }
        runBlocking { codes.forEach { I18n.ensure(it) } }
        for (l in codes) {
            I18n.lang.value = l
            PayReview.MESSAGES.forEach { k -> assertTrue(I18n.tr(k) != k, "$l leaves \"$k\" in English") }
        }
        I18n.lang.value = I18n.ES
        assertEquals("No pagado: la factura ha caducado. Pide una nueva.", I18n.tr(PayReview.EXPIRED))
    }
}

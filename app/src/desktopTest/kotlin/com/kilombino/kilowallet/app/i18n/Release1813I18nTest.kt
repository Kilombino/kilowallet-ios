package com.kilombino.kilowallet.app.i18n

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** 1.8.13 (Android's texts1813): coin labels, sign / verify, keysend, the bridge and the moves between wallets. */
class Release1813I18nTest {
    private val dir = File("src/commonMain/composeResources/files/i18n")

    @BeforeTest fun tables() {
        I18n.loader = { l -> File(dir, "$l.json").takeIf { it.exists() }?.readText() }
        runBlocking { I18n.ensure(I18n.ES); I18n.ensure(I18n.ZH) }
    }

    @AfterTest fun english() { I18n.lang.value = I18n.EN }

    @Test fun spanishAndChinese() {
        I18n.lang.value = I18n.ES
        assertEquals("Etiquetas de monedas (3)", I18n.tr("Coin labels (3)"))
        assertEquals("Importadas: 2 etiquetas.", I18n.tr("Imported: 2 labels."))
        assertEquals("🏷 AÑADIR ETIQUETA", I18n.tr("🏷 ADD LABEL"))
        assertEquals("Válida: firmada por Kilombino (02ab).", I18n.tr("Valid: signed by Kilombino (02ab)."))
        assertEquals("Keysend (sin factura)", I18n.tr("Keysend (no invoice)"))
        assertEquals("21,000 sats en SHA-256 · 21,500 sats pagados", I18n.tr("21,000 sats on SHA-256 · 21,500 sats paid"))
        assertEquals("Bitcoin · 150,000 sats · comisión 209 sats · 1 conf.", I18n.tr("Bitcoin · 150,000 sats · fee 209 sats · 1 conf"))
        I18n.lang.value = I18n.ZH
        assertEquals("币标签（3）", I18n.tr("Coin labels (3)"))
    }
}

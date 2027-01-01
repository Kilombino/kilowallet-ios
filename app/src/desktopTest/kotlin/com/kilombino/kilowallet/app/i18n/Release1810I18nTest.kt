package com.kilombino.kilowallet.app.i18n

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 1.8.10 (Android's channelConfirmation1810Texts): the open-channel and resize confirmations, and the Lightning lists' lines. */
class Release1810I18nTest {
    private val dir = File("src/commonMain/composeResources/files/i18n")
    private val codes = I18n.LANGUAGES.map { it.first }.filter { it != I18n.EN }
    private val keys = listOf("Open this channel?", "Peer", "Coins used", "chosen by the node (about {0}: {1} sats)",
        "{0} sats back to the node as one coin (the coins consolidate)", "Mining fee", "about {0} sats", "Visibility",
        "Private: not announced, nobody routes payments through it", "Leaves the node's on-chain wallet: {0} sats",
        "Take this out of the channel?", "Add this to the channel?", "Out", "In", "{0} sats to the node's on-chain coins",
        "{0} sats from the node's on-chain coins", "{0} sats to {1}", "Channel after", "unchanged", "Leaves the channel: {0} sats",
        "now {0} sats", "left {0}")

    @BeforeTest fun tables() {
        I18n.loader = { l -> File(dir, "$l.json").takeIf { it.exists() }?.readText() }
        runBlocking { codes.forEach { I18n.ensure(it) } }
    }

    @AfterTest fun english() { I18n.lang.value = I18n.EN }

    @Test fun spanish() {
        I18n.lang.value = I18n.ES
        assertEquals("¿Abrir este canal?", I18n.tr("Open this channel?"))
        assertEquals("unos 444 sats · 2 sat/vB · ~222 vB", I18n.tr("about 444 sats · 2 sat/vB · ~222 vB"))
        assertEquals("Sale del monedero on-chain del nodo: 100,444 sats", I18n.tr("Leaves the node's on-chain wallet: 100,444 sats"))
        assertEquals("29,556 sats vuelven al nodo como una sola moneda (las monedas se consolidan)",
            I18n.tr("29,556 sats back to the node as one coin (the coins consolidate)"))
        assertEquals("ACEPTAR · ABRIR CANAL", I18n.tr("ACCEPT · OPEN CHANNEL"))
        assertEquals("50,000 sats a las monedas on-chain del nodo", I18n.tr("50,000 sats to the node's on-chain coins"))
        assertEquals("1 dic 14:02 · quedan 120,000", I18n.tr("1 dic 14:02 · left 120,000"))
        I18n.lang.value = "de"
        assertEquals("Diesen Kanal öffnen?", I18n.tr("Open this channel?"))
    }

    @Test fun everyLanguageHasThem() {
        for (l in codes) {
            val o = Json.parseToJsonElement(File(dir, "$l.json").readText()).jsonObject
            keys.forEach { k -> assertTrue(o.containsKey(k), "$l lacks \"$k\"") }
            I18n.lang.value = l
            assertTrue(I18n.tr("Open this channel?") != "Open this channel?", l)
        }
    }

    @Test fun neverAWordIosNeverShows() {
        val banned = Regex("spam|coin ?join|poolcoin|mix|mezcl|xbt", RegexOption.IGNORE_CASE)
        for (l in listOf(I18n.EN) + codes) {
            I18n.lang.value = l
            keys.map { I18n.tr(it) }.forEach { assertTrue(!banned.containsMatchIn(it), "$l: $it") }
        }
    }
}

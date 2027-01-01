package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 1.8.11 (Android's RobloLoadingTest, Kilombino TG 20308): no black screen on a cold start from a Roblosats notice. */
class RobloLoadingTest {
    @AfterTest fun english() { I18n.lang.value = I18n.EN }

    /** A fake page: answers what [answers] says, the delays run when [tick] is called. */
    private class FakePage(var answers: MutableList<String>) {
        val asked = ArrayList<String>()
        val pending = ArrayList<() -> Unit>()
        val pendingAnswers = ArrayList<() -> Unit>()
        fun ask(body: String, done: (String) -> Unit) { asked += body; val a = answers.removeFirstOrNull() ?: "false"; pendingAnswers += { done(a) } }
        fun later(@Suppress("UNUSED_PARAMETER") ms: Long, block: () -> Unit) { pending += block }
        fun answer() { val l = pendingAnswers.toList(); pendingAnswers.clear(); l.forEach { it() } }
        fun tick() { val l = pending.toList(); pending.clear(); l.forEach { it() } }
    }

    @Test fun thePageIsReadyWhenTheClientsRootHasDrawn() {
        val b = RobloReadyWatch.READY_BODY
        assertTrue("getElementById('app')" in b && "childElementCount>0" in b && b.startsWith("var ") && "return String(" in b)
        val p = FakePage(mutableListOf("false", "false", "true"))
        val w = RobloReadyWatch(p::ask, p::later)
        w.reset()
        assertFalse(w.ready.value)
        w.pageLoaded()
        p.answer(); assertFalse(w.ready.value); p.tick()
        p.answer(); assertFalse(w.ready.value); p.tick()
        p.answer(); assertTrue(w.ready.value)
        assertEquals(3, p.asked.size)
        assertTrue(p.pending.isEmpty(), "no more questions once drawn")
    }

    @Test fun aReloadStartsOverAndVoidsTheOldQuestions() {
        val p = FakePage(mutableListOf("true", "false", "true"))
        val w = RobloReadyWatch(p::ask, p::later)
        w.pageLoaded(); p.answer()
        assertTrue(w.ready.value)
        // the page reloads: not ready until the new client has drawn
        w.reset()
        assertFalse(w.ready.value)
        w.pageLoaded()
        // an answer of a round before a reset never counts
        w.reset()
        p.answer()
        assertFalse(w.ready.value)
        p.tick()
        assertTrue(p.asked.size == 2, "the void round asks nothing more: ${p.asked.size}")
        w.pageLoaded(); p.answer()
        assertTrue(w.ready.value)
    }

    @Test fun afterSixtySecondsTheLoadingScreenGoesAnyway() {
        val p = FakePage(MutableList(1000) { "false" })
        val w = RobloReadyWatch(p::ask, p::later)
        w.pageLoaded()
        repeat(RobloReadyWatch.MAX_TRIES + 5) { p.answer(); p.tick() }
        assertTrue(w.ready.value)
        assertEquals(RobloReadyWatch.MAX_TRIES, p.asked.size)
        assertEquals(60_000L, RobloReadyWatch.MAX_TRIES * RobloReadyWatch.INTERVAL_MS)
    }

    /** The loading screen first, then the unlock prompt, then (300 ms later) the client loads behind it; once. */
    @Test fun aNoticeShowsTheLoadingScreenThenThePromptThenPreloadsOnce() = runBlocking {
        val events = ArrayList<String>()
        var answer: ((Boolean) -> Unit)? = null
        RobloOpen.fromNotice(opening = { events += "opening=$it" }, prompt = { done -> events += "prompt"; answer = done },
            unlocked = { events += "unlocked" }, preload = { events += "preload" })
        assertEquals(listOf("opening=true", "prompt", "preload"), events)
        answer!!(true)
        answer!!(true) // a second answer changes nothing
        assertEquals(listOf("opening=true", "prompt", "preload", "opening=false", "unlocked"), events)
        // not unlocked: the loading screen goes, ROBLO does not open
        val e2 = ArrayList<String>()
        RobloOpen.fromNotice(opening = { e2 += "opening=$it" }, prompt = { done -> e2 += "prompt"; done(false) },
            unlocked = { e2 += "unlocked" }, preload = { e2 += "preload" })
        assertEquals(listOf("opening=true", "prompt", "opening=false", "preload"), e2)
    }

    @Test fun theLaunchScreenIsTheAppsBackgroundAndLogoNotBlack() {
        val plist = File("../iosApp/iosApp/Info.plist").readText()
        val launch = plist.substringAfter("<key>UILaunchScreen</key>").substringBefore("</dict>")
        assertTrue("<string>LaunchBackground</string>" in launch && "<key>UIImageName</key>" in launch && "<string>LaunchLogo</string>" in launch, launch)
        val colour = File("../iosApp/iosApp/Assets.xcassets/LaunchBackground.colorset/Contents.json").readText()
        assertTrue("\"red\" : \"0x11\"" in colour && "\"green\" : \"0x1A\"" in colour && "\"blue\" : \"0x2B\"" in colour, colour)
        val logo = File("../iosApp/iosApp/Assets.xcassets/LaunchLogo.imageset")
        assertTrue(File(logo, "LaunchLogo@3x.png").length() > 1000)
        assertTrue("LaunchLogo@3x.png" in File(logo, "Contents.json").readText())
        assertFalse("Color.black" in File("../iosApp/iosApp/ContentView.swift").readText())
    }

    @Test fun openingRoblosatsInEveryLanguage() {
        val want = mapOf("es" to "Abriendo Roblosats…", "ca" to "Obrint Roblosats…", "de" to "Roblosats wird geöffnet…",
            "fr" to "Ouverture de Roblosats…", "it" to "Apertura di Roblosats…", "pt" to "A abrir o Roblosats…", "zh" to "正在打开 Roblosats…")
        I18n.loader = { l -> File("src/commonMain/composeResources/files/i18n/$l.json").takeIf { it.exists() }?.readText() }
        runBlocking { want.keys.forEach { I18n.ensure(it) } }
        want.forEach { (l, t) -> I18n.lang.value = l; assertEquals(t, I18n.tr("Opening Roblosats…"), l) }
    }
}

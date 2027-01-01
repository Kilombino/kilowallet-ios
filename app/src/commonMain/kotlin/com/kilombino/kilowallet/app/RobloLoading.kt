package com.kilombino.kilowallet.app

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay

/**
 * 1.8.11 (Android's RobloWeb.ready, Kilombino TG 20308): whether the Roblosats client has drawn its
 * first screen, so ROBLO shows "Opening Roblosats…" instead of a dark, empty page while a fresh web
 * view parses the client (seconds on a phone that was asleep). False from every (re)load of the
 * page; after the page has loaded ([pageLoaded]) the page is asked every [INTERVAL_MS] whether the
 * client's root has content, and [ready] turns true when it has, or after [MAX_TRIES] tries (60 s).
 *
 * [ask] runs [READY_BODY] as an async function in the page and gives back its result as text;
 * [later] runs its block after a delay (main thread). A reload or a new page ([reset]) stops an
 * older round of questions: its answers no longer count.
 */
class RobloReadyWatch(
    private val ask: (body: String, done: (String) -> Unit) -> Unit,
    private val later: (ms: Long, block: () -> Unit) -> Unit,
) {
    private val _ready: MutableState<Boolean> = mutableStateOf(false)
    val ready: State<Boolean> get() = _ready
    private var round = 0

    /** The page is (re)loading: not ready, and any earlier round of questions is void. */
    fun reset() { round++; _ready.value = false }

    /** The page has loaded (WKNavigationDelegate didFinish): ask until the client has drawn. */
    fun pageLoaded() { val r = ++round; poll(r, 0) }

    private fun poll(r: Int, tries: Int) {
        if (r != round) return
        if (tries >= MAX_TRIES) { _ready.value = true; return }
        ask(READY_BODY) { answer ->
            if (r != round) return@ask
            if (answer == "true") _ready.value = true else later(INTERVAL_MS) { poll(r, tries + 1) }
        }
    }

    companion object {
        /** The client (Roblosats' index.html) renders into <div id="app">: something in it = its first screen is up. */
        const val READY_BODY = "var a=document.getElementById('app');return String(!!(a&&a.childElementCount>0));"
        const val INTERVAL_MS = 250L
        const val MAX_TRIES = 240
        /** What a platform without a page of its own says: always ready. */
        val ALWAYS: State<Boolean> = mutableStateOf(true)
    }
}

/**
 * 1.8.11 (Android's cfe9eda): a tapped Roblosats notice opening ROBLO. The loading screen is drawn
 * first ([opening] true, then a couple of frames), then the unlock is asked ([prompt]; iOS draws
 * Face ID over the app), and [PRELOAD_AFTER_MS] later the client starts loading behind the prompt
 * ([preload], once), so it is ready or nearly when the prompt goes. [prompt]'s callback says
 * whether it was unlocked; the loading screen goes either way.
 */
object RobloOpen {
    const val FRAMES_MS = 40L
    const val PRELOAD_AFTER_MS = 300L

    suspend fun fromNotice(opening: (Boolean) -> Unit, prompt: (done: (Boolean) -> Unit) -> Unit, unlocked: () -> Unit, preload: () -> Unit) {
        opening(true)
        delay(FRAMES_MS)
        var answered = false
        prompt { ok -> if (!answered) { answered = true; opening(false); if (ok) unlocked() } }
        delay(PRELOAD_AFTER_MS)
        preload()
    }
}

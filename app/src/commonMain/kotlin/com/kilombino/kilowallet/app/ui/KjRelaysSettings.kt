package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.PoolsModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.kilojoin.KjRelays
import kotlinx.coroutines.launch

/**
 * Settings → Kilojoin relays (Android's `ui/KjRelaysSettings.kt`): the relays pools and their messages go
 * through, in order (the first is the preferred one). Add your own Kilojoin Relay, check each one, move it
 * up, take any out, or go back to the two defaults. Changes apply to pools joined or opened from now on.
 */
@Composable
internal fun KjRelaysSettings(pools: PoolsModel) {
    var open by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf(pools.relays()) }
    var typed by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val checks = remember { mutableStateMapOf<String, KjRelays.Check>() }
    fun save(l: List<String>) { pools.setRelays(l); list = pools.relays() }
    fun check(url: String) {
        checks[url] = KjRelays.Check(null)
        scope.launch { checks[url] = pools.checkRelay(url) }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Kilojoin relays", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            Explain(if (list == KjRelays.DEFAULTS) "The two default relays: Kilowallet's and a community Kilojoin Relay by Tor."
                else "{0} relays, your own list.".replace("{0}", list.size.toString()))
        }
        LinkText(if (open) "CLOSE" else "EDIT", color = Purple) { open = !open }
    }
    if (!open) return
    Explain("Pools and their messages go through every relay of the list, so anyone you can reach on one of them can join your pools. The first is the preferred one. Add your own Kilojoin Relay to help more people find each other. A .onion relay goes through Tor.")
    Spacer(Modifier.height(6.dp))
    list.forEachIndexed { i, url ->
        Text(url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = TextMain,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val r = checks[url]
            Text(when {
                r == null -> ""
                r.ok == null -> "checking…"
                r.ok == true -> "answers ({0} s)".replace("{0}", ((r.seconds * 10).toLong() / 10.0).toString())
                else -> "not reached: {0}".replace("{0}", r.error ?: "")
            }, style = MaterialTheme.typography.bodySmall, color = when (r?.ok) { true -> Good; false -> Warn; null -> TextFaint },
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            LinkText("CHECK", color = Purple) { if (r?.ok != null || r == null) check(url) }
            LinkText("▲", color = if (i > 0) Purple else TextFaint) { if (i > 0) save(list.toMutableList().apply { add(i - 1, removeAt(i)) }) }
            LinkText("▼", color = if (i < list.size - 1) Purple else TextFaint) { if (i < list.size - 1) save(list.toMutableList().apply { add(i + 1, removeAt(i)) }) }
            LinkText("✕", color = if (list.size > 1) Bad else TextFaint) { if (list.size > 1) save(list - url) }
        }
    }
    if (list.size < KjRelays.MAX_LIST) {
        Field(typed, { typed = it.trim(); error = null }, "wss://… or ….onion")
        Row(verticalAlignment = Alignment.CenterVertically) {
            LinkText("ADD", color = Purple) {
                val u = KjRelays.normalize(typed)
                when {
                    u == null -> error = "Not a relay address: wss://host or a .onion address."
                    u in list -> error = "Already in the list."
                    else -> { save(list + u); typed = ""; check(u) }
                }
            }
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
    }
    if (list != KjRelays.DEFAULTS) LinkText("BACK TO THE DEFAULT RELAYS", color = Purple) { pools.resetRelays(); list = pools.relays() }
}

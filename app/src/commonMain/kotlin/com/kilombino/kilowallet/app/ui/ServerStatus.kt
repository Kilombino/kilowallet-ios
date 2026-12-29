package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.chain.isLocalHost

/**
 * Whether the wallet's server is answering, in words (Android 1.8.6 `ui/ServerStatus.kt`).
 *
 * The wallet only ever asks the server the user chose (or Kilombino's, when none is set): it never
 * switches to another one by itself. When that server stops answering (a node on the home network
 * seen from outside it, a VPN in the way) the figures on screen are the last ones it gave, and this
 * says so, with the time of its last answer, instead of a green "scan complete".
 */
internal object ServerStatus {

    fun notAnswering(e: NodeEndpoint, byRpc: Boolean): String = when {
        byRpc -> "Your node isn't answering."
        e.isCustom -> "Your Electrum server ${e.host}:${e.port} isn't answering."
        else -> "Kilombino's server isn't answering."
    }

    /** [ms] as the device's clock reads it ("14:05"), or null when there is no answer this run. */
    fun clock(ms: Long, utcOffsetSeconds: Int): String? {
        if (ms <= 0) return null
        val s = ((ms / 1000 + utcOffsetSeconds) % 86400 + 86400) % 86400
        return "${(s / 3600).toString().padStart(2, '0')}:${((s % 3600) / 60).toString().padStart(2, '0')}"
    }

    /** One line for "Your node": how the server in use answered the wallet's last look. */
    fun answered(state: UiState, utcOffsetSeconds: Int): String? = when {
        state.unreachable != null -> "Not answering now: the balance shown is the last one seen."
        else -> clock(state.answeredAt, utcOffsetSeconds)?.let { "Answered at $it." }
    }
}

/** Under the balance, only while the server doesn't answer: which one, since when, and that no other is used instead. */
@Composable
internal fun ServerNotAnswering(state: UiState, byRpc: Boolean, utcOffsetSeconds: Int, detail: Boolean = false) {
    val why = state.unreachable ?: return
    val e = state.endpoint
    Column {
        Text(ServerStatus.notAnswering(e, byRpc), style = MaterialTheme.typography.bodySmall, color = Warn)
        Text(ServerStatus.clock(state.answeredAt, utcOffsetSeconds)?.let { "Its last answer was at $it." } ?: "It hasn't answered since the app opened.",
            style = MaterialTheme.typography.labelSmall, color = TextSoft)
        Text(if (!byRpc && e.isCustom && isLocalHost(e.host))
                "Only this server is used, never another one instead. It is on your home network: away from it, or with a VPN that blocks it, it can't be reached."
            else "Only this server is used, never another one instead.",
            style = MaterialTheme.typography.labelSmall, color = TextFaint)
        if (detail) Text(why.take(160), style = MaterialTheme.typography.labelSmall, color = TextFaint)
    }
}

package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.chain.Chain
import com.kilombino.kilowallet.core.chain.NodeAddress
import com.kilombino.kilowallet.core.tor.Tor
import com.kilombino.kilowallet.core.chain.NodeRpcBackend
import com.kilombino.kilowallet.core.chain.RpcConn
import kotlinx.coroutines.launch

/**
 * "Your node", first in settings (Kilowallet for Android 1.6.6): one field for whatever the node shows
 * (ssl:// or tcp:// for Fulcrum, http(s):// for the node's RPC, host:port, or its QR). The kind is worked
 * out from the address ([NodeAddress]); a bare host:port on an unusual port is tried as Electrum first,
 * then as RPC if there is a user. Failures come back in plain words with the likely cause. The detailed
 * settings (several RPC connections, Tor for every server, the pinned certificate) stay further down.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YourNodePanel(model: WalletModel, state: UiState, platform: AppPlatform) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var changes by remember { mutableStateOf(0) }
    val byRpc = remember(changes, state.endpoint) { model.useRpc() }
    val now = state.endpoint
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var ok by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var toTrust by remember { mutableStateOf<Pair<RpcConn, String>?>(null) }

    val parsed = remember(address) { if (address.isBlank()) null else runCatching { NodeAddress.parse(address) } }
    val p = parsed?.getOrNull()
    fun fill(text: String) {
        address = text.trim(); msg = null; ok = false
        runCatching { NodeAddress.parse(text) }.getOrNull()?.let { if (it.user.isNotEmpty()) user = it.user; if (it.pass.isNotEmpty()) pass = it.pass }
    }
    fun fail(kind: NodeAddress.Kind, pa: NodeAddress.Parsed, raw: String?) { busy = false; ok = false; msg = NodeAddress.explain(kind, pa, raw) }
    fun done(text: String) { busy = false; ok = true; msg = text; address = ""; user = ""; pass = ""; changes++ }

    suspend fun tryRpc(pa: NodeAddress.Parsed) {
        val c = runCatching { RpcConn.parse(pa.rpcUrl).copy(user = user, pass = pass) }.getOrElse { busy = false; msg = it.message; return }
        if (c.isTls) {
            // First the certificate alone, for the user to compare; the password only after.
            model.probeRpcCertificate(c).onSuccess { busy = false; msg = null; toTrust = c to it }
                .onFailure { fail(NodeAddress.Kind.RPC, pa, it.message) }
            return
        }
        val t = model.testRpc(c)
        when {
            t.startsWith("✗") -> fail(NodeAddress.Kind.RPC, pa, t.removePrefix("✗ "))
            t.contains("NOT on BLAKE2b") -> fail(NodeAddress.Kind.RPC, pa, "not on blake2b")
            else -> { model.useRpcNode(c); done("✓ Connected to your node by RPC: ${t.removePrefix("✓ ")}") }
        }
    }
    suspend fun tryElectrum(pa: NodeAddress.Parsed, quiet: Boolean): Boolean {
        val r = model.testElectrum(pa.host, pa.port)
        r.onSuccess { model.useElectrumNode(pa.host, pa.port); done("✓ Connected to your Electrum server: $it") }
            .onFailure { if (!quiet) fail(NodeAddress.Kind.ELECTRUM, pa, it.message) }
        return r.isSuccess
    }
    fun connect() {
        val pa = parsed?.getOrElse { msg = it.message; ok = false; return } ?: return
        if (pa.kind == NodeAddress.Kind.RPC && (user.isBlank() || pass.isBlank())) { msg = "The node's RPC needs its user and password too."; ok = false; return }
        busy = true; ok = false; msg = if (pa.isOnion) "connecting through the app's Tor… (a .onion can take a minute)" else "connecting…"
        scope.launch {
            when (pa.kind) {
                NodeAddress.Kind.ELECTRUM -> tryElectrum(pa, quiet = false)
                NodeAddress.Kind.RPC -> tryRpc(pa)
                NodeAddress.Kind.UNKNOWN -> if (!tryElectrum(pa, quiet = user.isNotBlank()) && user.isNotBlank()) tryRpc(pa.copy(kind = NodeAddress.Kind.RPC))
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Your node", style = MaterialTheme.typography.bodyMedium, color = TextMain)
        Text(when {
            byRpc -> "Now: your node by RPC (${model.rpcConns().first().url})"
            now.isCustom -> "Now: your Electrum server ${now.host}:${now.port}"
            else -> "Now: Kilombino's server ${now.host}:${now.port}, meant for emergencies. One person, one node: put yours here."
        }, style = MaterialTheme.typography.bodySmall, color = if (byRpc || now.isCustom) Good else Warn)
        // How that server answered the wallet's last look: the Now line alone only says which one is set.
        ServerStatus.answered(state, model.utcOffsetSeconds())?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (state.unreachable != null) Warn else TextSoft) }
        if (now.isCustom || byRpc) Explain("The wallet only uses this server, wherever you are: if it can't be reached, it shows the last balance seen and says so. It never switches to another server by itself. Lightning has its own connection.")
        Explain("Paste or scan the address your node shows: Fulcrum's (ssl://… or tcp://…) or the node's RPC (http(s)://…, with " +
            "its user and password). The app works out which one it is. A .onion works too: Kilowallet has its own Tor.")
        Field(address, { address = it; msg = null; ok = false }, "node address (ssl://, tcp://, http(s)://, host:port)")
        when {
            parsed == null -> {}
            p == null -> Text(parsed.exceptionOrNull()?.message ?: "", style = MaterialTheme.typography.bodySmall, color = Warn)
            else -> {
                Text(when (p.kind) {
                    NodeAddress.Kind.ELECTRUM -> "Looks like: an Electrum server (Fulcrum, Electrs…)"
                    NodeAddress.Kind.RPC -> "Looks like: the node's RPC (Bitcoin Knots)"
                    NodeAddress.Kind.UNKNOWN -> "Port ${p.port} says nothing: it is tried as an Electrum server, then as RPC if you give a user."
                }, style = MaterialTheme.typography.bodySmall, color = TextSoft)
                p.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
            }
        }
        if (p != null && p.kind != NodeAddress.Kind.ELECTRUM) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(user, { user = it.trim() }, "RPC user", modifier = Modifier.weight(1f))
            Field(pass, { pass = it }, "password", modifier = Modifier.weight(1f), password = true)
        }
        FlowRow {
            if (platform.canScanQr) TextButton(onClick = { platform.scanQr { t -> if (t != null) fill(t) } }) {
                Text("📷 SCAN QR", color = Purple, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { clipboard.getText()?.text?.let { fill(it) } }) { Text("PASTE", color = Purple, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { connect() }, enabled = !busy && p != null) {
                Text(if (busy) "CONNECTING…" else "CONNECT", color = Good, style = MaterialTheme.typography.bodySmall)
            }
            if (byRpc || now.isCustom) TextButton(onClick = { model.removeOwnNode(); changes++; msg = null }, enabled = !busy) {
                Text("REMOVE MY NODE", color = Bad, style = MaterialTheme.typography.bodySmall)
            }
        }
        msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = when { ok -> Good; busy -> TextFaint; else -> Bad }) }
        // iOS can't tell an app whether a VPN is on: said once, plainly.
        Explain("No need for Orbot or a VPN: Kilowallet has its own Tor for .onion addresses, and Tor inside Tor often fails.")
        Text((if (guide) "▾" else "▸") + " Where do I copy the address?", color = Purple, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.clickable { guide = !guide }.padding(vertical = 4.dp))
        if (guide) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("StartOS", style = MaterialTheme.typography.bodySmall, color = TextMain)
            Explain("• Fulcrum: open it › Interfaces › Electrum. At home, the .local address with its SSL port; from anywhere, the .onion " +
                "address (port 50001). Copy it as it is, or scan its QR.")
            Explain("• Bitcoin Knots by RPC: open it › Interfaces › RPC (https://….local:8332 at home, http://….onion:8332 from anywhere). " +
                "User and password: the Actions tab › Generate RPC User Credentials. The node's wallet must be on (its Config).")
            Text("Umbrel", style = MaterialTheme.typography.bodySmall, color = TextMain)
            Explain("• Fulcrum or Electrs: open the app › Connect. Copy the address and port shown (umbrel.local:50001 at home, " +
                "the .onion with port 50001 from anywhere), or scan its QR.")
            Explain("• Bitcoin Knots by RPC: open the app › Connect › RPC: host, port 8332, user and password (also as a QR).")
            Explain("Tip: Fulcrum is simpler (no password) and quicker to start; RPC needs no extra app.")
        }
        // Android 1.8.0: the step-by-step guide, with pictures of where to copy from and the usual errors.
        var fullGuide by remember { mutableStateOf(false) }
        LinkText("How to connect your own node ›", color = Purple) { fullGuide = true }
        if (fullGuide) NodeGuideDialog(Purple) { fullGuide = false }
    }
    toTrust?.let { (c, fp) ->
        KwAlertDialog(onDismissRequest = { toTrust = null },
            title = { Text("Is this your node's certificate?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${c.url} shows this certificate (SHA-256):", style = MaterialTheme.typography.bodySmall)
                    Text(NodeRpcBackend.spaced(fp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = TextMain)
                    Text("Compare it with the one your node shows (on StartOS, the RPC interface's certificate). Only if it is the same, " +
                        "trust it: the password is then sent to this certificate only. Someone on your network could show another one.",
                        style = MaterialTheme.typography.bodySmall, color = Warn)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    toTrust = null
                    val pinned = c.copy(pin = fp)
                    val pa = p
                    busy = true; msg = "connecting…"
                    scope.launch {
                        val t = model.testRpc(pinned)
                        when {
                            t.startsWith("✗") -> if (pa != null) fail(NodeAddress.Kind.RPC, pa, t.removePrefix("✗ ")) else { busy = false; msg = t }
                            t.contains("NOT on BLAKE2b") && pa != null -> fail(NodeAddress.Kind.RPC, pa, "not on blake2b")
                            else -> { model.useRpcNode(pinned); done("✓ Connected to your node by RPC: ${t.removePrefix("✓ ")}") }
                        }
                    }
                }) { Text("IT MATCHES: TRUST IT", color = Good) }
            },
            dismissButton = { TextButton(onClick = { toTrust = null; msg = "not trusted: nothing was sent" }) { Text("CANCEL") } })
    }
}

/**
 * "One person, one node" (Android's OwnNodeReminder): shown when the app opens while BTC is read
 * from Kilombino's server. Until a choice is made the wallet doesn't read BTC from it; saving a node
 * here is the same as in settings, and then the reminder stops. Android 1.7.9 (#14): the switch
 * "Connect to the server through Tor" in the dialog itself, the same setting as in settings, on by
 * default here until the user has chosen; it is saved when Kilombino's server is picked.
 */
@Composable
fun OwnNodeReminder(model: WalletModel, state: UiState, platform: AppPlatform) {
    val host = Chain.DEFAULT_HOST
    var viaTor by remember { mutableStateOf(Tor.reminderDefault(Tor.available, model.torElectrumChosen(), Tor.electrum)) }
    // A node saved from the panel inside: the reminder has done its job.
    LaunchedEffect(state.endpoint, state.scan) { if (state.endpoint.isCustom || model.useRpc()) model.closeNodeReminder() }
    KwAlertDialog(
        // Nothing connects until a choice is made: tapping outside does not count as one.
        onDismissRequest = {},
        title = { Text("One person, one node") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("You are reading BTC through $host. Whoever runs a " +
                    "server sees the addresses you ask about and your IP address. Run your own node and " +
                    "point the wallet at it: an Electrum server of yours, or your node itself by RPC. Use " +
                    "$host only in an emergency.", style = MaterialTheme.typography.bodySmall)
                // One field for whatever the node shows (Fulcrum or the node's RPC), as first in settings.
                YourNodePanel(model, state, platform)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text("Connect to the server through Tor", style = MaterialTheme.typography.bodyMedium, color = TextMain)
                        Explain(if (!Tor.available) "This build has no Tor: a .onion server can't be reached, and this stays off."
                            else "On by default with Kilombino's server: it never sees this phone's address, and neither do " +
                                "Lightning's lookups at mempool.kilombino.com. Slower; if Tor doesn't start, nothing is sent " +
                                "without it. The same switch as in settings.")
                    }
                    Switch(checked = viaTor, enabled = Tor.available, onCheckedChange = { viaTor = it })
                }
                Text("Until you choose, the wallet does not connect anywhere.",
                    style = MaterialTheme.typography.bodySmall, color = TextFaint)
                Text("Once your node is saved this reminder stops. You can change it any time in settings. " +
                    "Notifications keep working either way.", style = MaterialTheme.typography.bodySmall, color = TextFaint)
            }
        },
        confirmButton = {
            TextButton(onClick = { model.consentBtc(viaTor && Tor.available) }) {
                Text("USE ${host.uppercase()} FOR NOW", color = TextSoft)
            }
        },
        containerColor = PanelBg, titleContentColor = Purple, textContentColor = TextSoft,
    )
}

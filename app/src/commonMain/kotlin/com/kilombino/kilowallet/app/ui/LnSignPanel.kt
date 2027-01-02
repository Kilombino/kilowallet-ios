package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.platform.ioDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1.8.13 (Android's LnSignPanel, Kilombino TG 20427): sign a message with the Lightning node's key,
 * as `lncli signmessage` does (the zbase32 signature that logs into Blakfire, L2L and the node
 * directory), and check a signature someone else gave (valid or not, and which node signed it).
 */
@Composable
internal fun SignMessagePanel(myPubkey: String) {
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var verify by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var signature by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var busy by remember { mutableStateOf(false) }
    Panel(accent = LnGold) {
        SectionLabel("Sign or verify a message", LnGold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("SIGN", !verify, color = LnGold) { verify = false; result = null; signature = "" }
            Chip("VERIFY", verify, color = LnGold) { verify = true; result = null }
        }
        Explain(if (!verify) "Signs with this node's key, as lncli signmessage: paste the text a site asks you to sign " +
            "(a login challenge on Blakfire, L2L or the node directory) and give it the signature."
            else "Paste the message and the signature someone gave you: it says whether it is valid and which node signed it.")
        Field(message, { message = it; result = null }, "Message", singleLine = false, minLines = 2)
        if (verify) Field(signature, { signature = it.trim(); result = null }, "Signature")
        PrimaryButton(if (busy) "…" else if (verify) "VERIFY" else "SIGN", Modifier.fillMaxWidth(), color = LnGold,
            enabled = !busy && message.isNotEmpty() && (!verify || signature.isNotEmpty())) {
            busy = true; result = null
            scope.launch {
                result = if (!verify) {
                    val r = runCatching { withContext(ioDispatcher) { Lnd.signMessage(message) } }
                    r.getOrNull()?.let { sig -> signature = sig; sig to true }
                        ?: ((r.exceptionOrNull()?.message ?: "The node did not sign it.") to false)
                } else {
                    val r = runCatching { withContext(ioDispatcher) { Lnd.verifyMessage(message, signature) } }
                    val v = r.getOrNull()
                    if (v == null) (r.exceptionOrNull()?.message ?: "Could not check it.") to false
                    else {
                        val alias = if (v.valid) withContext(ioDispatcher) { Lnd.aliasOf(v.pubkey) } else null
                        LnSign.verdict(v.valid, v.pubkey, alias, myPubkey) to v.valid
                    }
                }
                busy = false
            }
        }
        result?.let { (text, ok) ->
            if (!verify && ok) {
                Text("Signature", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                androidx.compose.foundation.text.selection.SelectionContainer {
                    androidx.compose.material3.Text(text, style = MaterialTheme.typography.bodyMedium, color = TextMain)
                }
                SecondaryButton("COPY SIGNATURE", Modifier.fillMaxWidth(), color = LnGold) { clip.setText(AnnotatedString(text)) }
            } else Text(text, style = MaterialTheme.typography.bodyMedium, color = if (ok) Good else Bad)
        }
    }
}

/** 1.8.13: keysend, paid to the node's key with no invoice; only while the node is running. */
@Composable
internal fun KeysendPanel(pubkey: String) {
    val clip = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Panel(accent = LnGold) {
        SectionLabel("Keysend (no invoice)", LnGold)
        Explain("Anyone can pay this node straight to its key, with no invoice, and add a message. " +
            "It arrives only while this app has Lightning running, and only up to what your channels can receive.")
        androidx.compose.foundation.text.selection.SelectionContainer {
            androidx.compose.material3.Text(pubkey, style = MaterialTheme.typography.bodySmall, color = TextSoft)
        }
        SecondaryButton(if (copied) "COPIED" else "COPY NODE KEY", Modifier.fillMaxWidth(), color = LnGold) {
            clip.setText(AnnotatedString(pubkey)); copied = true
        }
    }
}

/** The texts of [SignMessagePanel], apart so tests can read them (Android's LnSign). */
internal object LnSign {
    fun verdict(valid: Boolean, pubkey: String, alias: String?, mine: String): String = when {
        !valid -> "Not valid: this signature does not sign this message."
        pubkey.equals(mine, ignoreCase = true) -> "Valid: signed by this node ($pubkey)."
        alias != null -> "Valid: signed by $alias ($pubkey)."
        else -> "Valid: signed by the node $pubkey."
    }
}

/** What a received payment's line says: its memo, or (1.8.13) a keysend and the message it came with. */
internal fun lnLabel(i: Lnd.Invoice): String = when {
    i.keysend -> "keysend" + (i.message?.let { " · “$it”" } ?: "")
    else -> i.memo.ifBlank { "invoice" }
}

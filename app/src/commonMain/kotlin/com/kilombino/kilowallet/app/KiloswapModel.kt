package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.ln.Kiloswap
import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.platform.ioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Kiloswap swaps on the iPhone (Android 1.7.0's KiloswapRunner): saved in the settings without
 * their secrets, the preimage and the claim key in the Keychain (this device only), followed while
 * the app is open, every step through [Kiloswap.step] with the wallet's Electrum server. A swap
 * left open is picked up again when the Lightning tab opens. iOS does not let the app run in the
 * background: a swap goes on the next time the app is opened, well before its timeout block.
 */
class KiloswapModel(
    private val platform: AppPlatform,
    private val ln: LightningModel,
    /** The wallet's own server: tip, confirmations of a script's transaction, broadcast. */
    private val wallet: Kiloswap.Wallet,
    /** A fresh receive address of the on-chain wallet (address, path), or null. */
    private val receive: () -> Pair<String, String>?,
) {
    private val prefs = platform.prefs
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var loop: Job? = null
    private val _swaps = MutableStateFlow<List<Kiloswap.Swap>>(emptyList())
    val swaps: StateFlow<List<Kiloswap.Swap>> = _swaps.asStateFlow()

    /** swap.kilombino.com over https through the platform's request (the same way as Kilombino's bridge). */
    val api: Kiloswap.Api = Kiloswap.Http { m, u, b ->
        val lp = platform.lightning ?: error("no network here")
        withContext(ioDispatcher) { lp.request(m, u, b, null) }
    }

    // ------------------------------------------------------------------ storage

    private fun secretName(id: String) = "kiloswap.$id"

    private fun write(list: List<Kiloswap.Swap>) {
        prefs.put(K_LIST, JsonArray(list.map { it.toJson() }).toString())
        _swaps.value = list.sortedByDescending { it.created }
    }

    fun save(s: Kiloswap.Swap) {
        if (platform.secretGet(secretName(s.id)) == null) platform.secretPut(secretName(s.id), s.preimage + ":" + s.claimKey)
        write(_swaps.value.filter { it.id != s.id } + s)
    }

    fun load(): List<Kiloswap.Swap> {
        val raw = prefs.get(K_LIST) ?: return emptyList<Kiloswap.Swap>().also { _swaps.value = it }
        val list = runCatching { Json.parseToJsonElement(raw).jsonArray }.getOrDefault(JsonArray(emptyList())).mapNotNull { e ->
            runCatching {
                val o = e.jsonObject
                val id = o["id"]!!.jsonPrimitive.content
                val (pre, key) = platform.secretGet(secretName(id))!!.split(':', limit = 2)
                Kiloswap.Swap.fromJson(o, pre, key)
            }.getOrNull()
        }.sortedByDescending { it.created }
        _swaps.value = list
        return list
    }

    /** A finished swap is forgotten (its secrets with it) a week after it was made. */
    private fun prune() {
        val now = nowSeconds()
        val gone = _swaps.value.filter { !it.open && now - it.created > 7 * 86400 }
        if (gone.isEmpty()) return
        gone.forEach { platform.secretPut(secretName(it.id), null) }
        write(_swaps.value - gone.toSet())
    }

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun nowSeconds(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds() / 1000

    // ------------------------------------------------------------------ a new swap

    /** Screenshot mode: Kiloswap's limits and fees without asking it, and the panel open. */
    var demoPair: Kiloswap.Pair? = null

    /** Screenshot mode: swaps shown as if saved (nothing is followed or paid). */
    fun setDemo(list: List<Kiloswap.Swap>) { _swaps.value = list }

    suspend fun pair(): Kiloswap.Pair = demoPair ?: Kiloswap.pair(api)

    /**
     * Creates the swap and checks it (nothing paid yet): fresh secrets, a fresh address of the
     * on-chain wallet, the service's answer against what is rebuilt here. Saved before it is shown,
     * so the app can still claim once it has been paid.
     */
    suspend fun prepare(p: Kiloswap.Pair, amount: Long): Kiloswap.Swap {
        val (toAddress, _) = receive() ?: throw IllegalStateException("no on-chain address to pay to")
        val toScript = Address.decodeToScriptPubKey(toAddress)
        val (pre, key) = Kiloswap.newSecrets()
        val claimPub = Ec.publicKey(key)
        val hash = Hashes.sha256(pre)
        val c = Kiloswap.create(api, amount, hash, claimPub, p.hash)
        val d = Lnd.decode(c.invoice)
        val tip = wallet.tip()
        Kiloswap.mismatch(c, amount, hash, claimPub, p, Kiloswap.Invoice(d.hash, d.sats, d.blake2b), tip)?.let {
            throw IllegalStateException("Not paid: $it.")
        }
        val w = Kiloswap.Swap(c.id, amount, pre.toHex(), key.toHex(), c.invoice, c.refundPublicKey, c.lockupAddress,
            c.timeoutBlockHeight, c.onchainAmount, toScript.toHex(), toAddress, nowSeconds(),
            claimFeeRate = Kiloswap.claimFeeRate(p, toScript.size))
        save(w)
        return w
    }

    /**
     * Pays [s]'s hold invoice from the app's own node, in the background: it stays held until the
     * claim reveals the preimage, so the call only returns then (or fails, and the money stays).
     */
    fun pay(s: Kiloswap.Swap) {
        save(s.copy(phase = Kiloswap.Phase.PAID, note = null))
        scope.launch {
            runCatching { Lnd.pay(s.invoice, ln.feeLimit(s.amount), 120) }.onFailure { e ->
                // Not paid at all (no route, no balance): nothing is locked for us, nothing to claim.
                val cur = _swaps.value.firstOrNull { it.id == s.id } ?: return@onFailure
                if (cur.phase == Kiloswap.Phase.PAID && cur.lockupTxid == null)
                    save(cur.copy(phase = Kiloswap.Phase.FAILED, note = "the payment failed: ${e.message}"))
            }
        }
        follow()
    }

    // ------------------------------------------------------------------ following

    /** Follows the open swaps every 20 s while any is open (started by the Lightning tab and after paying). */
    fun follow() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            if (_swaps.value.isEmpty()) load()
            prune()
            while (isActive && _swaps.value.any { it.open }) {
                for (s in _swaps.value.filter { it.open }) {
                    val next = runCatching { Kiloswap.step(s, api, wallet) }.getOrElse { s.copy(note = it.message) }
                    if (next != s) save(next)
                }
                delay(20_000)
            }
        }
    }

    companion object {
        const val K_LIST = "kiloswap.swaps"
    }
}

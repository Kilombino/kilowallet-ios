package com.kilombino.kilowallet.core.ln

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.launch
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.platform.secureRandomBytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.concurrent.Volatile

/**
 * The Lightning node inside the app: LND (the Bitcoin BLAKE2b fork, with the neutrino light
 * client) run as a library in this process. It follows the chain itself through compact block
 * filters from peers that serve them, checks BLAKE2b proof of work and the chain's activation
 * block, and keeps its channels and keys on this phone.
 *
 * Calls go in and out as serialized protobuf ([Pb], [PbMsg]); each is wrapped as a suspend
 * function. The node runs once per process: [start] is idempotent, and it stops with the app.
 */
object Lnd {
    /** The engine (set by the platform before anything else). */
    lateinit var engine: LndEngine
    /** Files and network (set by the platform). */
    lateinit var host: LndHost

    /** Peers that serve the chain's compact block filters, tried in order. Ours first. */
    val DEFAULT_PEERS = listOf(
        "ln.kilombino.com:11010",         // Kilombino's Knots node (our name on AirVPN's current IP)
        "nodoblake2b.airdns.org:11010",   // the same through AirDNS, which can lag behind an IP change
        "179.27.118.130:8343",            // PyBLOCK
        // PyBLOCK's 173.249.217.35:4142 (Knots 29.4.3rc1) answered every getheaders with no headers
        // on 18 Oct 2026, and neutrino kept it as its sync peer for good: left out until it serves them.
        "82.67.102.15:8333",              // mempool.guide
        "home.skyhawk.ca:8333",
    )

    /** BLAKE2b fee estimates in LND's fee.url format, from Kilombino's node. */
    const val FEE_URL = "https://nodex.kilombino.com/data/lnd-fees.json"

    /**
     * The Roblosats regtest lab (screenshot builds only, KW_LAB; Android's labRegtest): LND on
     * regtest with BLAKE2b from [activation], its chain from the lab's bitcoind ([btcPeer], an onion
     * reached through Tor), and the lab coordinator's node ([coordPubkey]@[coordHost]) as its peer.
     * Null in every normal run.
     */
    data class Lab(val btcPeer: String, val coordPubkey: String, val coordHost: String, val activation: Int = 300)
    @kotlin.concurrent.Volatile var lab: Lab? = null

    private val LOG get() = "logs/bitcoin/${if (lab != null) "regtest" else "mainnet"}/lnd.log"
    private fun path(rel: String) = host.dir.trimEnd('/') + "/" + rel

    @Volatile var running = false
        private set

    /**
     * The configuration file LND reads: mainnet, neutrino with only [peers] (the DNS seeds are
     * Bitcoin's and return nodes on the SHA256d chain), no listening port (a phone cannot be
     * reached), and Tor through [torSocks] when given.
     */
    fun writeConfig(peers: List<String>, torSocks: Int?, alias: String = "Kilowallet") {
        val conf = buildString {
            appendLine("[Application Options]")
            appendLine("debuglevel=info")
            appendLine("nolisten=true")
            appendLine("norest=true")
            // The TLS certificate would list every interface's address, and Android does not let
            // apps read them (netlink): LND then stops at start. Only localhost talks to it here.
            appendLine("tlsdisableautofill=true")
            appendLine("alias=$alias")
            appendLine("maxpendingchannels=3")
            // Lightning DNS seeds list nodes of the SHA256d chain; peers here are chosen by hand.
            appendLine("nobootstrap=true")
            // Channels up to 0.5 BTC can be opened to this wallet.
            appendLine("maxchansize=50000000")
            // 1.8.13 (Android's, Kilombino TG 20427): payments straight to this node's key, with no
            // invoice (keysend, and AMP's spontaneous payments), are taken. Only while the node runs.
            appendLine("accept-keysend=true")
            appendLine("accept-amp=true")
            val lab = lab
            appendLine("[Bitcoin]")
            if (lab != null) {
                appendLine("bitcoin.regtest=true")
                appendLine("bitcoin.blake2b-activation-height=${lab.activation}")
                appendLine("bitcoin.defaultchanconfs=1")
            } else appendLine("bitcoin.mainnet=true")
            appendLine("bitcoin.node=neutrino")
            appendLine("[neutrino]")
            if (lab != null) appendLine("neutrino.connect=${lab.btcPeer}")
            // Go's resolver finds no DNS server on Android (there is no /etc/resolv.conf), so a
            // peer given by name never connects: the app resolves names here, keeping the name too.
            else resolved(peers).forEach { appendLine("neutrino.connect=$it") }
            // Room for every peer given: with fewer slots it drops and redials one every few seconds.
            appendLine("neutrino.maxpeers=${maxOf(4, peers.size + 2)}")
            if (lab == null) {
                appendLine("[fee]")
                appendLine("fee.url=$FEE_URL")
            }
            appendLine("[protocol]")
            appendLine("protocol.wumbo-channels=true")
            // Channels can take more funds or give some back without closing (BOLT 2 splicing).
            // From the first start with it the channel database can't go back to a build without it.
            appendLine("protocol.splice=true")
            if (lab == null) {
                appendLine("[wtclient]")
                appendLine("wtclient.active=true")
            }
            // Blinded paths to this phone (its BOLT 12 offers and their invoices) may start at the
            // phone itself, not only at a peer: the peer it has a channel with (Kilombino's node)
            // can then pay it too, instead of having to go through itself twice.
            appendLine("[routing]")
            appendLine("routing.blinding.min-num-real-hops=0")
            if (torSocks != null) {
                appendLine("[tor]")
                appendLine("tor.active=true")
                appendLine("tor.socks=127.0.0.1:$torSocks")
                if (lab == null) appendLine("tor.skip-proxy-for-clearnet-targets=true")
            }
        }
        host.writeText(path("lnd.conf"), conf)
    }

    /** [peers] with each host name also given as the addresses Android resolves it to. */
    fun resolved(peers: List<String>): List<String> = peers.flatMap { p ->
        val host = p.substringBeforeLast(':'); val port = p.substringAfterLast(':')
        if (host.any { it.isLetter() } && !host.endsWith(".onion")) {
            val ips = runCatching { this.host.resolve(host) }.getOrDefault(emptyList())
            ips.map { if (':' in it) "[$it]:$port" else "$it:$port" } + p
        } else listOf(p)
    }.distinct()

    /** The end of LND's log, to share when something fails. It names peers and channels, never keys. */
    fun logTail(maxBytes: Int = 80_000): String? = host.tail(path(LOG), maxBytes)?.substringAfter('\n')

    /** Starts the node (once per process); returns when its RPC answers. */
    suspend fun start() {
        if (running) return
        suspendCancellableCoroutine<Unit> { cont ->
            engine.start("--lnddir=${host.dir} --configfile=${path("lnd.conf")}", object : LndCallback {
                override fun onError(message: String) { if (cont.isActive) cont.resumeWithException(LndError(message)) }
                override fun onResponse(bytes: ByteArray?) { running = true; if (cont.isActive) cont.resume(Unit) }
            })
        }
    }

    /** The node stopped on its own (it logs why): the next [start] starts it again. */
    fun markStopped() { running = false }

    /**
     * How far the chain sync has got while LND does not answer yet (its RPC only opens once
     * neutrino has caught up): the highest block height in the end of its log, or null.
     */
    fun syncHeight(): Int? = host.tail(path(LOG), 48_000)?.let { t ->
        Regex("""height[= ](\d{3,7})""").findAll(t).maxOfOrNull { it.groupValues[1].toInt() }
    }

    /** The last error LND logged, to show when it does not come up. */
    fun lastError(): String? = host.tail(path(LOG), 200_000)?.lines()?.lastOrNull { "[ERR]" in it }
        ?.substringAfter("[ERR] ")?.substringAfter(": ")

    /** LND was stopped in this process: it cannot be started again until the app restarts. */
    @Volatile var stoppedThisRun = false
        private set

    suspend fun stop() {
        if (!running) return
        runCatching { call { engine.call("stopDaemon", ByteArray(0), it) } }
        running = false; stoppedThisRun = true
    }

    /** One unary call: [f] gets the callback to hand to the engine. */
    // A call LND never answers (it happens while it is still starting) must not hang the caller
    // for good: the LN tab's refresh loop stopped there until the tab was opened again.
    suspend fun call(timeoutMs: Long = 60_000, f: (LndCallback) -> Unit): PbMsg =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<PbMsg> { cont ->
                f(object : LndCallback {
                    override fun onError(message: String) { if (cont.isActive) cont.resumeWithException(LndError(message.ifBlank { "LND error" })) }
                    override fun onResponse(bytes: ByteArray?) { if (cont.isActive) cont.resume(PbMsg.parse(bytes ?: ByteArray(0))) }
                })
            }
        } ?: throw LndError("the node did not answer")

    /** A server stream: [onMsg] for each message, [onEnd] when it ends or fails. */
    fun stream(f: (LndCallback) -> Unit, onMsg: (PbMsg) -> Unit, onEnd: (Exception?) -> Unit) {
        f(object : LndCallback {
            override fun onError(message: String) { onEnd(if ("EOF" in message) null else LndError(message)) }
            override fun onResponse(bytes: ByteArray?) { onMsg(PbMsg.parse(bytes ?: ByteArray(0))) }
        })
    }

    // ---------------------------------------------------------------- wallet lifecycle

    /** lnrpc.WalletState: what the node needs before its main RPC works. */
    enum class WalletState { NON_EXISTING, LOCKED, UNLOCKED, RPC_ACTIVE, SERVER_ACTIVE, WAITING_TO_START, UNKNOWN }

    suspend fun state(): WalletState = runCatching {
        when (call { engine.call("getState", ByteArray(0), it) }.int(1)) {
            0 -> WalletState.NON_EXISTING; 1 -> WalletState.LOCKED; 2 -> WalletState.UNLOCKED
            3 -> WalletState.RPC_ACTIVE; 4 -> WalletState.SERVER_ACTIVE; 255 -> WalletState.WAITING_TO_START
            else -> WalletState.UNKNOWN
        }
    }.getOrDefault(WalletState.UNKNOWN)

    /**
     * Creates the node's wallet from [xprv], the Lightning master key worked out from the
     * recovery words ([LnSeed.masterXprv]), encrypted on disk with [password].
     * [birthday] (unix seconds) lets the first scan start late instead of at genesis.
     */
    suspend fun initWallet(password: ByteArray, xprv: String, birthday: Long, channelBackup: ByteArray? = null) {
        val req = Pb().bytes(1, password).string(7, xprv).int(8, birthday).int(4, 2500)
        // channel_backups (5): ChanBackupSnapshot.multi_chan_backup (2).multi_chan_backup (2).
        if (channelBackup != null) req.msg(5, Pb().msg(2, Pb().bytes(2, channelBackup)))
        call { engine.call("initWallet", req.build(), it) }
    }

    suspend fun unlock(password: ByteArray) {
        call { engine.call("unlockWallet", Pb().bytes(1, password).build(), it) }
    }

    // ---------------------------------------------------------------- reads

    data class Info(
        val pubkey: String, val alias: String, val height: Int, val syncedChain: Boolean,
        val syncedGraph: Boolean, val peers: Int, val active: Int, val pending: Int, val headerTime: Long,
    )

    suspend fun info(): Info {
        val m = call { engine.call("getInfo", ByteArray(0), it) }
        return Info(m.string(1), m.string(2), m.int(6), m.bool(9), m.bool(18), m.int(5), m.int(4), m.int(3), m.long(13))
    }

    data class Balances(val onchainConfirmed: Long, val onchainUnconfirmed: Long, val channels: Long, val pendingOpen: Long)

    suspend fun balances(): Balances {
        val w = call { engine.call("walletBalance", ByteArray(0), it) }
        val c = call { engine.call("channelBalance", ByteArray(0), it) }
        return Balances(w.long(2), w.long(3), c.msg(3).long(1), c.msg(7).long(1))
    }

    suspend fun newAddress(): String =
        call { engine.call("newAddress", Pb().int(1, 4).build(), it) }.string(1)   // 4 = taproot (p2tr)

    data class Channel(
        val active: Boolean, val peer: String, val point: String, val capacity: Long,
        val local: Long, val remote: Long, val peerAlias: String, val chanId: Long = 0,
        /** Whether a splice can start now: "ok", or why not (lnrpc Channel.splice_status). */
        val spliceStatus: String = "",
        /** The splice in progress, if any. */
        val splice: Splice? = null,
        /** What each side must keep in the channel and cannot pay out (lnrpc local/remote_chan_reserve_sat). */
        val localReserve: Long = 0, val remoteReserve: Long = 0,
        /** Whether this node opened (funded) the channel: the opener pays the commitment's fees. */
        val initiator: Boolean = false,
        /** The commitment's fee rate (sat per 1000 weight): each extra HTLC costs its opener 172 weight of it. */
        val feePerKw: Long = 0,
        /** The most each side may have in flight towards the other at once, in msat (0 = not known). */
        val sendCapMsat: Long = 0, val receiveCapMsat: Long = 0,
        /** HTLCs in flight now: what is on its way out of / into this channel (sats). */
        val outgoingInFlight: Long = 0, val incomingInFlight: Long = 0,
    ) {
        /** What this channel can take in one payment / pay out in one payment now (see [Liquidity]). */
        val receivable: Long get() = Liquidity.receivable(this)
        val sendable: Long get() = Liquidity.sendable(this)
    }

    /** lnrpc.PendingSplice.state before it goes out: being agreed, or signed and about to be sent. */
    const val SPLICE_NEGOTIATING = "negotiating"
    const val SPLICE_SIGNED = "signed"

    /** A splice in progress (lnrpc.PendingSplice). */
    data class Splice(
        val state: String, val localDelta: Long, val txid: String, val confirmations: Int, val lockDepth: Int,
        val dead: Boolean, val relayStatus: String, val newCapacity: Long, val fee: Long = 0,
        /** splice_locked sent by this node / received from the other one. */
        val weLocked: Boolean = false, val peerLocked: Boolean = false,
        /** The channel's output in the resize transaction ("txid:index"). */
        val newPoint: String = "",
    ) {
        /** The output's index in [txid] (0 when not given). */
        val newVout: Int get() = newPoint.substringAfter(':', "0").toIntOrNull() ?: 0
    }

    suspend fun channels(): List<Channel> =
        call { engine.call("listChannels", Pb().bool(6, true).build(), it) }.msgs(11).map {
            val sp = if (it.has(1003)) it.msg(1003).let { p ->
                Splice(p.string(2), p.long(3), p.string(8), p.int(10), p.int(11), p.bool(14), p.string(15), p.long(18), p.long(5),
                    weLocked = p.bool(12), peerLocked = p.bool(13), newPoint = p.string(17))
            } else null
            val htlcs = it.msgs(15)
            Channel(it.bool(1), it.string(2), it.string(3), it.long(5), it.long(6), it.long(7), it.string(34), it.long(4),
                it.string(1002), sp,
                // The reserves: the constraints' when present (LND fills them with the ones in force on the
                // connection), else the older flat fields.
                localReserve = (if (it.has(29)) it.msg(29).long(2) else 0L).takeIf { r -> r > 0 } ?: it.long(20),
                remoteReserve = (if (it.has(30)) it.msg(30).long(2) else 0L).takeIf { r -> r > 0 } ?: it.long(21),
                initiator = it.bool(18), feePerKw = it.long(10),
                sendCapMsat = if (it.has(29)) it.msg(29).long(4) else 0L,
                receiveCapMsat = if (it.has(30)) it.msg(30).long(4) else 0L,
                outgoingInFlight = htlcs.filter { h -> !h.bool(1) }.sumOf { h -> h.long(2) },
                incomingInFlight = htlcs.filter { h -> h.bool(1) }.sumOf { h -> h.long(2) })
        }

    /** What a splice would do (lnrpc.EstimateSpliceResponse); [refusal] is empty when it can go ahead. */
    data class SpliceEstimate(
        val fee: Long, val satPerVbyte: Long, val amount: Long, val minSats: Long, val maxIn: Long, val maxOut: Long,
        val minSatPerVbyte: Long, val newCapacity: Long, val newLocal: Long, val lockDepth: Int, val refusal: String,
    )

    private fun spliceReq(point: String, out: Boolean, sats: Long?, satPerVbyte: Long, addr: String?): Pb {
        val b = Pb().msg(1, Pb().string(2, point.substringBefore(':')).int(3, point.substringAfter(':').toInt()))
            .int(2, if (out) 1 else 0)
        if (sats == null) b.bool(4, true) else b.int(3, sats)
        b.int(5, satPerVbyte)
        if (out && !addr.isNullOrBlank()) b.string(7, addr.trim())
        return b
    }

    /** [sats] into the channel from the node's wallet, or out of it ([out]); null = as much as possible. */
    suspend fun estimateSplice(point: String, out: Boolean, sats: Long?, satPerVbyte: Long, addr: String? = null): SpliceEstimate {
        val r = call { engine.call("estimateSplice", spliceReq(point, out, sats, satPerVbyte, addr).build(), it) }
        return SpliceEstimate(r.long(1), r.long(3), r.long(4), r.long(5), r.long(6), r.long(7), r.long(8),
            r.long(11), r.long(12), r.int(13), r.string(15))
    }

    /** Starts the splice; returns its transaction id once both nodes have signed it, or throws with why not. */
    suspend fun splice(point: String, out: Boolean, sats: Long?, satPerVbyte: Long, addr: String? = null): String =
        suspendCancellableCoroutine { cont ->
            val req = spliceReq(point, out, sats, satPerVbyte, addr).build()
            stream({ engine.call("spliceChannel", req, it) }, onMsg = { u ->
                when (u.string(1)) {
                    "signed", "broadcast", "confirmed", "locked" -> if (u.string(2).isNotEmpty() && cont.isActive) cont.resume(u.string(2))
                    "aborted" -> if (cont.isActive) cont.resumeWithException(LndError(
                        (if (u.bool(6)) "the other node said: " else "") + u.string(5).ifEmpty { "the splice was aborted" }))
                }
            }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(e ?: LndError("the splice ended without an answer")) })
        }

    data class Pending(val peer: String, val point: String, val capacity: Long, val local: Long, val confirmationsLeft: Int)

    suspend fun pendingOpen(): List<Pending> =
        call { engine.call("pendingChannels", ByteArray(0), it) }.msgs(2).map { p ->
            val ch = p.msg(1)
            Pending(ch.string(1), ch.string(2), ch.long(3), ch.long(4), p.int(7))
        }

    /** A channel being closed: [note] says how far (waiting for the close, or locked until a block). */
    data class Closing(val peer: String, val capacity: Long, val limbo: Long, val note: String, val txid: String,
                       /** A cooperative close waiting for its transaction: one that can be sped up. */
                       val waiting: Boolean = false)

    suspend fun pendingClose(): List<Closing> {
        val m = call { engine.call("pendingChannels", ByteArray(0), it) }
        val waiting = m.msgs(5).map { w ->
            val ch = w.msg(1)
            Closing(ch.string(1), ch.long(3), w.long(2), "closing · waiting for the closing transaction to confirm", w.string(4), waiting = true)
        }
        val forced = m.msgs(4).map { f ->
            val ch = f.msg(1)
            val left = f.int(5)
            Closing(ch.string(1), ch.long(3), f.long(3),
                if (left > 0) "force closed · your sats unlock in $left blocks" else "force closed · sweeping your sats", f.string(2))
        }
        return waiting + forced
    }

    /** A coin of the node paid by [txid] and still unconfirmed: what a speed-up (CPFP) spends. */
    data class CloseCoin(val txid: String, val index: Int, val sats: Long)

    suspend fun unconfirmedCoinOf(txid: String): CloseCoin? =
        call { engine.call("walletKitListUnspent", Pb().int(1, 0).int(2, 0).build(), it) }.msgs(1)
            .map { u -> u to u.msg(5) }
            .firstOrNull { (_, o) -> o.string(2) == txid }
            ?.let { (u, o) -> CloseCoin(txid, o.int(3), u.long(3)) }

    /**
     * Speeds up a cooperative close that pays the node, by spending the node's output of it with
     * a child (CPFP) whose fee lifts the two together to [targetRate] sat/vB. The close spends
     * only the funding output, so its fee is [capacity] minus its outputs. The sweeper's budget
     * is the child's fee, so it never pays more than this. Returns the child's fee rate.
     */
    suspend fun speedUpClose(txid: String, capacity: Long, targetRate: Long): Long {
        val coin = unconfirmedCoinOf(txid) ?: throw LndError("the node has no unconfirmed coin from this close (it may pay another wallet, or be confirmed)")
        val raw = call { engine.call("getTransactions", Pb().int(1, 0).int(2, -1).build(), it) }.msgs(1)
            .firstOrNull { it.string(1) == txid }?.string(9) ?: throw LndError("the node does not know this transaction")
        val parent = TxSize.of(raw)
        val parentFee = capacity - parent.outputs
        if (parentFee <= 0 || parentFee > capacity / 2) throw LndError("could not work out the close's fee")
        val childRate = cpfpChildRate(targetRate, parent.vsize, parentFee, CPFP_CHILD_VSIZE)
        val budget = childRate * CPFP_CHILD_VSIZE + 20
        if (budget >= coin.sats / 2) throw LndError("that fee would take too much of the coin")
        val out = Pb().bytes(1, txid.chunked(2).map { it.toInt(16).toByte() }.toByteArray().reversedArray()).int(3, coin.index)
        call { engine.call("walletKitBumpFee", Pb().msg(1, out).int(5, childRate).bool(6, true).int(7, budget).build(), it) }
        return childRate
    }

    /**
     * Speeds up any unconfirmed transaction of the node that pays it change (a channel opening,
     * an on-chain payment, a resize), the same way: a child spending the node's output of it whose
     * fee lifts the two to [targetRate] sat/vB. [knownFee] is the parent's fee when the wallet
     * can't tell it (a resize spends the channel's output too); otherwise the wallet's record.
     */
    suspend fun speedUpTx(txid: String, targetRate: Long, knownFee: Long? = null): Long {
        val coin = unconfirmedCoinOf(txid) ?: throw LndError("the node has no unconfirmed coin from this transaction (no change, or already confirmed)")
        val tx = call { engine.call("getTransactions", Pb().int(1, 0).int(2, -1).build(), it) }.msgs(1)
            .firstOrNull { it.string(1) == txid } ?: throw LndError("the node does not know this transaction")
        val parent = TxSize.of(tx.string(9))
        val parentFee = knownFee ?: tx.long(7)
        if (parentFee <= 0) throw LndError("could not work out the transaction's fee")
        val childRate = cpfpChildRate(targetRate, parent.vsize, parentFee, CPFP_CHILD_VSIZE)
        val budget = childRate * CPFP_CHILD_VSIZE + 20
        if (budget >= coin.sats / 2) throw LndError("that fee would take too much of the coin")
        val out = Pb().bytes(1, txid.chunked(2).map { it.toInt(16).toByte() }.toByteArray().reversedArray()).int(3, coin.index)
        call { engine.call("walletKitBumpFee", Pb().msg(1, out).int(5, childRate).bool(6, true).int(7, budget).build(), it) }
        return childRate
    }

    data class PayReq(val destination: String, val hash: String, val sats: Long, val description: String, val expiry: Long, val timestamp: Long,
                      /** Sets option_blake2b (feature 512 or 513): an invoice of this chain, not of the SHA-256 one. */
                      val blake2b: Boolean = true,
                      /** The exact amount, in millisatoshis (num_msat). */
                      val msat: Long = sats * 1000,
                      /** Blocks the payee asks for its own timelock (cltv_expiry): how long a held payment can stay held. */
                      val cltv: Long = 18,
                      /** A BOLT 12 offer (lno1…) rather than an invoice: paid with [payOffer]. */
                      val offer: String? = null)

    suspend fun decode(invoice: String): PayReq {
        val m = call { engine.call("decodePayReq", Pb().string(1, invoice.trim()).build(), it) }
        // features (13) is a map<uint32, Feature>: each entry carries its bit as key (1).
        val bits = m.msgs(13).map { it.long(1) }.toSet()
        // num_msat (12): the bridge's hold invoices are not whole sats.
        return PayReq(m.string(1), m.string(2), m.long(3), m.string(6), m.long(5), m.long(4),
            blake2b = 512L in bits || 513L in bits, msat = m.long(12), cltv = m.long(9))
    }

    /**
     * Reads a BOLT 12 offer (offersrpc.DecodeBolt12) as something to pay. An offer without an
     * amount comes back with sats 0, like an invoice without one.
     */
    suspend fun decodeOffer(offer: String): PayReq {
        val m = call { engine.call("offersDecodeBolt12", Pb().string(1, offer.trim()).build(), it) }
        // DecodeBolt12Response: type=1, for_this_chain=2, offer=5, valid=8, validation_error=9, ours=10.
        if (m.string(1) != "offer") throw LndError("this is not a BOLT 12 offer (lno1…)")
        if (!m.bool(2)) throw LndError("this offer is for another chain, not for Bitcoin (BLAKE2b)")
        if (!m.bool(8)) throw LndError("this offer can't be paid: " + m.string(9).ifBlank { "it is not valid" })
        if (m.bool(10)) throw LndError("this offer is your own node's")
        // Offer: description=3, amount_msat=4, absolute_expiry=5, issuer=13.
        val o = m.msg(5)
        val msat = o.long(4)
        return PayReq(o.string(13).ifBlank { "BOLT 12 offer" }, "", (msat + 999) / 1000, o.string(3), o.long(5), 0,
            msat = msat, offer = offer.trim())
    }

    /**
     * Pays a BOLT 12 offer (offersrpc.PayOffer): the node asks the issuer for an invoice over
     * onion messages and pays it. [amountSats] only for an offer without an amount. Returns the
     * preimage, or throws with why it failed.
     */
    suspend fun payOffer(offer: String, feeLimitSats: Long, timeoutSeconds: Int = 60, amountSats: Long? = null,
                         expectMsat: Long = 0, approved: () -> Boolean): String {
        // The engine this payment was approved on: every request goes to it, and only while it is
        // still the running one (a replaced or stopped engine gets nothing more).
        val approvedEngine = engine
        val ours = { running && engine === approvedEngine && approved() }
        // PayOfferRequest: offer=1, invoice=2, amount_msat=3, timeout_seconds=6 (each for the
        // invoice and the payment), fee_limit_msat=7.
        val b = Pb().string(1, offer.trim()).int(6, timeoutSeconds).int(7, feeLimitSats * 1000)
        amountSats?.let { b.int(3, it * 1000) }
        // No route right after the phone reconnects: the channel isn't active yet on this side. The
        // invoice was already fetched; pay that one again once, a little later (LND names it in
        // the reason: "retry with this invoice, not the offer: lni1…"). That invoice is paid as
        // it is, with no offer beside it: it must ask for no more than what was accepted
        // ([expectMsat]), and only while the same engine and the same approval hold.
        return OfferRetry.run(b.build(),
            retry = { inv -> Pb().string(2, inv).int(6, timeoutSeconds).int(7, feeLimitSats * 1000).build() },
            approved = ours,
            submit = { req ->
                val m = call(timeoutMs = (timeoutSeconds * 2 + 30) * 1000L) { approvedEngine.call("offersPayOffer", req, it) }
                // PayOfferResponse: payment_preimage=3.
                m.bytes(3).toHex()
            },
            checkInvoice = { inv -> PayReview.retryMismatch(expectMsat, bolt12InvoiceMsat(inv))?.let { throw LndError(it) } })
    }

    /** The amount a BOLT 12 invoice (lni1…) asks for, in millisatoshis (DecodeBolt12: invoice=7, InvoiceInfo amount_msat=2). */
    private suspend fun bolt12InvoiceMsat(invoice: String): Long {
        val m = call { engine.call("offersDecodeBolt12", Pb().string(1, invoice.trim()).build(), it) }
        if (m.string(1) != "invoice") throw LndError(PayReview.RETRY_NO_AMOUNT)
        return m.msg(7).long(2)
    }

    /**
     * This node's reusable BOLT 12 offer, without an amount: each payer chooses how much
     * (offersrpc.CreateOffer). The same fields always mint the same offer, so asking again
     * returns the one already made. Blinded paths are asked for: this node is not announced, and
     * payers reach it through its peer.
     */
    suspend fun reusableOffer(description: String): String {
        // An offer minted before the channel was up has no path, and nobody can reach an
        // unannounced phone without one: take any such offer of ours out of service.
        disablePathlessOffers()
        // CreateOfferRequest: description=1, label=6, with_paths=7. CreateOfferResponse: offer=1
        // (Offer: offer_id=1, bolt12=2, num_paths=11).
        val o = call { engine.call("offersCreateOffer", Pb().string(1, description).string(6, REUSABLE_LABEL).bool(7, true).build(), it) }.msg(1)
        if (o.int(11) == 0) {
            runCatching { call { engine.call("offersDisableOffer", Pb().bytes(1, o.bytes(1)).build(), it) } }
            throw LndError("Lightning is not ready to receive yet: wait until it shows Synced with a peer and try again")
        }
        // The same fields give back the offer minted before, which may have been disabled.
        // Offer: active=7.
        if (!o.bool(7)) call { engine.call("offersEnableOffer", Pb().bytes(1, o.bytes(1)).build(), it) }
        return o.string(2).ifBlank { throw LndError("the node gave no offer") }
    }

    private const val REUSABLE_LABEL = "kilowallet: reusable"

    private suspend fun disablePathlessOffers() {
        // ListOffersRequest: active_only=1. Offer: offer_id=1, label=9, num_paths=11.
        val offers = runCatching { call { engine.call("offersListOffers", Pb().bool(1, true).build(), it) }.msgs(1) }.getOrDefault(emptyList())
        for (o in offers.filter { it.string(9) == REUSABLE_LABEL && it.int(11) == 0 })
            runCatching { call { engine.call("offersDisableOffer", Pb().bytes(1, o.bytes(1)).build(), it) } }
    }

    /** Follows a payment already under way (routerrpc.TrackPaymentV2) to its end, like [pay]. */
    suspend fun track(hashHex: String): String =
        suspendCancellableCoroutine { cont ->
            val hash = hashHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            // routerrpc.TrackPaymentRequest: payment_hash=1.
            stream({ engine.call("routerTrackPaymentV2", Pb().bytes(1, hash).build(), it) }, onMsg = { p ->
                when (p.int(10)) {
                    2 -> if (cont.isActive) cont.resume(p.string(6))
                    3 -> if (cont.isActive) cont.resumeWithException(LndError(failureText(p.int(16))))
                }
            }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(e ?: LndError("the payment ended without an answer")) })
        }

    /** What a payment error means to someone paying, when the node's own words would not say. */
    fun payError(e: Throwable): String {
        val raw = e.message ?: "failed"
        return when {
            // The wallet's own refusals (PayReview) already say it, whole.
            raw in PayReview.MESSAGES -> raw
            "option_blake2b" in raw -> SHA256_INVOICE
            // LND keeps a payment it could not end yet (a part of it is held somewhere on the way).
            "in transition" in raw || "AlreadyExists" in raw ->
                "This invoice is already being paid: the payment is still on its way. Wait for it to end; " +
                    "if it fails, the sats come back to your channel."
            "already paid" in raw || "AlreadySucceeded" in raw -> "This invoice was already paid."
            // An offer's payment that failed: LND adds the whole fetched invoice (lni1…) to its
            // reason, a wall of text nobody can read.
            "no_route" in raw || "NO_ROUTE" in raw -> "Not paid: " + failureText(2)
            "insufficient_balance" in raw || "INSUFFICIENT_BALANCE" in raw -> "Not paid: " + failureText(5)
            "timeout" in raw && "payment failed" in raw -> "Not paid: " + failureText(1)
            else -> "Not paid: " + raw.substringBefore("; retry with this invoice").let { if (it.length > 200) it.take(200) + "…" else it }
        }
    }

    const val SHA256_INVOICE = "This invoice is for Lightning on the SHA-256 chain, which this node does not pay " +
        "directly. Paste it in PAY and read it: Kilombino's bridge can pay it with BTC. Nothing was sent."

    // ---------------------------------------------------------------- actions

    /** Renames the running node now (peersrpc UpdateNodeAnnouncement): GetInfo and the next node announcement use [alias]. */
    suspend fun rename(alias: String) {
        call { engine.call("peersUpdateNodeAnnouncement", Pb().string(3, alias).build(), it) }
    }

    suspend fun connect(pubkey: String, host: String) {
        runCatching {
            call { engine.call("connectPeer", Pb().msg(1, Pb().string(1, pubkey).string(2, host)).int(3, 30).build(), it) }
        }.onFailure { if (it.message?.contains("already connected") != true) throw it }
    }

    suspend fun disconnect(pubkey: String) {
        call { engine.call("disconnectPeer", Pb().string(1, pubkey).build(), it) }
    }

    /** The address each connected peer is reached at: pubkey → host:port (an onion when through Tor). */
    suspend fun peerAddresses(): Map<String, String> {
        val m = call { engine.call("listPeers", ByteArray(0), it) }
        return m.msgs(1).associate { it.string(1) to it.string(3) }
    }

    /** Opens a public channel of [sats] to [pubkey] from the node's on-chain coins; returns the funding txid. */
    /**
     * Channels from a phone are private (not announced): nobody routes through it, so a phone
     * that goes off mid-payment never leaves someone else's payment hanging on it (which ends
     * in a force close). Invoices then carry route hints so the channel can still receive.
     */
    suspend fun openChannel(pubkey: String, sats: Long, satPerVbyte: Long, private: Boolean = true,
                            coins: List<String> = emptyList()): String {
        // Coin control (outpoints, 28): only those coins fund it. With coins and no amount, all
        // of them go in (fund_max, 26), minus the fee.
        val all = coins.isNotEmpty() && sats <= 0
        val req = Pb().string(3, pubkey).int(4, if (all) 0 else sats).int(1, satPerVbyte).bool(8, private).bool(26, all)
        coins.forEach { c -> req.msg(28, Pb().string(2, c.substringBefore(':')).int(3, c.substringAfter(':').toInt())) }
        val m = call { engine.call("openChannelSync", req.build(), it) }
        // ChannelPoint: funding_txid_bytes (1, little-endian) or funding_txid_str (2).
        val str = m.string(2)
        return if (str.isNotEmpty()) str else m.bytes(1).reversedArray().toHex()
    }

    /**
     * Opens a channel of [sats] spending ALL of [coins] ("txid:vout"), the change back as one
     * coin: LND's own selection would take only what it needs from a list, so the funding
     * transaction is built here (PSBT funding: LND gives the channel address, FundPsbt spends
     * exactly these coins, LND checks it, the wallet signs, LND publishes). On any failure the
     * pending channel is cancelled and the coins released. Returns the funding txid.
     */
    suspend fun openChannelAllCoins(pubkey: String, sats: Long, satPerVbyte: Long, coins: List<String>): String {
        val pendingId = secureRandomBytes(32)
        val leases = ArrayList<PbMsg>()
        val scope = kotlinx.coroutines.CoroutineScope(ioDispatcher)
        suspend fun cleanUp() {
            runCatching { call { engine.call("fundingStateStep", Pb().msg(2, Pb().bytes(1, pendingId)).build(), it) } }
            leases.forEach { l -> runCatching { call { engine.call("walletKitReleaseOutput", Pb().bytes(1, l.bytes(1)).bytes(2, l.bytes(2)).build(), it) } } }
        }
        return try {
            suspendCancellableCoroutine { cont ->
                // The streaming OpenChannel wants the key as bytes (node_pubkey, 2); only the
                // synchronous one still reads the old hex field.
                val pk = pubkey.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val req = Pb().bytes(2, pk).string(3, pubkey).int(4, sats).bool(8, true)
                    .msg(14, Pb().msg(2, Pb().bytes(1, pendingId)))
                var funding = false
                stream({ engine.call("openChannel", req.build(), it) }, onMsg = { u ->
                    if (u.has(5) && !funding) {
                        funding = true
                        val f = u.msg(5)
                        scope.launch {
                            runCatching {
                                val tmpl = Pb()
                                coins.forEach { c -> tmpl.msg(1, Pb().string(2, c.substringBefore(':')).int(3, c.substringAfter(':').toInt())) }
                                tmpl.mapEntry(2, f.string(1), f.long(2))
                                val funded = call {
                                    engine.call("walletKitFundPsbt", Pb().msg(2, tmpl).int(4, satPerVbyte).int(6, 1).int(8, 1).build(), it)
                                }
                                leases.addAll(funded.msgs(3))
                                val psbt = funded.bytes(1)
                                call { engine.call("fundingStateStep", Pb().msg(3, Pb().bytes(1, psbt).bytes(2, pendingId)).build(), it) }
                                val signed = call { engine.call("walletKitFinalizePsbt", Pb().bytes(1, psbt).build(), it) }.bytes(1)
                                call { engine.call("fundingStateStep", Pb().msg(4, Pb().bytes(1, signed).bytes(2, pendingId)).build(), it) }
                            }.onFailure { e -> if (cont.isActive) cont.resumeWithException(e) }
                        }
                    } else if (u.has(1)) {
                        val txid = u.msg(1).bytes(1).reversedArray().toHex()
                        if (cont.isActive) cont.resume(txid)
                    }
                }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(e ?: LndError("the channel open ended without an answer")) })
            }
        } catch (e: Exception) { cleanUp(); throw e }
    }

    /** Sends the node's on-chain coins to [address]; [all] sweeps everything. Returns the txid. */
    /** An on-chain transaction of the node: [sats] its effect (+ in, − out), [label] LND's note. */
    data class ChainTx(val txid: String, val sats: Long, val confirmations: Int, val time: Long, val fee: Long, val label: String)

    suspend fun transactions(): List<ChainTx> =
        call { engine.call("getTransactions", Pb().int(1, 0).int(2, -1).build(), it) }.msgs(1).map {
            ChainTx(it.string(1), it.long(2), it.int(3), it.long(6), it.long(7), it.string(10))
        }.sortedByDescending { it.time }

    /**
     * Confirmations of [txids] from the chain explorer. A light wallet only follows transactions
     * that pay its own addresses, so one that pays elsewhere (a channel closed to the BTC
     * wallet) stays "unconfirmed" in LND for good; the explorer knows better.
     */
    fun explorerConfirmations(txids: List<String>): Map<String, Int> {
        if (txids.isEmpty()) return emptyMap()
        fun get(path: String): String = host.http("GET", "https://mempool.kilombino.com/api$path", null)
            .also { if (it.first != 200) throw LndError("HTTP ${it.first}") }.second
        val tip = runCatching { get("/blocks/tip/height").trim().toInt() }.getOrNull() ?: return emptyMap()
        return txids.associateWith { id ->
            runCatching {
                val o = Json.parseToJsonElement(get("/tx/$id/status")).jsonObject
                if (o["confirmed"]?.jsonPrimitive?.booleanOrNull == true) tip - (o["block_height"]?.jsonPrimitive?.intOrNull ?: tip) + 1 else 0
            }.getOrDefault(0)
        }
    }

    /** Closed channels by closing txid: what the node got out of each (its settled balance). */
    suspend fun closedSettled(): Map<String, Long> =
        call { engine.call("closedChannels", ByteArray(0), it) }.msgs(1).associate { it.string(4) to it.long(8) }

    /** One of the node's on-chain coins. [outpoint] is "txid:vout". */
    data class Utxo(val outpoint: String, val address: String, val sats: Long, val confirmations: Long)

    suspend fun utxos(): List<Utxo> =
        call { engine.call("listUnspent", Pb().int(1, 0).int(2, Int.MAX_VALUE).build(), it) }.msgs(1).map { u ->
            val op = u.msg(5)
            Utxo("${op.string(2)}:${op.int(3)}", u.string(2), u.long(3), u.long(6))
        }.sortedByDescending { it.sats }

    /**
     * Sends the node's on-chain coins to [address]: [sats], or everything chosen with [all].
     * [coins] ("txid:vout") limits it to those coins (coin control); empty lets LND choose.
     * LND keeps back what anchor channels need for fee bumping. Returns the txid.
     */
    suspend fun sendCoins(address: String, sats: Long, satPerVbyte: Long, all: Boolean = false, coins: List<String> = emptyList()): String =
        call {
            val req = Pb().string(1, address).int(2, if (all) 0 else sats).int(4, satPerVbyte).bool(6, all)
                .string(7, "Kilowallet")
            if (coins.isNotEmpty()) req.bool(9, true)
            coins.forEach { c ->
                req.msg(11, Pb().string(2, c.substringBefore(':')).int(3, c.substringAfter(':').toInt()))
            }
            engine.call("sendCoins", req.build(), it)
        }.string(1)

    /** An invoice and its payment hash (hex), to follow it until it is paid. */
    suspend fun addInvoiceWithHash(sats: Long, memo: String, expirySeconds: Long = 3600): Pair<String, String> {
        val m = call {
            engine.call("addInvoice", Pb().string(1, memo).int(5, sats).int(11, expirySeconds).bool(15, true).build(), it)
        }
        return m.string(2) to m.bytes(1).toHex()
    }

    /** lnrpc.Invoice.state: 0 open, 1 settled, 2 canceled, 3 accepted. */
    suspend fun invoiceState(rHashHex: String): Int {
        val h = rHashHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return call { engine.call("lookupInvoice", Pb().bytes(2, h).build(), it) }.int(21)
    }

    /**
     * [keysend]: paid straight to the node's key with no invoice (keysend, or AMP's spontaneous
     * payments; 1.8.13); [message]: the text the payer sent with it (keysend's TLV record
     * [KEYSEND_MESSAGE]), when there is one.
     */
    data class Invoice(val memo: String, val sats: Long, val paid: Long, val created: Long, val settled: Long, val state: Int,
                       val keysend: Boolean = false, val message: String? = null)

    /** The custom record a keysend carries its message in (the one most wallets use). */
    const val KEYSEND_MESSAGE = 34349334L

    /**
     * An Invoice message's spontaneous payment (Android 1.8.13): is_keysend=25, is_amp=27; htlcs=22,
     * each InvoiceHTLC's custom_records=9 (map<uint64, bytes>: key=1, value=2). A message that is not
     * valid UTF-8 text is not shown.
     */
    fun spontaneous(inv: PbMsg): Pair<Boolean, String?> {
        val keysend = inv.bool(25) || inv.bool(27)
        val msg = inv.msgs(22).asSequence().flatMap { it.msgs(9).asSequence() }
            .firstOrNull { it.long(1) == KEYSEND_MESSAGE }?.bytes(2)
            ?.let { b -> runCatching { b.decodeToString(throwOnInvalidSequence = true) }.getOrNull() }
            ?.trim()?.take(280)?.ifEmpty { null }
        return keysend to msg
    }

    suspend fun invoices(max: Int = 30): List<Invoice> =
        call { engine.call("listInvoices", Pb().int(5, max).bool(6, true).build(), it) }.msgs(1).map {
            val (ks, msg) = spontaneous(it)
            Invoice(it.string(1), it.long(5), it.long(19), it.long(7), it.long(8), it.int(21), ks, msg)
        }.sortedByDescending { it.created }

    /**
     * Invoices as they get paid (lnrpc.SubscribeInvoices), for as long as the node runs: those
     * settled after [settleIndex] first, then each new one. BOLT 12 offers' invoices too.
     */
    fun subscribeSettled(settleIndex: Long, onSettled: (memo: String, sats: Long, settleIndex: Long, hashHex: String) -> Unit,
                         onEnd: (Exception?) -> Unit) =
        // InvoiceSubscription: settle_index=2. Invoice: memo=1, r_hash=4, settle_index=17,
        // value=5, amt_paid_sat=19, state=21 (1 settled). The invoice's amount when it has one: a
        // blinded path's fee paid to us on top is not part of what the payer sent.
        stream({ engine.call("subscribeInvoices", Pb().int(2, settleIndex).build(), it) }, onMsg = { inv ->
            val sats = inv.long(5).takeIf { it > 0 } ?: inv.long(19)
            // 1.8.13: a keysend has no memo: its message, if it came with one, says what it was.
            val (ks, msg) = spontaneous(inv)
            val memo = if (ks) "keysend" + (msg?.let { ": $it" } ?: "") else inv.string(1)
            if (inv.int(21) == 1) onSettled(memo, sats, inv.long(17), inv.bytes(4).toHex())
        }, onEnd = onEnd)

    data class Payment(val sats: Long, val fee: Long, val timeSec: Long, val status: Int, val hash: String)

    suspend fun payments(max: Int = 30): List<Payment> =
        call { engine.call("listPayments", Pb().int(3, max).bool(4, true).build(), it) }.msgs(1).map {
            Payment(it.long(7), it.long(11), it.long(13) / 1_000_000_000, it.int(10), it.string(1))
        }.sortedByDescending { it.timeSec }

    /**
     * Closes a channel ("txid:index"): cooperatively unless [force] (only for a peer that is
     * gone: the money is then locked for the channel's delay). [delivery] sends a cooperative
     * close straight to that address; blank, it goes to the node's on-chain wallet. Returns the
     * closing transaction's id once it is published.
     */
    suspend fun closeChannel(point: String, force: Boolean, delivery: String?, satPerVbyte: Long): String =
        suspendCancellableCoroutine { cont ->
            val req = Pb().msg(1, Pb().string(2, point.substringBefore(':')).int(3, point.substringAfter(':').toInt()))
                .bool(2, force)
            if (!force) {
                req.int(6, satPerVbyte)
                if (!delivery.isNullOrBlank()) req.string(5, delivery.trim())
            }
            stream({ engine.call("closeChannel", req.build(), it) }, onMsg = { u ->
                if (u.has(1)) {
                    val txid = u.msg(1).bytes(1).reversedArray().toHex()
                    if (cont.isActive) cont.resume(txid)
                }
            }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(e ?: LndError("the close ended without an answer")) })
        }

    suspend fun addInvoice(sats: Long, memo: String, expirySeconds: Long = 3600): String =
        call {
            // private (15): route hints for the private channels, or nobody finds a way here.
            engine.call("addInvoice", Pb().string(1, memo).int(5, sats).int(11, expirySeconds).bool(15, true).build(), it)
        }.string(2)

    /**
     * Pays [invoice] (routerrpc.SendPaymentV2); returns the preimage, or throws with why it failed.
     * [amountSats]: only for an invoice without an amount (LND refuses it on one that has its own).
     */
    suspend fun pay(invoice: String, feeLimitSats: Long, timeoutSeconds: Int = 60, outgoingChanId: Long? = null,
                    amountSats: Long? = null): String =
        suspendCancellableCoroutine { cont ->
            // routerrpc.SendPaymentRequest: amt=2, payment_request=5, timeout_seconds=6, fee_limit_sat=7,
            // outgoing_chan_ids=19 (only through that channel).
            val b = Pb().string(5, invoice.trim()).int(6, timeoutSeconds).int(7, feeLimitSats)
            amountSats?.let { b.int(2, it) }
            outgoingChanId?.let { b.int(19, it) }
            val req = b.build()
            stream({ engine.call("routerSendPaymentV2", req, it) }, onMsg = { p ->
                // lnrpc.Payment: status=10 (2 SUCCEEDED, 3 FAILED), payment_preimage=6, failure_reason=16.
                when (p.int(10)) {
                    2 -> if (cont.isActive) cont.resume(p.string(6))
                    3 -> if (cont.isActive) cont.resumeWithException(LndError(failureText(p.int(16))))
                }
            }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(e ?: LndError("the payment ended without an answer")) })
        }

    /**
     * Pays a hold invoice (Roblosats' bonds and the seller's trade escrow, Android's RobloLn.pay):
     * [onLocked] once an HTLC of it is out (status IN_FLIGHT with an attempt in flight: the
     * coordinator sees it locked). Then it follows the payment to its end: the preimage when the
     * coordinator charges it, an LndError when it comes back (cancelled: the bond returned) or fails.
     */
    suspend fun payHold(invoice: String, feeLimitSats: Long, timeoutSeconds: Int = 120, onLocked: () -> Unit): String =
        suspendCancellableCoroutine { cont ->
            val req = Pb().string(5, invoice.trim()).int(6, timeoutSeconds).int(7, feeLimitSats).build()
            var locked = false
            stream({ engine.call("routerSendPaymentV2", req, it) }, onMsg = { p ->
                // lnrpc.Payment: status=10 (1 IN_FLIGHT), htlcs=14 (HTLCAttempt: status=2, 0 IN_FLIGHT).
                if (!locked && p.int(10) == 1 && p.msgs(14).any { it.int(2) == 0 }) { locked = true; onLocked() }
                when (p.int(10)) {
                    2 -> if (cont.isActive) cont.resume(p.string(6))
                    3 -> if (cont.isActive) cont.resumeWithException(LndError(failureText(p.int(16))))
                }
            }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(HoldUnknown(e?.message ?: "the payment ended without an answer")) })
        }

    /** Follows a held payment already under way (routerrpc.TrackPaymentV2) to its end, like [payHold]. */
    suspend fun trackHold(hashHex: String, onLocked: () -> Unit = {}): String =
        suspendCancellableCoroutine { cont ->
            val hash = hashHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            var locked = false
            stream({ engine.call("routerTrackPaymentV2", Pb().bytes(1, hash).build(), it) }, onMsg = { p ->
                // Locked only with an HTLC of it out (Android's trackHold): IN_FLIGHT alone may be before any attempt.
                if (!locked && p.int(10) == 1 && p.msgs(14).any { it.int(2) == 0 }) { locked = true; onLocked() }
                when (p.int(10)) {
                    2 -> if (cont.isActive) cont.resume(p.string(6))
                    3 -> if (cont.isActive) cont.resumeWithException(LndError(failureText(p.int(16))))
                }
            }, onEnd = { e -> if (cont.isActive) cont.resumeWithException(HoldUnknown(e?.message ?: "the follow-up ended without an answer")) })
        }

    private fun failureText(code: Int) = when (code) {
        1 -> "timed out without finding a route"
        2 -> "no route to the destination with enough liquidity"
        3 -> "an unexpected error"
        4 -> "the invoice was refused by the destination (wrong amount, expired or already paid)"
        5 -> "not enough balance in your channels"
        6 -> "the payment was cancelled"
        else -> "the payment failed"
    }

    /** Adds a watchtower ([pubkeyHex]@[address]); already added is fine. */
    suspend fun addTower(pubkeyHex: String, address: String) {
        val pk = pubkeyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        runCatching { call { engine.call("watchtowerClientAddTower", Pb().bytes(1, pk).string(2, address).build(), it) } }
            .onFailure { if (it.message?.contains("already", true) != true) throw it }
    }

    /** The watchtowers the node knows: (pubkey hex, addresses, whether it would use it for new sessions). */
    suspend fun towers(): List<Triple<String, List<String>, Boolean>> {
        val m = call { engine.call("watchtowerClientListTowers", Pb().bool(1, false).build(), it) }
        return m.msgs(1).map { t -> Triple(t.bytes(1).joinToString("") { b -> (b.toInt() and 0xff).toString(16).padStart(2, '0') }, t.strings(2), t.bool(3)) }
    }

    /**
     * Hands a channel backup (a channel.backup file) to the running node: for each channel in
     * it, the node asks the peer to force close and the money comes back on-chain.
     */
    suspend fun restoreChannelBackups(multi: ByteArray) {
        call(120_000) { engine.call("restoreChannelBackups", Pb().bytes(2, multi).build(), it) }
    }

    /** Signs [msg] with the node's key (lnrpc.SignMessage): zbase32, checkable with the node pubkey. */
    suspend fun signMessage(msg: String): String =
        call { engine.call("signMessage", Pb().bytes(1, msg.encodeToByteArray()).build(), it) }.string(1)

    /** Whether [signature] (zbase32) signs [message], and the key of the node that signed it (1.8.13). */
    data class Verified(val valid: Boolean, val pubkey: String)

    /** `lncli verifymessage`. VerifyMessageRequest: msg=1, signature=2; response: valid=1, pubkey=2. */
    suspend fun verifyMessage(message: String, signature: String): Verified {
        val m = call { engine.call("verifyMessage", Pb().bytes(1, message.encodeToByteArray()).string(2, signature.trim()).build(), it) }
        return Verified(m.bool(1), m.string(2))
    }

    /** A node's alias from the graph this node knows (null when it doesn't know it). NodeInfo.node=1, alias=3. */
    suspend fun aliasOf(pubkey: String): String? = runCatching {
        call(timeoutMs = 15_000) { engine.call("getNodeInfo", Pb().string(1, pubkey).build(), it) }.msg(1).string(3).ifBlank { null }
    }.getOrNull()

    /** The Static Channel Backup of every channel, to keep with the backup file. */
    suspend fun channelBackup(): ByteArray =
        call { engine.call("exportAllChannelBackups", ByteArray(0), it) }.msg(2).bytes(2)
}

class LndError(msg: String) : Exception(msg)

/** A held payment's follow-up ended with no outcome (the node stopped, the stream broke): it may still be held. */
class HoldUnknown(msg: String) : Exception(msg)

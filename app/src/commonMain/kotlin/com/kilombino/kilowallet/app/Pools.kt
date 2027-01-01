package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.crypto.Bip32Priv
import com.kilombino.kilowallet.core.crypto.Bip39
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.kilojoin.NostrEvent
import com.kilombino.kilowallet.core.kilojoin.PoolAddresses
import com.kilombino.kilowallet.core.kilojoin.PoolPayment
import com.kilombino.kilowallet.core.kilojoin.PoolSession
import com.kilombino.kilowallet.core.kilojoin.PoolTx
import com.kilombino.kilowallet.core.kilojoin.PoolType
import com.kilombino.kilowallet.core.kilojoin.PooledCoins
import com.kilombino.kilowallet.core.kilojoin.Protocol
import com.kilombino.kilowallet.core.kilojoin.RelayClient
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.wallet.SpendableUtxo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.resume

/** Where a seat's equal outputs go: this wallet's fresh addresses, a watch-only key's, or (a payment) the recipients'. */
enum class PoolDest { HOT, WATCH, PAY, JAM }

/** A payment typed in SEND, to be paid through a new pool: each recipient's address and amount. */
data class PoolPayRequest(val recipients: List<Pair<String, Long>>, val feeRate: Double)

/** What the KILOJOIN screens show. [rev] moves on every change of a round (the states change in place). */
data class PoolsUi(
    val enabled: Boolean = false,
    val rounds: List<PoolSession.State> = emptyList(),
    val rev: Long = 0,
    val open: List<Protocol.Terms>? = null,
    val loading: Boolean = false,
    val relayError: String? = null,
    /** Something long is being done (keys, a pool's announcement): its description. */
    val busy: String? = null,
    val message: String? = null,
    /** The watch-only key equal outputs may go to (a zpub of native SegWit addresses), if set. */
    val watchKey: String? = null,
    val pay: PoolPayRequest? = null,
)

/**
 * The app's side of Kilojoin, after the Android app's `coinjoin/CoinjoinHub.kt`: keeps every round
 * this wallet is in (saved, so a round survives the app being closed), runs their sessions while
 * the app runs, lists the open pools on the relay, and joins or opens pools with the user's coins.
 *
 * iOS has no long-running background service: rounds run while the app is open, and keep going
 * for the short time iOS lets an app finish its work after it leaves the screen. Each round is
 * signed by the user, after the app has checked the transaction ([PoolSession.checkPlan]).
 */
private const val K_RELAYS = "kilojoin.relays"

class PoolsModel(
    private val platform: AppPlatform,
    private val wallet: () -> UiState,
    /** The wallet's spendable coins, read from its server. */
    private val gatherCoins: suspend () -> List<SpendableUtxo>,
    /** Check coins against the transactions that made them before anything is signed for them. */
    private val verifyCoins: suspend (List<SpendableUtxo>) -> Unit,
    private val onRoundDone: () -> Unit,
    /** Coins a JoinBlaket payment holds: not offered to a pool while it runs. */
    private val externalLocked: () -> Set<String> = { emptySet() },
    /** A JoinBlaket payment's change address: never handed to a seat. */
    private val externalScripts: () -> Set<List<Byte>> = { emptySet() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = platform.prefs
    private val _state = MutableStateFlow(PoolsUi())
    val state: StateFlow<PoolsUi> = _state

    /** Replaced whole on every change, so the sessions' threads always read a complete map. */
    private var sessions: Map<String, PoolSession> = emptyMap()
    private var loadedFor: String? = null

    init { com.kilombino.kilowallet.core.kilojoin.KjRelays.use(com.kilombino.kilowallet.core.kilojoin.KjRelays.parse(prefs.get(K_RELAYS))) }

    /** Settings → Kilojoin relays: the list in use, in order (the defaults when the user made none). */
    fun relays(): List<String> = com.kilombino.kilowallet.core.kilojoin.KjRelays.current()

    /** Keeps [list] (at least one relay) as this wallet's Kilojoin relays, for pools joined or opened from now on. */
    fun setRelays(list: List<String>) {
        val enc = com.kilombino.kilowallet.core.kilojoin.KjRelays.encode(list)
        prefs.put(K_RELAYS, enc)
        com.kilombino.kilowallet.core.kilojoin.KjRelays.use(com.kilombino.kilowallet.core.kilojoin.KjRelays.parse(enc))
    }

    fun resetRelays() = setRelays(com.kilombino.kilowallet.core.kilojoin.KjRelays.DEFAULTS)

    /** Connects to one relay and asks it for pools (through Tor for a .onion, when Tor is on). */
    suspend fun checkRelay(url: String) = com.kilombino.kilowallet.core.kilojoin.KjRelays.check(url, platform.sockets)

    private fun walletKey(zpub: String) = Hashes.sha256(zpub.encodeToByteArray()).toHex().take(12)
    private fun kSessions(zpub: String) = "kilojoin.sessions.${walletKey(zpub)}"
    private fun kWatch(zpub: String) = "kilojoin.watch.${walletKey(zpub)}"
    private fun kPooled(zpub: String) = "kilojoin.pooled.${walletKey(zpub)}"
    /** Where a seat's outputs go, under its key ([PoolSession.State.key]: the pool's id for its first seat). */
    private fun kDest(key: String) = "kilojoin.dest.$key"

    private val demo get() = platform.demoScreen != null

    // ------------------------------------------------------------------ loading and running

    /** Load this wallet's saved rounds (once per wallet) and start the ones still going. */
    fun attach() {
        val s = wallet()
        val zpub = s.zpub
        if (s.kind != WalletKind.HOT || zpub == null) { detach(); return }
        _state.update { it.copy(enabled = prefs.get(K_ENABLED) == "1" || demo, watchKey = prefs.get(kWatch(zpub))) }
        if (loadedFor == zpub) { startAll(); return }
        detach()
        loadedFor = zpub
        val raw = prefs.get(kSessions(zpub))
        val weekAgo = NostrEvent.nowSeconds() - 7 * 86400
        val loaded = LinkedHashMap<String, PoolSession>()
        raw?.let { r ->
            runCatching { Json.parseToJsonElement(r).jsonArray }.getOrNull()?.forEach { e ->
                val st = runCatching { PoolSession.State.parse(e.jsonObject) }.getOrNull() ?: return@forEach
                if (st.done && st.created < weekAgo) return@forEach
                loaded[st.key] = PoolSession(env(st), st, platform.sockets)
            }
        }
        sessions = loaded
        publish()
        startAll()
    }

    /** Another wallet (or none) is open now: stop this one's rounds. Nothing is lost: they are saved. */
    fun detach() {
        sessions.values.forEach { runCatching { it.dispose() } }
        sessions = emptyMap(); loadedFor = null
        _state.update { PoolsUi(enabled = it.enabled) }
    }

    private fun startAll() {
        if (demo) return
        sessions.values.filter { !it.done || it.state.phase == PoolSession.Phase.BROADCAST }.forEach { runCatching { it.start() } }
    }

    /** The app came back to the screen: rounds whose relay connection iOS cut reconnect on their next tick. */
    fun resume() = startAll()

    private fun persist() {
        val zpub = loadedFor ?: return
        prefs.put(kSessions(zpub), JsonArray(sessions.values.map { it.state.toJson() }).toString())
        // Kilojoin v6: a pool this phone runs acknowledges votes and outputs only once they are kept: on disk first.
        // So is a v6 member's own signature: once the relay may have it, the coins stay reserved even after a crash.
        if (sessions.values.any { it.state.terms.v6 && !it.done && (it.state.creator || it.state.signedAt > 0) }) prefs.flush()
        keepPooledScripts(zpub)
    }

    /** The rounds shown again now (after FREE MY COIN). */
    fun publishNow() = publish()

    /** Rounds already kept for the movement chips (MovementTags.Registry mark and markDest), once per run. */
    private val destMarked = HashSet<String>()

    private fun publish() {
        _state.update { it.copy(rounds = sessions.values.map { s -> s.state }.sortedByDescending { s -> s.created }, rev = it.rev + 1) }
        sessions.values.forEach { keepRound(it.state) }
    }

    /**
     * 1.8.9: a round's transaction, kept for the movement chips (POOL) after the round is removed (the
     * registry is this phone's record of its past rounds); 1.8.10: and where it paid (its equal outputs:
     * this phone's wallets or a payment's recipients). 1.8.12 (Kilombino TG 20335): from the moment its
     * txid is known (the session saves it), not only when the list is next drawn. Once per round and run.
     */
    private fun keepRound(st: PoolSession.State) {
        val id = st.txid ?: return
        if (!destMarked.add(id)) return
        runCatching {
            com.kilombino.kilowallet.core.wallet.MovementTags.Registry.mark(com.kilombino.kilowallet.core.wallet.MovementTags.POOL, listOf(id))
            com.kilombino.kilowallet.core.wallet.MovementTags.Registry.markDest(id,
                st.mixScripts.map { com.kilombino.kilowallet.core.crypto.Address.electrumScriptHash(it) })
        }
    }

    /** The equal outputs of rounds that went out, kept for good: a coin from a pool is marked as such. */
    private fun keepPooledScripts(zpub: String) {
        val kept = prefs.get(kPooled(zpub))?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        val live = sessions.values.map { it.state }
            .filter { it.phase == PoolSession.Phase.BROADCAST || it.phase == PoolSession.Phase.CONFIRMED }
            .filter { prefs.get(kDest(it.key))?.startsWith("PAY") != true }
            .flatMap { st -> st.mixScripts.map { it.toHex() } }
        val all = kept + live
        if (all.size != kept.size) prefs.put(kPooled(zpub), all.joinToString(","))
    }

    /** Whether [u] came out of a round of this wallet, or its transaction has a round's shape (asked once). */
    fun isPooled(u: SpendableUtxo): Boolean {
        val zpub = loadedFor ?: return false
        val script = runCatching { coinScript(zpub, u).toHex() }.getOrNull() ?: return false
        if (prefs.get(kPooled(zpub))?.split(',')?.contains(script) == true) return true
        return prefs.get("kilojoin.tx.${u.txid}:${u.vout}") == "1"
    }

    /** Asks the server about coins not yet known as from a pool or not (once per coin). */
    suspend fun learnPooled(coins: List<SpendableUtxo>) {
        val ask = coins.filter { !isPooled(it) && prefs.get("kilojoin.tx.${it.txid}:${it.vout}") == null }
        if (ask.isEmpty()) return
        withContext(ioDispatcher) {
            runCatching {
                electrum { c -> for (u in ask) runCatching { prefs.put("kilojoin.tx.${u.txid}:${u.vout}", if (PooledCoins.looksPooled(c.transaction(u.txid), u.vout)) "1" else "0") } }
            }
        }
    }

    // ------------------------------------------------------------------ the environment of a round

    private fun <T> electrum(f: (ElectrumClient) -> T): T {
        val s = wallet()
        val c = ElectrumClient(s.endpoint, s.pinned, platform.transports)
        try { c.connect(); return f(c) } finally { c.close() }
    }

    private fun env(st: PoolSession.State): PoolSession.Env = object : PoolSession.Env {
        override fun coinUnspent(coin: PoolTx.Coin): Boolean = electrum { c ->
            c.listUnspent(Address.electrumScriptHash(coin.script)).any { it.txid == coin.txid && it.vout == coin.vout && it.value == coin.value }
        }
        override fun broadcast(rawHex: String): String = electrum { it.broadcast(rawHex) }
        override fun confirmations(txid: String): Int? = electrum { c ->
            // Our first output's address sees the transaction (the recipient's, for a payment's creator).
            val h = c.history(Address.electrumScriptHash(st.mixScript)).firstOrNull { it.txid == txid } ?: return@electrum null
            if (h.height <= 0) 0 else c.blockHeight() - h.height + 1
        }
        override fun conflictDepth(coin: PoolTx.Coin, roundTxid: String): Int? = runCatching { electrum { c ->
            // The coin's address sees the transaction that spends it: the one, other than the round's, that has it as an input.
            for (h in c.history(Address.electrumScriptHash(coin.script))) {
                if (h.txid == coin.txid || h.txid == roundTxid) continue
                val tx = com.kilombino.kilowallet.core.crypto.TxParse.parse(c.transaction(h.txid))
                if (tx.inputs.any { it.txid == coin.txid && it.vout == coin.vout })
                    return@electrum if (h.height <= 0) 0 else c.blockHeight() - h.height + 1
            }
            null
        } }.getOrNull()
        override fun save(state: PoolSession.State) {
            // Left on purpose: nothing to keep, and the pool shows in the open list again.
            if (state.phase == PoolSession.Phase.ABORTED && state.reason == PoolSession.LEFT_BY_CHOICE) {
                val gone = sessions[state.key]
                if (gone != null) {
                    sessions = sessions - state.key
                    scope.launch { runCatching { gone.dispose() } }
                }
            }
            persist()
            scope.launch { keepRound(state) }
        }
        // This phone's seats in the pool are one person: read from the map, never through a session's lock.
        override fun ownSeats(poolId: String): Set<String> =
            sessions.values.map { it.state }.filter { it.poolId == poolId }.mapNotNull { it.token?.let { t -> Protocol.tokenHash(t) } }.toSet()
        override fun event(e: PoolSession.Event) {
            scope.launch {
                publish()
                if (e is PoolSession.Event.Broadcast || e is PoolSession.Event.Confirmed || e is PoolSession.Event.Aborted) onRoundDone()
            }
        }
    }

    // ------------------------------------------------------------------ the open pools

    fun setEnabled(on: Boolean) {
        prefs.put(K_ENABLED, if (on) "1" else null)
        _state.update { it.copy(enabled = on) }
        if (on) refreshPools()
    }

    /** Open pools on the relay right now: this chain's, of a type this wallet holds, not test pools, not expired, newest first. */
    fun refreshPools() {
        if (demo || _state.value.loading) return
        _state.update { it.copy(loading = true) }
        scope.launch {
            val r = runCatching { withContext(ioDispatcher) { fetchPools() } }
            _state.update { s ->
                s.copy(loading = false, open = r.getOrNull() ?: s.open,
                    relayError = r.exceptionOrNull()?.let { I18n.tr("Could not reach the relay: ") + (it.message ?: "") })
            }
        }
    }

    // Only the pools heard from lately: an open pool is re-announced every 10 minutes and listed for 35, so
    // twice that is every pool there is. Three days' worth (hundreds of announcements, each signature
    // checked here) only made the list slow.
    /** Screenshot runs: the open pools the relay lists now (how many). */
    suspend fun countPoolsNow(): String = fetchPools().size.toString() + " pool(s)"

    private suspend fun fetchPools(sinceSeconds: Long = 2 * Protocol.STALE_AFTER): List<Protocol.Terms> {
        val found = HashMap<String, Protocol.Terms>()
        val lock = kotlinx.coroutines.sync.Mutex()
        val r = com.kilombino.kilowallet.core.kilojoin.RelayPool(Protocol.relays(), platform.sockets, { _, ev ->
            Protocol.Terms.parse(ev)?.let { t ->
                lock.lock()
                try {
                    val old = found[t.id]
                    if (old == null || old.createdAt < t.createdAt) found[t.id] = t
                } finally { lock.unlock() }
            }
        })
        try {
            r.connect()
            r.subscribe("pools", listOf(com.kilombino.kilowallet.core.kilojoin.poolsFilter(NostrEvent.nowSeconds() - sinceSeconds)))
        } finally { r.close() }
        val now = NostrEvent.nowSeconds()
        val taproot = wallet().taprootXpub != null
        lock.lock()
        val all = try { found.values.toList() } finally { lock.unlock() }
        return all.filter {
            it.state == "open" && it.expiresAt > now && it.peers < it.maxPeers && now - it.createdAt < Protocol.STALE_AFTER &&
                (it.script == PoolType.P2WPKH || (it.script == PoolType.P2TR && taproot)) && !Protocol.isTest(it)
        }.sortedByDescending { it.createdAt }
    }

    // ------------------------------------------------------------------ coins and addresses

    /**
     * Outpoints of rounds being built (outputs handed in, signatures asked): a normal send must leave them alone. A round
     * sent but not seen (its broadcast failed, or it was reorged out) holds them too until it confirms 6 deep or is given up.
     */
    fun lockedOutpoints(): Set<String> = sessions.values.filter { !it.done && it.state.phase in
        setOf(PoolSession.Phase.CLOSING, PoolSession.Phase.SIGNING, PoolSession.Phase.BROADCAST) &&
        // A round the user freed by hand (1.7.3) no longer holds them: see [PoolSession.release].
        !(it.state.phase == PoolSession.Phase.SIGNING && it.freed) }
        .flatMap { s -> s.state.seat.coins.map { it.outpoint } }.toSet()

    /** Coins seated in a pool that has not started its round, outpoint → seat key: spendable, at the cost of the seat. */
    fun waitingOutpoints(): Map<String, String> = sessions.values
        .filter { !it.done && it.state.phase in setOf(PoolSession.Phase.JOINING, PoolSession.Phase.OPEN, PoolSession.Phase.VOTING) }
        .flatMap { s -> s.state.seat.coins.map { it.outpoint to s.state.key } }.toMap()

    /**
     * This wallet's transaction [txid] just spent [outpoints]: a freed round holding one of them shows releasing
     * until that spend is 6 deep (Android 1.8.0, [PoolSession.noteRelease]).
     */
    fun noteSpent(outpoints: Collection<String>, txid: String) {
        val set = outpoints.toSet()
        sessions.values.filter { s -> s.state.freedAt > 0 && s.state.phase == PoolSession.Phase.SIGNING &&
            s.state.seat.coins.any { it.outpoint in set } }
            .forEach { s -> scope.launch { runCatching { s.noteRelease(txid) }; publish() } }
    }

    /** A normal send spent these coins: give up their seats (the others are told). */
    fun leaveFor(outpoints: Collection<String>) {
        val w = waitingOutpoints()
        val ids = outpoints.mapNotNull { w[it] }.toSet()
        for (id in ids) sessions[id]?.let { s -> scope.launch { runCatching { s.leave() } } }
    }

    /** Scripts every seat still counts on (equal outputs and change), so no payment hands them out. */
    fun reservedScripts(): Set<List<Byte>> = sessions.values.map { it.state }.filter { it.keepsMixScripts }.flatMap { st -> st.mixScripts + listOfNotNull(st.seat.changeScript) }.map { it.toList() }.toSet()

    /** The pool type of a coin of this wallet: its Taproot account's, or native SegWit. */
    private fun typeOf(u: SpendableUtxo): PoolType = if (u.type == ScriptType.P2TR) PoolType.P2TR else PoolType.P2WPKH

    /** This wallet's account for pools of [type]: the zpub, or the Taproot account's key. */
    private fun account(zpub: String, type: PoolType) =
        if (type == PoolType.P2TR) Bip32.parseExtendedPubKey(wallet().taprootXpub ?: error("Taproot is not turned on in this wallet."))
        else Bip32.parseExtendedPubKey(zpub)

    private fun coinScript(zpub: String, u: SpendableUtxo): ByteArray =
        Address.scriptPubKey(Bip32.derivePath(account(zpub, typeOf(u)), u.chainIndex, u.index).pubkey(), PoolTx.scriptType(typeOf(u)))

    /** Confirmed coins not seated in another round, biggest first: of [type] only, or all with null. */
    suspend fun poolCoins(type: PoolType? = null): List<SpendableUtxo> {
        val seated = waitingOutpoints().keys + lockedOutpoints() + externalLocked()
        val coins = gatherCoins().filter { it.height > 0 && "${it.txid}:${it.vout}" !in seated && (type == null || typeOf(it) == type) }
            .sortedByDescending { it.value }
        runCatching { learnPooled(coins) }
        return coins
    }

    /** Fresh receive indexes of this wallet for [n] equal outputs: past the last used one, none a seat holds. */
    private fun freshReceive(zpub: String, n: Int, type: PoolType = PoolType.P2WPKH): List<ByteArray> {
        val s = wallet()
        val acct = account(zpub, type)
        val held = reservedScripts() + externalScripts()
        val tr = type == PoolType.P2TR
        var i = s.rows.filter { it.chainIndex == 0 && it.isUsed && (it.type == ScriptType.P2TR) == tr }.maxOfOrNull { it.index }?.plus(1) ?: 0
        val out = mutableListOf<ByteArray>()
        while (out.size < n) {
            val sp = Address.scriptPubKey(Bip32.derivePath(acct, 0, i).pubkey(), PoolTx.scriptType(type))
            if (sp.toList() !in held) out += sp
            i++
        }
        return out
    }

    /** A fresh change address of this wallet that no seat holds. */
    private fun freshChange(zpub: String, type: PoolType = PoolType.P2WPKH): ByteArray {
        val s = wallet()
        val acct = account(zpub, type)
        val held = reservedScripts() + externalScripts()
        val tr = type == PoolType.P2TR
        var i = s.rows.filter { it.chainIndex == 1 && (it.type == ScriptType.P2TR) == tr }.maxOfOrNull { it.index }?.plus(1) ?: 0
        while (true) {
            val sp = Address.scriptPubKey(Bip32.derivePath(acct, 1, i).pubkey(), PoolTx.scriptType(type))
            if (sp.toList() !in held) return sp
            i++
        }
    }

    /** [n] unused receive addresses of the watch-only key, asked to the server (network). */
    private fun watchScripts(n: Int): List<ByteArray> {
        val key = _state.value.watchKey ?: error("There is no watch-only key set for equal outputs.")
        val acct = Bip32.parseExtendedPubKey(key)
        require(acct.scriptType == ScriptType.P2WPKH) { "The watch-only key must be of native SegWit (bc1q) addresses." }
        val derive = { i: Int -> Address.scriptPubKey(Bip32.derivePath(acct, 0, i).pubkey(), ScriptType.P2WPKH) }
        val held = reservedScripts()
        return electrum { c ->
            PoolAddresses.pickUnusedIndexes(n, 0, held, derive) { sp -> c.history(Address.electrumScriptHash(sp)).isNotEmpty() }
        }.map(derive)
    }

    /**
     * [n] unused receive addresses of the JoinMarket wallet's first jar (Apricot), asked to the
     * server (Android's Destination.JAM): only for a native SegWit pool, its outputs look the same.
     */
    private fun jamScripts(n: Int): List<ByteArray> {
        val e = JamModel.load(prefs)?.takeIf { it.network == com.kilombino.kilowallet.core.jam.JoinMarket.MAINNET }
            ?: error("There is no JoinMarket wallet watched on this phone.")
        val acct = com.kilombino.kilowallet.core.jam.JoinMarket.parseKey(e.xpubs[0])
        val derive = { i: Int -> Address.scriptPubKey(Bip32.derivePath(acct, 0, i).pubkey(), ScriptType.P2WPKH) }
        val held = reservedScripts()
        return electrum { c ->
            PoolAddresses.pickUnusedIndexes(n, 0, held, derive) { sp -> c.history(Address.electrumScriptHash(sp)).isNotEmpty() }
        }.map(derive)
    }

    /** A JoinMarket wallet is watched here (mainnet): its Apricot jar can take a native SegWit pool's outputs. */
    fun jamAvailable(): Boolean = JamModel.load(prefs)?.network == com.kilombino.kilowallet.core.jam.JoinMarket.MAINNET

    /** Set (or clear, with null) the watch-only key equal outputs may go to. Returns an error message, or null. */
    fun setWatchKey(key: String?): String? {
        val zpub = loadedFor ?: wallet().zpub ?: return "No wallet."
        if (key == null) { prefs.put(kWatch(zpub), null); _state.update { it.copy(watchKey = null) }; return null }
        val k = key.filterNot { it.isWhitespace() }
        val parsed = runCatching { Bip32.parseExtendedPubKey(k) }.getOrElse { return it.message ?: "Not a valid key." }
        if (parsed.scriptType != ScriptType.P2WPKH) return "The watch-only key must be a zpub (native SegWit, bc1q): a pool's outputs are all of one type."
        if (k == zpub) return "That is this wallet's own key: its equal outputs come here anyway."
        prefs.put(kWatch(zpub), k)
        _state.update { it.copy(watchKey = k) }
        return null
    }

    /** Where [poolId]'s equal outputs go, as noted on this phone when it began. */
    fun destOf(key: String): PoolDest = prefs.get(kDest(key))?.substringBefore('|')?.let { n -> PoolDest.entries.firstOrNull { it.name == n } } ?: PoolDest.HOT

    /** The addresses of [st]'s own outputs, for its card. */
    fun outputAddresses(st: PoolSession.State): List<String> = st.mixScripts.map { Address.fromScriptPubKey(it) ?: it.toHex() }

    // ------------------------------------------------------------------ keys

    private suspend fun unlock(reason: String): Pair<List<String>, String> {
        val (secret, err) = suspendCancellableCoroutine<Pair<String?, String?>> { c -> platform.seeds.load(reason) { s, e -> c.resume(s to e) } }
        if (secret == null) error(err ?: "Not unlocked.")
        return decodeSecret(secret)
    }

    /** The private keys of [paths] from the words, each checked against this wallet's public key. */
    /**
     * The private keys of [paths] from the words, each checked against this wallet's public key. The seed,
     * the master and every node are wiped whatever happens; on a failure, so are the keys made so far.
     */
    private fun keysFor(words: Pair<List<String>, String>, zpub: String, paths: List<String>, pubs: List<ByteArray>): List<ByteArray> {
        val seed = Bip39.toSeed(words.first, words.second)
        val keys = ArrayList<ByteArray>(paths.size)
        try {
            val master = Bip32Priv.fromSeed(seed)
            try {
                paths.forEachIndexed { i, p ->
                    val node = Bip32Priv.derivePath(master, p)
                    try {
                        check(node.publicKey().contentEquals(pubs[i])) { "These recovery words do not belong to this wallet. Nothing was signed." }
                        keys += node.keyBytes()
                    } finally { node.wipe() }
                }
                return keys
            } finally { master.wipe() }
        } catch (e: Throwable) {
            keys.forEach { it.fill(0) }
            throw e
        } finally { seed.fill(0) }
    }

    private fun pathOf(u: SpendableUtxo) = (if (typeOf(u) == PoolType.P2TR) "m/86'" else "m/84'") + "/0'/0'/${u.chainIndex}/${u.index}"

    /** For Taproot the coin's key is its BIP-86 internal key; the pool sees the tweaked one in its script. */
    private fun poolCoin(zpub: String, u: SpendableUtxo): PoolTx.Coin =
        PoolTx.Coin(u.txid, u.vout, u.value, Bip32.derivePath(account(zpub, typeOf(u)), u.chainIndex, u.index).pubkey(), typeOf(u))

    /** The one pool type of [coins] (a round never mixes types: it would point at their owner). */
    private fun typeOfAll(coins: List<SpendableUtxo>): PoolType {
        val types = coins.map(::typeOf).toSet()
        require(types.size == 1) { "all the coins of a seat must be of one address type" }
        return types.first()
    }

    private fun add(st: PoolSession.State, dest: PoolDest, note: String = "") {
        val s = PoolSession(env(st), st, platform.sockets)
        sessions = sessions + (st.key to s)
        prefs.put(kDest(st.key), dest.name + "|" + note)
        persist(); publish()
        if (!demo) s.start()
    }

    private fun run(busy: String, reason: String, done: (Boolean) -> Unit = {}, work: suspend (Pair<List<String>, String>) -> Unit) {
        scope.launch {
            val r = runCatching {
                val words = unlock(reason)
                _state.update { it.copy(busy = busy) }
                work(words)
            }
            _state.update { it.copy(busy = null, message = r.exceptionOrNull()?.let { e -> e.message ?: "failed" }) }
            done(r.isSuccess)
        }
    }

    /** Join [t] with [coins]: one unlock proves we own them; nothing is signed for the round yet. */
    fun join(t: Protocol.Terms, coins: List<SpendableUtxo>, dest: PoolDest, password: String?, done: (Boolean) -> Unit) {
        val zpub = wallet().zpub ?: return
        run(I18n.tr("Proving you own the coins and asking to join…"), I18n.tr("Unlock to join the pool with your coins"), done) { words ->
            require(typeOfAll(coins) == t.script) { "these coins are not of the pool's address type" }
            require(dest != PoolDest.WATCH || t.script == PoolType.P2WPKH) { "A Taproot pool's outputs go to this wallet: the watch-only key is native SegWit." }
            require(dest != PoolDest.JAM || t.script == PoolType.P2WPKH) { "A Taproot pool's outputs go to this wallet: JoinMarket's jars are native SegWit." }
            val seated = sessions.values.filter { !it.done }.flatMap { s -> s.state.seat.coins.map { it.outpoint } }.toSet()
            require(coins.none { "${it.txid}:${it.vout}" in seated }) { "that coin already has a seat" }
            verifyCoins(coins)
            val mix = withContext(ioDispatcher) {
                when (dest) { PoolDest.WATCH -> watchScripts(t.outputs); PoolDest.JAM -> jamScripts(t.outputs); else -> freshReceive(zpub, t.outputs, t.script) }
            }
            val pcs = coins.map { poolCoin(zpub, it) }
            val keys = withContext(Dispatchers.Default) { keysFor(words, zpub, coins.map(::pathOf), pcs.map { it.pubkey }) }
            // A pool this phone already has a seat in gets another one: one more member, with its own join key
            // and connection, joining after a random wait so the two don't show up together (Android 1.3.3).
            val seatId = newSeatId(t.id)
            val wait = if (seatId.isEmpty()) 0L else NostrEvent.nowSeconds() + extraSeatDelay()
            val st = try {
                withContext(Dispatchers.Default) {
                    PoolSession.newState(t, false, null, pcs, keys, coins.map(::pathOf), mix, freshChange(zpub, t.script), password?.ifEmpty { null },
                        seatId = seatId, joinAfter = wait)
                }
            } finally { keys.forEach { it.fill(0) } }
            add(st, dest, when (dest) { PoolDest.WATCH -> _state.value.watchKey?.take(12) ?: ""; PoolDest.JAM -> "JoinMarket · Apricot"; else -> "" })
        }
    }

    /**
     * Open a pool with [coins] as the first seat: [amount] per equal output, [outputs] each. With
     * [pay], a payment: its recipients get the outputs (equal amounts, v4) or their own amounts (v5).
     */
    fun create(amount: Long, rate: Double, minPeers: Int, maxPeers: Int, hours: Int, maxInputs: Int, outputs: Int, password: String?,
               coins: List<SpendableUtxo>, dest: PoolDest, pay: PoolPayRequest?,
               /** Kilojoin v6: asynchronous rounds (longer windows, every answer acknowledged); this phone runs it. */
               async: Boolean = false, done: (Boolean) -> Unit) {
        val zpub = wallet().zpub ?: return
        run(I18n.tr("Making the pool's keys and announcing it…"), I18n.tr("Unlock to put your coins in the pool"), done) { words ->
            val type = typeOfAll(coins)
            require(dest != PoolDest.WATCH || type == PoolType.P2WPKH) { "A Taproot pool's outputs go to this wallet: the watch-only key is native SegWit." }
            require(dest != PoolDest.JAM || type == PoolType.P2WPKH) { "A Taproot pool's outputs go to this wallet: JoinMarket's jars are native SegWit." }
            verifyCoins(coins)
            val check = pay?.let { PoolPayment.check(it.recipients, taprootOk = wallet().taprootXpub != null) }
            require(check == null || check.any) { check?.reason ?: "" }
            require(check == null || check.type == type) { "The coins and the recipients' addresses must be of the same type." }
            val payments = if (check != null && !check.ok) check.amounts else emptyList()
            val mix = when {
                check != null -> check.scripts
                dest == PoolDest.WATCH -> withContext(ioDispatcher) { watchScripts(outputs) }
                dest == PoolDest.JAM -> withContext(ioDispatcher) { jamScripts(outputs) }
                else -> freshReceive(zpub, outputs, type)
            }
            val pcs = coins.map { poolCoin(zpub, it) }
            val keys = withContext(Dispatchers.Default) { keysFor(words, zpub, coins.map(::pathOf), pcs.map { it.pubkey }) }
            val st = try {
                withContext(Dispatchers.Default) {
                    val np = PoolSession.newPool(amount, rate, maxPeers, hours, minPeers, !password.isNullOrEmpty(), type,
                        maxInputs, v3 = true, outputs = outputs, payments = payments, async = async)
                    PoolSession.newState(np.terms, true, np.secret, pcs, keys, coins.map(::pathOf), mix, freshChange(zpub, type),
                        password?.ifEmpty { null }, np.creatorSecret, np.blindPriv)
                }
            } finally { keys.forEach { it.fill(0) } }
            add(st, if (check != null) PoolDest.PAY else dest, when {
                check != null -> pay!!.recipients.joinToString(",") { it.first }
                dest == PoolDest.WATCH -> _state.value.watchKey?.take(12) ?: ""
                dest == PoolDest.JAM -> "JoinMarket · Apricot"
                else -> ""
            })
            if (pay != null) _state.update { it.copy(pay = null) }
        }
    }

    /** A round by its seat's key ([PoolSession.State.key]). */
    fun session(key: String): PoolSession? = sessions[key]

    /** The people in [st]'s pool as this phone sees them: its own seats count as one. */
    fun people(st: PoolSession.State): Int {
        val list = if (st.round.isNotEmpty() && st.phase !in setOf(PoolSession.Phase.OPEN, PoolSession.Phase.VOTING)) st.round else st.seats
        val own = sessions.values.map { it.state }.filter { it.poolId == st.poolId }.mapNotNull { it.token?.let { t -> Protocol.tokenHash(t) } }.toSet()
        return PoolSession.distinctPeople(list.map { it.tokenHash }, own)
    }

    /** Pools a live seat of this phone is in. */
    fun busyPools(): Set<String> = sessions.values.filter { !it.done }.map { it.state.poolId }.toSet()

    /** The seat id of a new seat in [poolId]: "" while this phone has no live seat in it, a fresh random one otherwise. */
    private fun newSeatId(poolId: String): String {
        val taken = sessions.filter { !it.value.done }.keys
        if (poolId !in taken) return ""
        while (true) {
            val id = com.kilombino.kilowallet.core.platform.secureRandomBytes(4).toHex()
            if (PoolSession.State.keyOf(poolId, id) !in taken) return id
        }
    }

    /** The random wait before another seat joins a pool this phone is already in: 20 to 90 seconds. */
    private fun extraSeatDelay(): Long = 20L + (com.kilombino.kilowallet.core.platform.secureRandomBytes(1)[0].toInt() and 0xFF) % 71

    /** The user looked at what was checked and signs: one unlock for the keys of our coins in the round. */
    /** [shownTxid]: the transaction the review showed; signing is refused if the round's is another one by then. */
    fun sign(key: String, shownTxid: String? = null) {
        val s = sessions[key] ?: return
        val zpub = wallet().zpub ?: return
        run(I18n.tr("Signing your inputs…"), I18n.tr("Unlock to sign your coins in the round")) { words ->
            val st = s.state
            val keys = withContext(Dispatchers.Default) { keysFor(words, zpub, st.coinPaths, st.seat.coins.map { it.pubkey }) }
            try { s.sign(keys, shownTxid) } finally { keys.forEach { it.fill(0) } }
            // Our signature may be on the relay now: on disk at once, as a creator's acknowledgments are.
            if (st.terms.v6) prefs.flush()
        }
    }

    private fun act(key: String, f: suspend (PoolSession) -> Unit) {
        val s = sessions[key] ?: return
        scope.launch {
            val r = runCatching { withContext(ioDispatcher) { f(s) } }
            r.exceptionOrNull()?.let { e -> _state.update { it.copy(message = e.message ?: "failed") } }
            publish()
        }
    }

    fun requestClose(key: String) = act(key) { it.requestClose() }
    fun vote(key: String, yes: Boolean) = act(key) { it.vote(yes) }
    fun leave(key: String) = act(key) { it.leave() }

    /** Forget a finished round. */
    fun remove(key: String) {
        sessions[key]?.dispose()
        sessions = sessions - key
        persist(); publish()
    }

    fun removeFinished() = _state.value.rounds.filter { it.done }.forEach { remove(it.key) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    /** A payment from SEND, waiting for its pool to be opened. */
    fun startPayment(p: PoolPayRequest?) = _state.update { it.copy(pay = p) }

    // ------------------------------------------------------------------ demo (CI screenshots only)

    /** Throwaway pools and rounds for the screenshot run: nothing goes to the relay or the server. */
    internal fun setUpDemo(screen: String, words: List<String>) {
        val zpub = wallet().zpub ?: return
        loadedFor = zpub
        _state.update { it.copy(enabled = true) }
        val now = NostrEvent.nowSeconds()
        // One pool's keys for all of them (made-up pools: only their terms are shown).
        val base = PoolSession.newPool(50_000, 2.0, 5, 6, now = now - 1800)
        fun terms(amount: Long, outputs: Int, peers: Int, rate: Double, payments: List<Long> = emptyList(), private: Boolean = false) =
            base.terms.copy(id = Hashes.sha256("demo$amount$outputs".encodeToByteArray()).toHex().take(16), amount = amount, outputs = outputs,
                peers = peers, feeRate = rate, payments = payments, private = private, createdAt = now - 600,
                version = if (payments.isNotEmpty()) Protocol.V5 else if (outputs > 1) Protocol.V4 else Protocol.V3)
        // A Kilojoin v6 pool (asynchronous rounds), with the longest windows.
        val v6 = terms(200_000, 1, 2, 2.0).let { it.copy(id = it.id.reversed(), version = Protocol.V6, async = Protocol.Async.longest(it.expiresAt)) }
        val open = listOf(terms(100_000, 1, 2, 2.0), v6, terms(50_000, 2, 3, 1.0), terms(25_000, 2, 1, 3.0, listOf(20_000, 30_000)),
            terms(1_000_000, 1, 1, 1.0, private = true))
        _state.update { it.copy(open = open) }
        if (screen == "pool-round" || screen == "pools" || screen == "pool-history" || screen == "pool-v6") {
            val seed = Bip39.toSeed(words, "")
            val master = Bip32Priv.fromSeed(seed)
            fun k(c: Int, i: Int) = Bip32Priv.derivePath(master, "m/84'/0'/0'/$c/$i").keyBytes()
            val np = base
            val ours = PoolTx.Coin("4f".repeat(32), 0, 61_234, com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(0, 0)))
            val st = PoolSession.newState(np.terms, false, null, listOf(ours), listOf(k(0, 0)), listOf("m/84'/0'/0'/0/0"),
                listOf(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(0, 3)), ScriptType.P2WPKH)),
                Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(1, 2)), ScriptType.P2WPKH))
            st.token = "demo"; st.poolSecret = np.secret
            val me = st.seat.copy(tokenHash = Protocol.tokenHash("demo"))
            val other = Protocol.Seat(Protocol.tokenHash("x"), listOf(PoolTx.Coin("6a".repeat(32), 1, 50_000 + PoolTx.feeShare(2.0, false),
                com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-other".encodeToByteArray())))), null, 0)
            val third = Protocol.Seat(Protocol.tokenHash("y"), listOf(PoolTx.Coin("7b".repeat(32), 2, 80_000,
                com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-third".encodeToByteArray())))),
                Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-third-change".encodeToByteArray())), ScriptType.P2WPKH),
                PoolTx.change(80_000, 50_000, 2.0)!!)
            st.seats = mutableListOf(me, other, third); st.round = mutableListOf(me, other, third)
            if (screen == "pool-round") {
                st.outputs.add(st.mixScript.toHex())
                st.outputs.add(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-o1".encodeToByteArray())), ScriptType.P2WPKH).toHex())
                st.outputs.add(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-o2".encodeToByteArray())), ScriptType.P2WPKH).toHex())
                st.phase = PoolSession.Phase.SIGNING; st.phaseDeadline = now + 17 * 60
            } else if (screen == "pool-history") {
                // A round that went out and confirmed, as HISTORY shows it.
                st.phase = PoolSession.Phase.CONFIRMED; st.txid = "ab".repeat(32)
                st.sentAt = now - 5400; st.endedAt = now - 4800
            } else st.phase = PoolSession.Phase.OPEN
            val all = mutableListOf(st)
            if (screen == "pool-v6") {
                // Kilojoin v6: a vote whose yes the creator recorded, a round signed and held past its time, and a v3
                // round sent and 3 blocks deep (confirmed only at 6).
                st.phase = PoolSession.Phase.CONFIRMED; all.clear()
                fun v6State(c: Int, i: Int, coin: String, at: Long, pool: Protocol.Terms = v6): PoolSession.State {
                    val t = pool.copy(id = Hashes.sha256("demo-v6-$coin".encodeToByteArray()).toHex().take(16))
                    val key = k(c, i)
                    val mine = PoolTx.Coin(coin.repeat(32), 0, 230_000, com.kilombino.kilowallet.core.crypto.Ec.publicKey(key))
                    return PoolSession.newState(t, false, null, listOf(mine), listOf(key), listOf("m/84'/0'/0'/$c/$i"),
                        listOf(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(0, i + 7)), ScriptType.P2WPKH)),
                        Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(1, i + 7)), ScriptType.P2WPKH)).also { x ->
                        x.token = "demo$coin"; x.poolSecret = np.secret
                        val me = x.seat.copy(tokenHash = Protocol.tokenHash("demo$coin"))
                        x.seats = mutableListOf(me, other, third); x.round = mutableListOf(me, other, third)
                        x.voteDeadline = at
                    }
                }
                val voting = v6State(0, 1, "8c", now + 41 * 60).apply {
                    phase = PoolSession.Phase.VOTING; round.clear(); voteId = "v6demo"; voteBy = Protocol.tokenHash("x")
                    votedOn = "v6demo"; voteAcked = "v6demo"; voteN = 1
                }
                val held = v6State(0, 2, "9d", 0).apply {
                    phase = PoolSession.Phase.SIGNING; phaseDeadline = now - 25 * 60; signedAt = now - 2 * 3600
                    sigs[seat.coin.outpoint] = "30".repeat(36); postedSig = true
                    reason = "signed, waiting: the others' signatures, or a coin moving"
                }
                val sent = v6State(0, 3, "ae", 0, base.terms).apply { phase = PoolSession.Phase.BROADCAST; txid = "cd".repeat(32); sentAt = now - 1800; confs = 3 }
                all += listOf(voting, held, sent)
            }
            master.wipe()
            sessions = all.associate { it.key to PoolSession(env(it), it, platform.sockets) }
            publish()
        }
        if (screen == "pool-pay") _state.update { it.copy(pay = PoolPayRequest(listOf(
            "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq" to 30_000L,
            "bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g" to 45_000L), 2.0)) }
    }

    private companion object {
        const val K_ENABLED = "kilojoin.enabled"
    }
}

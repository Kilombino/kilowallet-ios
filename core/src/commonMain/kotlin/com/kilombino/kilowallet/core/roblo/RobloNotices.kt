package com.kilombino.kilowallet.core.roblo

import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.kilojoin.Nip44
import com.kilombino.kilowallet.core.kilojoin.NostrEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The coordinator's notices to a robot (Android's `roblo/GiftWrap.kt`): NIP-17 private messages,
 * NIP-59 gift-wrapped. A kind-1059 wrap holds, NIP-44 encrypted to the robot, a kind-13 seal signed
 * by the coordinator, which holds the unsigned kind-14 rumor: the notice's text and its tags
 * (order_id "kilobot/24", action "1" when the robot has to do something).
 */
object GiftWrap {
    data class Rumor(val id: String, val pubkey: String, val createdAt: Long, val kind: Int, val tags: List<List<String>>, val content: String) {
        fun tag(name: String): String? = tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)
    }

    fun unwrap(wrap: JsonObject, robotSecret: ByteArray): Rumor? = runCatching {
        if ((wrap["kind"] as? JsonPrimitive)?.intOrNull != 1059) return null
        val w = NostrEvent.parse(wrap)
        if (!w.verify()) return null
        val sealJson = Nip44.decrypt(w.content, Nip44.conversationKey(robotSecret, Hashes.hexToBytes(w.pubkey))) ?: return null
        val seal = NostrEvent.parse(Json.parseToJsonElement(sealJson).jsonObject)
        if (seal.kind != 13 || !seal.verify()) return null
        val rumorJson = Nip44.decrypt(seal.content, Nip44.conversationKey(robotSecret, Hashes.hexToBytes(seal.pubkey))) ?: return null
        val r = Json.parseToJsonElement(rumorJson).jsonObject
        val pub = r["pubkey"]!!.jsonPrimitive.content
        if (pub != seal.pubkey) return null
        val tags = r["tags"]!!.jsonArray.map { t -> t.jsonArray.map { it.jsonPrimitive.content } }
        val createdAt = r["created_at"]!!.jsonPrimitive.longOrNull!!
        val kind = r["kind"]!!.jsonPrimitive.intOrNull!!
        val content = r["content"]!!.jsonPrimitive.content
        // A rumor's id is not signed but must still be its hash: it names the notice for the dedup.
        val id = NostrEvent.hash(pub, createdAt, kind, tags, content).toHex()
        r["id"]?.jsonPrimitive?.contentOrNull?.let { if (it != id) return null }
        Rumor(id, pub, createdAt, kind, tags, content)
    }.getOrNull()

    /** A wrap as a coordinator makes it (tests and the lab). */
    fun wrap(coordinatorSecret: ByteArray, robotPub: String, content: String, tags: List<List<String>>, createdAt: Long): JsonObject {
        val coordPub = NostrEvent.pubOf(coordinatorSecret)
        val rumor = buildJsonObject {
            put("pubkey", coordPub); put("created_at", createdAt); put("kind", 14)
            put("tags", buildJsonArray { tags.forEach { t -> add(buildJsonArray { t.forEach { add(JsonPrimitive(it)) } }) } })
            put("content", content)
        }
        val seal = NostrEvent.sign(coordinatorSecret, 13, emptyList(),
            Nip44.encrypt(rumor.toString(), Nip44.conversationKey(coordinatorSecret, Hashes.hexToBytes(robotPub))), createdAt)
        val eph = NostrEvent.newSecret()
        return NostrEvent.sign(eph, 1059, listOf(listOf("p", robotPub)),
            Nip44.encrypt(seal.toJson().toString(), Nip44.conversationKey(eph, Hashes.hexToBytes(robotPub))), createdAt).toJson()
    }
}

/**
 * What the watcher reads from the client's storage (Android's `roblo/RobloGarage.kt`): the robots
 * of "garage_slots", the coordinators' nostr keys and relays. A robot's nostr key is the client's:
 * SHA-256(SHA-512(token)), checked against the public key the client saved with it.
 */
object RobloGarage {
    class Robot(val pubkey: String, val secret: ByteArray, val hashId: String, val active: Order?)

    data class Order(val shortAlias: String, val id: Long, val status: Int, val onchain: Boolean, val pendingOnchain: Boolean) {
        val path get() = "$shortAlias/$id"
    }

    /** Statuses in which the coordinator may need the robot soon. */
    val LIVE_STATUSES = setOf(0, 1, 3, 6, 7, 8, 9, 10, 11, 16)
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    fun secretOf(token: String): ByteArray = Hashes.sha256(Hashes.sha512(token.encodeToByteArray()))

    /** Each slot read on its own: one that is not a usable robot is left out and never stops the others. */
    fun robots(garageSlots: String): List<Robot> {
        if (garageSlots.isBlank()) return emptyList()
        val g = runCatching { Json.parseToJsonElement(garageSlots).jsonObject }.getOrNull() ?: return emptyList()
        return g.values.mapNotNull { v -> runCatching { robot(v as? JsonObject) }.getOrNull() }
    }

    private fun s(o: JsonObject, k: String): String = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""

    private fun robot(o: JsonObject?): Robot? {
        o ?: return null
        val token = s(o, "token").takeIf { it.isNotEmpty() && it != "null" } ?: return null
        val sec = secretOf(token)
        if (!Ec.isValidSecret(sec)) return null
        val pub = NostrEvent.pubOf(sec)
        if (!HEX64.matches(pub)) return null
        val saved = s(o, "nostrPubKey")
        if (saved.isNotEmpty() && saved != pub) return null
        val active = (o["activeOrder"] as? JsonObject)?.let { a ->
            val alias = s(a, "shortAlias"); val id = s(a, "id").toLongOrNull() ?: 0
            if (alias.isEmpty() || id <= 0) null else {
                val et = a["escrow_type"] as? JsonPrimitive
                val onchain = et?.contentOrNull == "onchain" || et?.intOrNull == 1
                val st = s(a, "status").toIntOrNull() ?: -1
                val pending = onchain && st in setOf(12, 14, 17, 18) &&
                    ((s(a, "escrow_status_code").toIntOrNull() ?: -1) in setOf(2, 4) || s(a, "bond_status_code").toIntOrNull() == 1)
                Order(alias, id, st, onchain, pending)
            }
        }
        return Robot(pub, sec, s(o, "hashId"), active)
    }

    fun liveOrder(robots: List<Robot>): Order? = robots.mapNotNull { it.active }.firstOrNull { it.status in LIVE_STATUSES || it.pendingOnchain }

    fun relays(federationRelays: String): List<String> = runCatching {
        Json.parseToJsonElement(federationRelays).jsonArray.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.startsWith("ws://") || it.startsWith("wss://") }.distinct()
    }.getOrDefault(emptyList())

    fun coordinatorKeys(federationPubkeys: String): Set<String> = Regex("[0-9a-f]{64}").findAll(federationPubkeys.lowercase()).map { it.value }.toSet()
}

/** Each notice shown once, ever (the Roblosats app's NotificationDedup; the same storage keys as the client). */
object RobloDedup {
    const val KEY_LAST = "last_notification"
    const val KEY_SEEN = "notified_rumors"
    const val MAX_SEEN = 300

    fun parse(raw: String): MutableMap<String, Long> {
        val out = LinkedHashMap<String, Long>()
        if (raw.isEmpty()) return out
        for (item in raw.split(';')) {
            val i = item.lastIndexOf(':'); if (i <= 0) continue
            val ts = item.substring(i + 1).toLongOrNull() ?: continue
            out[item.substring(0, i)] = ts
        }
        return out
    }

    fun format(seen: Map<String, Long>): String = seen.entries.sortedByDescending { it.value }.take(MAX_SEEN).joinToString(";") { "${it.key}:${it.value}" }

    fun shouldNotify(store: RobloStore, rumorId: String, createdAt: Long): Boolean {
        val seen = parse(runCatching { store.get(KEY_SEEN) }.getOrDefault(""))
        if (seen.containsKey(rumorId)) return false
        val last = runCatching { store.get(KEY_LAST) }.getOrDefault("").toLongOrNull()
        if (last != null && createdAt < last) return false
        seen[rumorId] = createdAt
        runCatching { store.set(KEY_SEEN, format(seen)) }
        if (last == null || createdAt > last) runCatching { store.set(KEY_LAST, createdAt.toString()) }
        return true
    }
}

/**
 * Roblosats' notices with the app in the background, as iOS allows (Android's `roblo/RobloWatch.kt`
 * at rest): one look at the coordinators' relays for the robots' gift wraps since the last look,
 * each new notice shown once. Off when Roblosats' own notifications setting is off.
 */
object RobloWatch {
    /** Gift wraps' created_at is randomised up to two days back (NIP-59), plus an hour for clocks. */
    const val WRAP_SLACK = 2 * 24 * 3600L + 3600L
    const val MAX_WINDOW = 7 * 24 * 3600L
    const val FIRST_WINDOW = 3 * 24 * 3600L
    const val LIMIT = 300
    const val LAST_LOOK = "kw_watch_last_look"

    class Notice(val title: String, val body: String, val needsYou: Boolean, val navigation: String?)

    fun enabled(store: RobloStore): Boolean = runCatching { store.get("settings_notifications") != "false" && store.hasRobots() }.getOrDefault(false)

    fun since(lastLook: Long?, now: Long): Long = maxOf(lastLook?.let { it - WRAP_SLACK } ?: (now - FIRST_WINDOW - WRAP_SLACK), now - MAX_WINDOW, 0L)

    fun request(pubkeys: List<String>, since: Long): String = buildJsonArray {
        add(JsonPrimitive("REQ")); add(JsonPrimitive("kw-roblo"))
        add(buildJsonObject {
            put("kinds", buildJsonArray { add(JsonPrimitive(1059)) })
            put("#p", buildJsonArray { pubkeys.forEach { add(JsonPrimitive(it)) } })
            put("since", maxOf(0, since)); put("limit", LIMIT)
        })
    }.toString()

    /** "kilobot/24" → "Kilobot #24". */
    fun title(orderPath: String?): String {
        val p = orderPath ?: return "Roblosats"
        val (alias, id) = p.split('/').let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
        return alias.replaceFirstChar { it.uppercase() } + if (id.isNotEmpty()) " #$id" else ""
    }

    private val PATH = Regex("^[A-Za-z0-9_-]{1,64}/[0-9]{1,12}$")
    private val ROBOT = Regex("^[0-9a-f]{64}$")

    /** {"path", "robot"} for the page when a notice is tapped, or null for a bad path. */
    fun navigation(path: String?, robot: String?): String? {
        if (path == null || !PATH.matches(path)) return null
        return buildJsonObject { put("path", path); put("robot", robot?.takeIf { ROBOT.matches(it) } ?: "") }.toString()
    }

    /** Sorts what a relay sends: new notices from the federation's coordinators, each once. */
    class Inbox(private val store: RobloStore, private val robots: List<RobloGarage.Robot>, private val coordinators: Set<String>,
                private val onNotice: (Notice) -> Unit) {
        private val seenWraps = HashSet<String>()

        /** One relay message ("EVENT", "EOSE"…); true at the end of stored events. */
        fun handle(message: String): Boolean {
            val a = runCatching { Json.parseToJsonElement(message).jsonArray }.getOrNull() ?: return false
            when ((a.getOrNull(0) as? JsonPrimitive)?.contentOrNull) {
                "EVENT" -> (a.getOrNull(2) as? JsonObject)?.let { event(it) }
                "EOSE", "CLOSED" -> return true
            }
            return false
        }

        fun event(wrap: JsonObject) {
            val id = (wrap["id"] as? JsonPrimitive)?.contentOrNull ?: return
            if (!seenWraps.add(id)) return
            val p = (wrap["tags"] as? JsonArray)?.mapNotNull { t -> (t as? JsonArray)?.takeIf { (it.getOrNull(0) as? JsonPrimitive)?.contentOrNull == "p" }
                ?.getOrNull(1)?.let { (it as? JsonPrimitive)?.contentOrNull } } ?: return
            val robot = robots.firstOrNull { it.pubkey in p } ?: return
            val r = GiftWrap.unwrap(wrap, robot.secret) ?: return
            if (r.kind != 14) return
            if (coordinators.isNotEmpty() && r.pubkey !in coordinators) return
            if (!RobloDedup.shouldNotify(store, r.id, r.createdAt)) return
            val path = r.tag("order_id")
            onNotice(Notice("🤖 " + title(path), r.content, r.tag("action") == "1", navigation(path, robot.pubkey)))
        }
    }

    /**
     * One look (blocking): [fetch] sends the request to a relay and hands each message to the
     * callback until it returns true (end of stored events) or a timeout; false when the relay
     * was not reached. The last look moves on only when a relay answered.
     */
    fun lookOnce(store: RobloStore, now: Long, fetch: (relay: String, request: String, onMessage: (String) -> Boolean) -> Boolean, notify: (Notice) -> Unit): Int {
        if (!enabled(store)) return 0
        val robots = RobloGarage.robots(store.get("garage_slots"))
        val relays = RobloGarage.relays(store.get("federation_relays")).take(3)
        if (robots.isEmpty() || relays.isEmpty()) return 0
        val since = since(store.get(LAST_LOOK).toLongOrNull(), now)
        val req = request(robots.map { it.pubkey }, since)
        var shown = 0; var reached = 0
        val inbox = Inbox(store, robots, RobloGarage.coordinatorKeys(store.get("federation_pubkeys"))) { notify(it); shown++ }
        for (relay in relays) if (runCatching { fetch(relay, req) { m -> inbox.handle(m) } }.getOrDefault(false)) reached++
        if (reached > 0) store.set(LAST_LOOK, now.toString())
        return shown
    }
}

/**
 * Hold payments of Roblosats paid with the node (bond, the seller's escrow), kept until they end
 * (Android's RobloLn): after a restart the app follows each one again; while one is held the node
 * must come back up whenever it can.
 */
class RobloHolds(private val kv: RobloStore.KeyValues) {
    data class Held(val hash: String, val order: String, val sats: Long, val since: Long, val locked: Boolean)

    private val prefix = "roblo.ln."

    fun held(): List<Held> = kv.keys().filter { it.startsWith(prefix) }.mapNotNull { k ->
        runCatching {
            val o = Json.parseToJsonElement(kv.get(k)!!).jsonObject
            Held(k.removePrefix(prefix), o["order"]!!.jsonPrimitive.content, o["sats"]!!.jsonPrimitive.longOrNull!!,
                o["since"]!!.jsonPrimitive.longOrNull!!, (o["locked"] as? JsonPrimitive)?.contentOrNull == "true")
        }.getOrNull()
    }

    fun owns(hash: String) = kv.get(prefix + hash) != null
    fun live() = held().isNotEmpty()

    fun keep(h: Held) = kv.put(prefix + h.hash, buildJsonObject {
        put("order", h.order); put("sats", h.sats); put("since", h.since); put("locked", h.locked)
    }.toString())

    fun drop(hash: String) = kv.remove(prefix + hash)

    companion object {
        /** True when a follow-up ended without an outcome (the node stopped, the stream broke): followed again later. */
        fun keepFollowing(outcome: Throwable?): Boolean = outcome is com.kilombino.kilowallet.core.ln.HoldUnknown &&
            outcome.message?.let { it.contains("not found", true) || it.contains("unknown payment", true) } != true
    }
}

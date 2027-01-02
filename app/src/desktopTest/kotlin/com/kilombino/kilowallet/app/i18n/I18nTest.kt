package com.kilombino.kilowallet.app.i18n

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The language tables and the translator, as the app ships them (Android app: ui/I18nTest.kt). */
class I18nTest {
    private val dir = File("src/commonMain/composeResources/files/i18n")
    private val codes = I18n.LANGUAGES.map { it.first }.filter { it != I18n.EN }

    @BeforeTest fun tables() {
        I18n.loader = { l -> File(dir, "$l.json").takeIf { it.exists() }?.readText() }
        runBlocking { codes.forEach { I18n.ensure(it) } }
    }

    @Test fun eachLanguageAndEnglishAsWritten() {
        I18n.lang.value = I18n.ES
        assertEquals("Recibir", I18n.tr("Receive"))
        assertEquals("Monedero caliente", I18n.tr("Hot wallet"))
        I18n.lang.value = I18n.EN
        assertEquals("Receive", I18n.tr("Receive"))
        I18n.lang.value = I18n.ZH
        assertEquals("接收", I18n.tr("Receive"))
        I18n.lang.value = I18n.ES
    }

    @Test fun templatesUpperCaseAndListItems() {
        I18n.lang.value = I18n.ES
        assertEquals("\"pato\" no es una palabra de recuperación.", I18n.tr("\"pato\" is not a seed word."))
        assertEquals("CONTROL DE MONEDAS", I18n.tr("COIN CONTROL"))
        assertEquals("•  Recibir", I18n.tr("•  Receive"))
        assertEquals("Recibir · Monedero caliente", I18n.tr("Receive · Hot wallet"))
        // Pieces with their own spaces around the dot keep them.
        assertEquals("m/84'/0'/0'/0/1  ·  recibir", I18n.tr("m/84'/0'/0'/0/1  ·  receive"))
        // Not in the table: as is.
        assertEquals("xyzzy 42", I18n.tr("xyzzy 42"))
    }

    @Test fun phoneLanguageOrEnglish() {
        val prefs = object : com.kilombino.kilowallet.app.Prefs {
            val m = HashMap<String, String>()
            override fun get(key: String) = m[key]
            override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
        }
        I18n.init(prefs, listOf("eu-ES", "zh-Hans-CN", "en"))
        assertEquals(I18n.ZH, I18n.lang.value)
        I18n.init(prefs, listOf("ja-JP"))
        assertEquals(I18n.EN, I18n.lang.value)
        I18n.set("ca")
        I18n.init(prefs, listOf("ja-JP"))
        assertEquals("ca", I18n.lang.value)
        I18n.set(I18n.AUTO)
        assertEquals(I18n.EN, I18n.lang.value)
        I18n.lang.value = I18n.ES
    }

    @Test fun everyTableKeepsThePlaceholdersAndTheEdges() {
        for (l in codes) {
            val o = Json.parseToJsonElement(File(dir, "$l.json").readText()).jsonObject
            for ((k, e) in o) {
                val v = e.jsonPrimitive.content
                val ph = { s: String -> Regex("""\{\d+\}""").findAll(s).map { it.value }.sorted().toList() }
                assertEquals(ph(k), ph(v), "$l: $k")
                assertTrue(k.takeWhile { it.isWhitespace() } == v.takeWhile { it.isWhitespace() } &&
                    k.takeLastWhile { it.isWhitespace() } == v.takeLastWhile { it.isWhitespace() }, "$l edges: $k")
            }
        }
    }

    /**
     * App Store naming (mandatory): the SHA-256 chain is Corecoin and the pools are Kilojoin: never
     * "coinjoin", "mix", "mixing", "mixer", "spamchain", "spamcoin" or "Poolcoin", in any language
     * (their translations too: mezclar, barrejar, mélanger, mescolare, mischen, misturar, 混合/混币).
     * The same list as scripts/sync-i18n.py.
     */
    private val banned = Regex("spam|coin ?join|poolcoin|poolsat|mix|mezcl|barrej|barreg|m[ée]lang|mescol|misch|mistur|混合|混币|混幣|垃圾",
        RegexOption.IGNORE_CASE)

    @Test fun noAndroidNicknamesInTheTables() {
        for (l in codes) {
            val o = Json.parseToJsonElement(File(dir, "$l.json").readText()).jsonObject
            o.forEach { (k, v) -> assertTrue(!banned.containsMatchIn(k) && !banned.containsMatchIn(v.jsonPrimitive.content), "$l: $k") }
        }
    }

    /** The words above in every iOS string table: the language tables, the iOS-only texts, InfoPlist.strings and Info.plist. */
    @Test fun noForbiddenWordInAnyIosStringTable() {
        val tables = (dir.listFiles().orEmpty().toList() + File("../scripts/i18n-ios").listFiles().orEmpty().toList())
            .filter { it.extension == "json" }
        assertTrue(tables.size >= 14, "the tables were not found")
        for (f in tables) {
            val o = Json.parseToJsonElement(f.readText()).jsonObject
            o.forEach { (k, v) -> assertTrue(!banned.containsMatchIn(k) && !banned.containsMatchIn(v.jsonPrimitive.content), "${f.name}: $k") }
        }
        val plists = File("../iosApp/iosApp").walkTopDown().filter { it.name == "InfoPlist.strings" || it.name == "Info.plist" || it.name == "Localizable.strings" }.toList()
        assertTrue(plists.size >= 8, "the InfoPlist.strings were not found")
        for (f in plists) f.readLines().forEachIndexed { i, line -> assertTrue(!banned.containsMatchIn(line), "${f.path}:${i + 1}: $line") }
        // The test itself must catch them.
        for (w in listOf("CoinJoin", "coin join", "mixer", "Mixing", "spamchain", "Poolcoins", "mezclar", "mélangé", "gemischt", "混币"))
            assertTrue(banned.containsMatchIn(w), w)
    }

    /**
     * Every string literal the iOS screens show, with sample values in its templates, in every
     * language: none may come out with an Android nickname, and in Spanish every one must be
     * translated (the others are printed; run with -i to see them). [neutral] are the strings
     * that are the same in every language, or are not shown at all.
     */
    @Test fun iosStringsInEveryLanguage() {
        val sources = File("src/commonMain/kotlin/com/kilombino/kilowallet/app").walkTopDown().filter { it.extension == "kt" && "i18n" !in it.path } +
            File("../core/src/commonMain/kotlin/com/kilombino/kilowallet/core/wallet/Send.kt")
        // What a round can say on screen (why it stopped, why it does not sign), from the shared code:
        // its sentences (three words or more), not its log lines.
        val reasons = File("../core/src/commonMain/kotlin/com/kilombino/kilowallet/core/kilojoin").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> f.readLines().filter { l -> "log(" !in l && "Regex(" !in l && !l.trim().startsWith("*") && !l.trim().startsWith("/") } }
            .flatMap { line -> Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(line).map { it.groupValues[1] } }
            .filter { it.count { c -> c == ' ' } >= 2 && !it.startsWith("kilojoin/") && "|" !in it && "->" !in it }
        val strings = (sources.flatMap { iosStrings(it.readText()) } + reasons.flatMap { iosStrings("\"$it\"") })
            .filter { s -> neutral.none { it.matches(s) } }.toSortedSet()
        val left = HashMap<String, List<String>>()
        for (l in codes) {
            I18n.lang.value = l
            left[l] = strings.filter { s ->
                val out = I18n.tr(s)
                assertTrue(!banned.containsMatchIn(out) || banned.containsMatchIn(s), "$l: \"$s\" -> \"$out\"")
                out == s
            }
        }
        I18n.lang.value = I18n.ES
        println("iOS strings: ${strings.size}; left in English: " + codes.joinToString { "$it ${left[it]!!.size}" })
        left.forEach { (l, ss) -> ss.forEach { println("  $l: $it") } }
        assertEquals(emptyList(), left[I18n.ES], "iOS strings with no Spanish translation (add them to scripts/i18n-ios/es.json)")
    }

    /** iOS strings built from values, read as they are on screen. */
    @Test fun iosTemplates() {
        I18n.lang.value = I18n.ES
        assertEquals("ENVIAR CON FACE ID", I18n.tr("SEND WITH FACE ID"))
        assertEquals("ENVIAR CON TU CÓDIGO", I18n.tr("SEND WITH YOUR PASSCODE"))
        assertEquals("direcciones de recepción · 3 usadas hasta ahora", I18n.tr("receive addresses · 3 used so far"))
        assertEquals("sin usar · m/84'/0'/0'/0/7 · 2 de 20", I18n.tr("unused · m/84'/0'/0'/0/7 · 2 de 20".replace(" de ", " of ")))
        assertEquals("fulcrum.kilombino.com:17717 (predeterminado)", I18n.tr("fulcrum.kilombino.com:17717 (default)"))
        assertEquals("\nNueva huella SHA-256:\nAB12 CD34", I18n.tr("\nNew SHA-256 fingerprint:\nAB12 CD34"))
        assertEquals("Palabra n.º 3", I18n.tr("Word #3"))
        assertEquals("12 palabras · válidas", I18n.tr("12 words · valid"))
        assertEquals("MONEDERO NUEVO · 12 PALABRAS", I18n.tr("NEW WALLET · 12 WORDS"))
        I18n.lang.value = I18n.ZH
        assertEquals("未使用 · m/84'/0'/0'/0/7 · 第 2 个，共 20 个", I18n.tr("unused · m/84'/0'/0'/0/7 · 2 of 20"))
        assertEquals("用 TOUCH ID 发送", I18n.tr("SEND WITH TOUCH ID"))
        I18n.lang.value = I18n.ES
    }

    /** Not shown, or the same in every language: demo and preference keys, units, numbers, names. */
    private val neutral = listOf(
        // 1.8.9: the movement chips' preference keys, never shown.
        "movetags.12",
        // 1.8.10: LND's labels of the node's on-chain movements the FUND list matches, and Kilombino's node by name.
        "openchannel", "closechannel", "external-close", "sweep", "Kilombino (12 345…)",
        // 1.8.13: coin labels' keys and BIP-329's JSON pieces, the moves' preference keys and notice ids, the bridge's
        // sound, a keysend (the same word everywhere), and lines the same in Spanish ("Bitcoin · 12 345 sats", "WATCH → HOT").
        "coin_labels", "txid:vout", "^[0-9a-fA-F]{64}:\\\\d{1,6}$", "{\"type\":\"output\",\"ref\":", ",\"label\":", ",\"origin\":", "output", "ref",
        "kilowallet-labels.jsonl", "🏷 label", "own_moves.sent", "own_moves.told", "ownmove.12 345", "files/pay_bridge.wav", "keysend",
        "Bitcoin · 12 345 sats", "WATCH → HOT",
        // 1.8.11: ROBLO's "has the client drawn?" question to the page and its answer, never shown.
        com.kilombino.kilowallet.app.RobloReadyWatch.READY_BODY, "app", "true",
        // 1.8.1: the keys of SpendGuard (one spend of each kind at a time), never shown.
        "ark-spend", "ln-close", "ln-inbound", "ln-open", "ln-recover", "ln-sendcoins", "ln-bridge",
        // 1.8.0: the node guide's drawn pages (the node's own English labels and sample values) and the fee unit.
        "Connect", "Host", "Port", "LAN", "UMBREL", "STARTOS", "Interfaces › Electrum", "umbrel.local", "50001",
        "umbrel.local:50001", "f3t2…k9qd.onion:50001", "ssl://adjective-noun.local:50002", "sat/vB",
        // 1.7.7: the unit's suffix and its sample, the notification's sats pattern, the tabs' compact counts, the
        // signer names, the letters of the words keyboard, the chimes' files and a preference key, and the pools tab's name.
        " BTC", "0.00012345 BTC", "12–12 conf", "(?<![\\\\d.])(\\\\d{1,3}(?:[ \\\\u00A0\\\\u202F]\\\\d{3})*) sats\\\\b", ".0k", "k", "12 345.12 345k",
        // Kilojoin's relay lists: the .onion address pattern.
        "^ws://[a-z2-7]{56}\\\\.onion(:\\\\d+)?(/.*)?$",
        "SEEDSIGNER · UR", "COLDCARD · BBQr", "qwertyuiop", "asdfghjkl", "zxcvbnm",
        "files/pay_sent.wav", "files/pay_received.wav", "payment_sounds", "UNUSED_PARAMETER", "Pools",
        "", "a", "4f", "abandon", "about", "abandon … about", "pulse", "this is live", "receive@es", "bitcoin:", "sp1", "\\\\s+",
        "Kilowallet", "Face ID", "Touch ID", "sats", " sats", "zpub / ypub / xpub", "QR code of the address",
        "github.com/Kilombino/kilowallet-ios", "kilombino.com", "welcome", "create", "restore", "watch", "home", "review",
        "word word …\npassphrase",
        // Currency codes, a preference key and the RBF screenshot's name.
        "USD", "EUR", "fiat", "replace",
        // The balance unit switch (Android 1.7.0): its preference key.
        "ui.balance_btc",
        // JAM (Android 1.7.1): its tab and kind, Jam's own names, preference keys, screenshot names and the demo export.
        "JAM", "🫙 JM", "JoinMarket · Apricot", "🫙 JoinMarket · Apricot", "JoinMarket · 12", "kilowallet-jm:v1:…", "jam", "jam-import",
        "jam.alerted.", "jam.conftime.", "jam.used.", "aa121212", "bc1q", "ef", "electrum", "jam-lab", "jm",
        // How far addresses were handed out (Android 1.7.1, #9): its preference key.
        "used_top.",
        // Kiloswap (Android 1.7.0): the demo swap's made-up values, its screenshot name, the Keychain key and a JSON field, and the row's symbols.
        "bc1p…", "bc1q…", "lnbc…", "demo-swap", "ln-kiloswap", "kiloswap.12", "id", "⇄ 12 345 sats · 12",
        // ROBLO (Android 1.7.0): the tab's name, the bridge's method and purpose names, the screenshot names and their made-up request.
        "🤖 ROBLO", "walletPay", "walletPayInvoice", "walletAddress", "walletInvoice", "payout", "refund",
        "roblo", "roblo-live", "roblo-escrow", "roblo-escrow-hand", "roblo-pay", "roblo-address", "Roblosats escrow",
        "Kilowallet · Roblosats", "Roblosats lock",
        // ROBLO's regtest lab run (screenshot builds only): the lab control's protocol, never on screen.
        "/poll", "ERR:", "ERR:12", "ERR:no Lightning", "ERR:no hold invoice on screen", "ERR:not here", "ERR:not locked in 150 s",
        "ERR:timeout", "ERR:unknown op", "body", "bolt11", "bye", "channels", "connect", "error", "height", "held", "hello", "idle",
        "js", "local", "log", "no ROBLO", "op", "order", "pay", "payInvoice", "peer", "pubkey", "purpose", "remote", "result",
        "roblo-lab", "sheet", "shot", "shot-12", "type",
        "0f8fad5b-d9cb-469f-a165-70867728950e", "kilobot/24", "lnbc1200u1pdemoescrowinvoicexxxxxxxxxxxxxxxx", "aa", "12 345 sats · 12 345",
        // "Legacy" is the same word in every table but Chinese.
        "Legacy · 1… (BIP44)",
        // The same word in Spanish (and others): "host", "total", "conf".
        "host", "total", "? sats", "12 345 conf",
        // Your node by RPC: the endpoint's placeholder name and the Keychain key of its login.
        "node", "secret.12",
        // Your node (Android 1.6.6): the platforms' own names, and the test results' markers no screen shows.
        "StartOS", "Umbrel", "NOT on BLAKE2b", "not on BLAKE2b", "not on blake2b",
        // Kilojoin: protocol words, preference keys, screenshot names and made-up demo values, and errors
        // of the arithmetic that no screen shows.
        "open", "equal", "x", "y", "demo1212", "5e", "6a", "6d", "7b", "demo", "demo-o1", "demo-o2", "demo-other", "demo-third", "demo-third-change",
        "pools", "pool-create", "pool-intro", "pool-join", "pool-pay", "pool-round", "(?i)\\\\bmix(ed|ing)?\\\\b",
        "division by zero", "integer too large", "invalid message length", "unexpected input size", "not a boolean",
        "no WebSocket on this platform", "bad blind-signing key", "unsupported blind-signing key", "12 345 min", "12 345 h 12 345 min",
        "12 345:12 345 UTC", "Kilojoin", "KILOJOIN", "12 345 × 12 345 sats", "12 × 12 345 sats", "12 345 sats → 12 345",
        // Pieces of strings the code joins at run time; [iosTemplates] checks the whole ones.
        " · 12 345 of 12 345", "12 345 addresses · 12 345 used so far",
        // The main screen's tabs and refresh choices (the same in every table), and its screenshot names.
        "BTC", "LIGHTNING", "ARK", "Ark", "LIGHTNING · BETA", "30 s", "1 min", "5 min", "↻ 12 345s", "Gap limit: 12 345",
        "lightning", "ark", "locked", "simple", "○ Taproot (bc1p)",
        // Lightning: preference keys, protocol and JSON field names, screenshot names and demo values,
        // pieces matched against LND's own messages, a regex, and dates (English month names, UTC).
        "alias", "birthday", "enabled", "expected_pubkey", "fee_min", "fee_pct", "fund_addrs", "peers", "settle_index", "ln.12",
        "GET", "txid", "vout", "value", "scriptpubkey_address", "expired", "starting", "desc = ", "lightning:", "LIGHTNING:",
        "bitcoin:12", "pubkey@host:port", "Kilombino", "Kilowallet-", "Kilowallet-demo", "coffee", "7a", "ab", "s",
        "ln-starting", "ln-running", "ln-failed", "ln-live", "(?i)\\\\blno1[0-9a-z]+", "31 Oct 23:15", "Sats", "– sats",
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
        // The backup file: the settings' JSON keys and type tags (the Android app's), and its file name;
        // the Taproot address type, the same name in every table.
        "store", "t", "v", "b", "i", "s", "refresh_open_s", "coinjoin_enabled", "ios_gap_limit", "ios_street_mode", "kilowallet-12.kab",
        "Taproot (bc1p)", "Taproot · bc1p… (BIP86)", "POOLS",
        // Screenshot names and a made-up txid of the new demos.
        "dice", "backup", "cpfp", "receive-taproot", "settings-taproot", "pool-history", "6b", "psbt", "ur:",
        // Ark: the engine's state and kind words the code matches (the screen shows its own texts for
        // them), the sheets' keys, screenshot names, demo ids, address and invoice prefixes, the word to
        // type to confirm the exit, the background task's name, and the error prefix.
        "activate", "words", "board", "ark-ready", "ark-live", "demo-1", "demo-2", "demo-3", "demo-4", "ark1", "ln",
        "awaiting-delta", "claimable", "claimed", "claim-in-progress", "processing", "htlcs-ready", "preimage-revealed",
        "delivering", "settled", "BOLT12", "Lightning", "EXIT", "Ark renewal", "Error", "Error: ", "Error: 12", "Error: …",
        // " UTC" after a date; "normal" (the fee speed) is the same word in Spanish.
        " UTC", "normal",
        // The locked-rewards screenshot's name and made-up txids.
        "immature", "c0", "c1",
        // LND's splice status and refusal codes the code matches (the screen shows its own text for each),
        // the channel backup's file name and an address field's hint.
        "ok", "peer_not_announcing", "peer_offline", "peer_unsupported", "no_unified_sigs", "taproot", "zero_conf", "pending",
        "closing", "disabled", "peer_not_locked", "peer_misbehaved", "insufficient_funds", "immature_inputs", "below_min",
        "above_max_out", "fee_below_floor", "reserve_on_change", "close_address_set", "node_cap", "confirmed", "broadcast",
        "kilowallet-channel.backup", "bc1…", "12…  12 sats · 12",
        // Tor: the screenshot runs' names, a preference key, the state words the CI log shows.
        "tor-live", "tor-log", "tower_added", "it stopped", "still connecting after 3 minutes", "Tor",
        // The backup file's Lightning keys and the node's channel backup path.
        "restore_scb", "scb", "12/data/chain/bitcoin/mainnet/channel.backup",
        // What the Ark backup round trip of the screenshot run prints to the CI log.
        "FAILED: ", "demo password", "file 12 345 bytes, db 12 345 bytes, wal 12 345, derived 12; after restore: 12",
        "no Ark files to back up", "the Ark database did not come back",
        // The bridge's refusal code the code asks the text of.
        "no_amount",
        // Kilojoin v6 (Android 1.5.x): the screenshot runs' names and the demo rounds' made-up values.
        "pool-v6", "pool-create-v6", "v6demo", "demo12", "demo-v6-12", "8c", "9d", "ae", "cd",
        // Moving the node: its file name and preference keys.
        "kilowallet-lightning.move", "moved_away", "moving", "Error: 12 345",
        // Balance alerts: the kept lists' key and the wallet kinds they are filed under.
        "watch.list.", "HOT", "WATCH",
        // The relay route's names for the CI log.
        // JoinBlaket: its name as a section label, the background task's name, the backup key, the screenshot runs' names.
        "🔀 JOINBLAKET", "JoinBlaket payment", "joinblaket_commitments", "jb-send", "jb-plan", "jb-progress", "jb-sent", "jb-failed", "jb-live",
        " pool(s)", "direct", "failed: ", "onion", "wss over Tor", "ln-bridge", "ln-move", "settings-notify", "a0", "02cd566293ad8c8fd55bf5c5be38df5fc0af2b445333b10cbbd8b8a7d4c7ed7fe3",
        // Settings → Notifications (Android 1.7.9): the kept settings' JSON keys and preference keys, the notifications'
        // ids, the metric prefixes, the price feed's query, a grade the code matches, what is the same in Spanish
        // ("0 conf", the chain's name), pieces of a block's time, and the screenshot runs' names and public test values.
        "addrMore", "addrOrdered", "addrStatus", "addrTxids", "addrUnordered", "alerts", "alerts.txsh.", "confs", "difficulty", "everyBlock", "heights", "label", "lastBits",
        "lastHeight", "priceFired", "prices", "txDone", "txs", "unit", "p", "p12", "kw.addr.", "kw.difficulty.12", "kw.height.12",
        "kw.price.", "kw.txconf.", "E", "G", "M", "P", "T", "?tip=12", "pristine", "0 conf", "Bitcoin", "−12 345 sats",
        "12 s", "12 min", "12 345 h 12 345", "12 345 d 12 345 h", "demo-p1", "demo-p2", "ln-pay-bad", "node-reminder", "pp5qqqsyq", "pp5qqqqqsyq",
        "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b",
        "lnbc20m1pvjluezpp5qqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqypqdpl2pkx2ctnv5sxxmmwwd5kgetjypeh2ursdae8g6twvus8g6rfwvs8qun0dfjkxaqtq2v93xxer9vczq8v93xxeqv72xr42ca60022jqu6fu73n453tmnr0ukc0pl0t23w7eavtensjz0j2wcu7nkxhfdgp9y37welajh5kw34mq7m4xuay0a72cwec8qwgqt5vqht",
    ).map { Regex(Regex.escape(it)) } + listOf(
        Regex("""(12 345 · )?12(/12 345)? conf"""), Regex(""" · 12/12 345 conf"""), Regex("""\d{4}-\d\d-\d\dT[0-9:]+"""),
        Regex("""[?=+]? ?12( 345)?( sats| sat/vB| BTC( \(XBT\))?)?( · 12 345 sat/vB)?"""), // amounts and rates
        Regex("""m/.*"""), Regex("""pin\..*"""), Regex("""mempool\.kilombino\.com/tx/.*"""), Regex("""bc1q[a-z0-9]{30,}"""),
        Regex(""".*kilombino\.com:17717"""), Regex("""kilojoin\..*"""), Regex("""kilowallet-jm:v1:\{.*"""),
        // What the screenshot runs print to the CI log.
        Regex("""KW .*"""),
    )

    private fun iosStrings(src: String): List<String> {
        // "a " +\n "b" written over several lines is one string at run time.
        var t = src.replace(Regex("\"\\s*\\+\\s*\\n\\s*\""), "")
        // ${…} with sample values, so templates match as they would on screen.
        val expr = Regex("\\$\\{((?:[^{}\"]|\"[^\"]*\")*)\\}")
        t = expr.replace(t) { m ->
            val e = m.groupValues[1]
            when {
                "Chain.COIN" in e -> "BTC"; "Chain.TICKER" in e -> "XBT"; "Chain.DISPLAY" in e -> "BLAKE2b"
                "EXPLORER" in e -> "mempool.kilombino.com"; "unlockName" in e -> "Face ID"
                "endpoint" in e -> "fulcrum.kilombino.com:17717"
                else -> "12 345"
            }
        }
        t = Regex("\\$[a-zA-Z_][a-zA-Z0-9_]*").replace(t, "12")
        // Buttons and section labels upper-case their text before it is shown.
        t = Regex("(PrimaryButton|SecondaryButton|SectionLabel)\\(\"([^\"\\n]*)\"").replace(t) { m ->
            m.groupValues[1] + "(\"" + m.groupValues[2].uppercase() + "\""
        }
        return Regex("\"((?:[^\"\\\\\\n]|\\\\.)*)\"").findAll(t).map { it.groupValues[1].replace("\\\"", "\"").replace("\\n", "\n") }
            .filter { s -> s.any { it.isLetter() } && !Regex("^[a-z]+(\\.[a-z]+)+$").matches(s) && !s.startsWith("http") }
            .toList()
    }
}

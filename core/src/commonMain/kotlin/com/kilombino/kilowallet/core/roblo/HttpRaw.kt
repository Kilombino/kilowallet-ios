package com.kilombino.kilowallet.core.roblo

/**
 * HTTP/1.1 as the Roblosats bridge needs it (Android's `net/HttpLite.kt`), as bytes: the platform
 * opens the connection (Tor with the robot's circuit, TLS when https), sends [request] and hands
 * back everything until the server closes (Connection: close). Bodies by Content-Length, chunked,
 * or up to the close.
 */
object HttpRaw {
    class Response(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
        fun text(): String = body.decodeToString()
    }

    const val MAX_BODY = 16_000_000

    fun request(method: String, u: RobloNet.Url, headers: Map<String, String>, body: ByteArray?): ByteArray {
        val hostHeader = if ((u.tls && u.port == 443) || (!u.tls && u.port == 80)) u.host else "${u.host}:${u.port}"
        val sb = StringBuilder()
        sb.append("$method ${u.path} HTTP/1.1\r\n")
        sb.append("Host: $hostHeader\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Accept-Encoding: identity\r\n")
        if (headers.keys.none { it.equals("User-Agent", true) }) sb.append("User-Agent: Kilowallet\r\n")
        for ((k, v) in headers) {
            if (k.equals("Host", true) || k.equals("Connection", true) || k.equals("Content-Length", true) || k.equals("Accept-Encoding", true)) continue
            require(!k.contains('\r') && !k.contains('\n') && !v.contains('\r') && !v.contains('\n')) { "bad header" }
            sb.append("$k: $v\r\n")
        }
        if (body != null) sb.append("Content-Length: ${body.size}\r\n")
        sb.append("\r\n")
        return sb.toString().encodeToByteArray() + (body ?: ByteArray(0))
    }

    fun parse(raw: ByteArray): Response {
        val end = indexOf(raw, "\r\n\r\n".encodeToByteArray(), 0)
        require(end >= 0) { "no answer from the server" }
        val head = raw.copyOfRange(0, end).decodeToString().split("\r\n")
        val status = head.first()
        val code = Regex("^HTTP/\\d(?:\\.\\d)?\\s+(\\d{3})").find(status)?.groupValues?.get(1)?.toInt() ?: error("bad status line")
        val headers = LinkedHashMap<String, String>()
        for (l in head.drop(1)) { val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim()] = l.substring(i + 1).trim() }
        val rest = raw.copyOfRange(end + 4, raw.size)
        fun h(k: String) = headers.entries.firstOrNull { it.key.equals(k, true) }?.value
        val body = when {
            h("Transfer-Encoding")?.contains("chunked", true) == true -> dechunk(rest)
            h("Content-Length") != null -> { val n = h("Content-Length")!!.toInt(); require(n <= MAX_BODY) { "answer too large" }; rest.copyOfRange(0, minOf(n, rest.size)) }
            else -> rest
        }
        require(body.size <= MAX_BODY) { "answer too large" }
        return Response(code, headers, body)
    }

    private fun dechunk(b: ByteArray): ByteArray {
        val out = ArrayList<ByteArray>(); var i = 0; var total = 0
        while (i < b.size) {
            val eol = indexOf(b, "\r\n".encodeToByteArray(), i); if (eol < 0) break
            val n = b.copyOfRange(i, eol).decodeToString().substringBefore(';').trim().toInt(16)
            i = eol + 2
            if (n == 0) break
            out.add(b.copyOfRange(i, minOf(i + n, b.size))); total += n
            require(total <= MAX_BODY) { "answer too large" }
            i += n + 2
        }
        val r = ByteArray(out.sumOf { it.size }); var o = 0
        for (c in out) { c.copyInto(r, o); o += c.size }
        return r
    }

    private fun indexOf(a: ByteArray, p: ByteArray, from: Int): Int {
        outer@ for (i in from..a.size - p.size) { for (j in p.indices) if (a[i + j] != p[j]) continue@outer; return i }
        return -1
    }
}

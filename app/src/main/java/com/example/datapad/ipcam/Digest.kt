package com.example.datapad.ipcam

import java.security.MessageDigest

/** HTTP Digest authentication (RFC 2617, MD5, qop=auth), which Hikvision cameras ask for. Pure. */
class Digest(val realm: String, val nonce: String, val opaque: String?, val qop: Boolean) {
    private var nc = 0

    /** The Authorization header value for [method] [uri]; [cnonce] is a fresh random string. */
    fun header(user: String, password: String, method: String, uri: String, cnonce: String): String {
        nc++
        val ncs = String.format(java.util.Locale.US, "%08x", nc)
        return build(user, password, method, uri, cnonce, ncs)
    }

    internal fun build(user: String, password: String, method: String, uri: String, cnonce: String, ncs: String): String {
        val ha1 = md5("$user:$realm:$password")
        val ha2 = md5("$method:$uri")
        val response = if (qop) md5("$ha1:$nonce:$ncs:$cnonce:auth:$ha2") else md5("$ha1:$nonce:$ha2")
        val sb = StringBuilder("Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$response\"")
        if (opaque != null) sb.append(", opaque=\"$opaque\"")
        if (qop) sb.append(", qop=auth, nc=$ncs, cnonce=\"$cnonce\"")
        return sb.toString()
    }

    companion object {
        /** Reads a `WWW-Authenticate: Digest ...` value; null for anything else or an algorithm other than MD5. */
        fun parse(header: String): Digest? {
            val h = header.trim()
            if (!h.regionMatches(0, "Digest ", 0, 7, ignoreCase = true)) return null
            val f = HashMap<String, String>()
            Regex("""(\w+)=(?:"([^"]*)"|([^,\s]*))""").findAll(h.substring(7)).forEach { m ->
                f[m.groupValues[1].lowercase()] = m.groupValues[2].ifEmpty { m.groupValues[3] }
            }
            val alg = f["algorithm"]
            if (alg != null && !alg.equals("MD5", ignoreCase = true)) return null
            val realm = f["realm"] ?: return null
            val nonce = f["nonce"] ?: return null
            val qops = f["qop"]?.split(',')?.map { it.trim() }.orEmpty()
            return Digest(realm, nonce, f["opaque"], "auth" in qops)
        }

        private fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { String.format(java.util.Locale.US, "%02x", it) }
    }
}

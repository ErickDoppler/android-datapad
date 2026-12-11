package com.example.datapad.ipcam

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * One plain HTTP/1.1 GET over a raw socket. A camera on the local network speaks HTTP, not HTTPS, and
 * Android refuses cleartext through its own HTTP classes; asking the whole app to allow cleartext would
 * be wider than one tool needs, so this does the one request itself. Blocking: call it off the main thread.
 */
object HttpFetch {
    class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    const val MAX_BODY = 8 * 1024 * 1024

    fun get(host: String, port: Int, path: String, authorization: String?, timeoutMs: Int = 4000): Response {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            val req = StringBuilder("GET $path HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\nAccept: image/jpeg\r\n")
            if (authorization != null) req.append("Authorization: ").append(authorization).append("\r\n")
            req.append("\r\n")
            s.getOutputStream().apply { write(req.toString().toByteArray(Charsets.ISO_8859_1)); flush() }
            return read(s.getInputStream())
        }
    }

    /** Parses one response off [input]. Pure apart from the reads; tested on byte arrays. */
    fun read(input: InputStream): Response {
        val head = StringBuilder()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw java.io.IOException("closed in the headers")
            head.append(b.toChar())
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (head.length > 16 * 1024) throw java.io.IOException("headers too long")
        }
        val lines = head.toString().trimEnd().split("\r\n")
        val status = lines[0].split(' ').getOrNull(1)?.toIntOrNull() ?: throw java.io.IOException("not HTTP: ${lines[0].take(40)}")
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val body = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> chunked(input)
            headers["content-length"] != null -> {
                val n = headers["content-length"]!!.toIntOrNull() ?: throw java.io.IOException("bad length")
                if (n < 0 || n > MAX_BODY) throw java.io.IOException("body too large")
                ByteArray(n).also { readFully(input, it) }
            }
            else -> input.readBytes().also { if (it.size > MAX_BODY) throw java.io.IOException("body too large") }
        }
        return Response(status, headers, body)
    }

    private fun readFully(input: InputStream, b: ByteArray) {
        var o = 0
        while (o < b.size) {
            val n = input.read(b, o, b.size - o)
            if (n < 0) throw java.io.IOException("closed in the body")
            o += n
        }
    }

    private fun chunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) throw java.io.IOException("closed in a chunk")
                if (b == '\n'.code) break
                if (b != '\r'.code) line.append(b.toChar())
            }
            val size = line.toString().substringBefore(';').trim().toIntOrNull(16) ?: throw java.io.IOException("bad chunk")
            if (size == 0) return out.toByteArray()
            if (out.size() + size > MAX_BODY) throw java.io.IOException("body too large")
            val chunk = ByteArray(size)
            readFully(input, chunk)
            out.write(chunk)
            input.read(); input.read() // the CRLF after the chunk
        }
    }
}

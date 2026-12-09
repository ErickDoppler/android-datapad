package com.example.datapad.ssh

import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPublicKeySpec
import java.security.KeyFactory
import javax.crypto.KeyAgreement

/**
 * One SSH client session: connect, key exchange, password login, a shell with
 * a terminal, and the loop that carries it. Written for this app on the
 * platform's own crypto; it speaks only what a login shell needs (no
 * forwarding, no SFTP, no compression).
 *
 * Calls, in order, from one thread: [connect], [openShell], [run] (blocks until
 * the session ends). [send], [resize] and [close] are for any other thread.
 */
class SshConnection(
    private val host: String,
    private val port: Int,
    private val user: String,
    /** Decides whether to trust a host key: (type, SHA256 fingerprint). False refuses the connection. */
    private val onHostKey: (String, String) -> Boolean,
    private val onBanner: (String) -> Unit = {},
    /** What to offer, in order; the defaults are everything the client knows. Narrowed by tests to try each path. */
    private val kexAlgs: List<String> = SshAlgs.KEX,
    private val hostKeyAlgs: List<String> = SshAlgs.HOST_KEYS,
    private val cipherNames: List<String> = SshAlgs.CIPHERS.map { it.name },
    private val macNames: List<String> = SshAlgs.MACS.map { it.name },
) {

    interface Listener {
        fun onData(b: ByteArray, off: Int, len: Int)
    }

    private val sock = Socket()
    private lateinit var tp: SshTransport
    private val writeLock = Any()
    private val windowLock = Object()
    private val rnd = SecureRandom()

    private var sessionId: ByteArray? = null
    private var hostFingerprint: String? = null
    private val vc = "SSH-2.0-DatapadSSH_1.0"
    private var vs = ""

    private var remoteId = 0L
    private var remoteMax = 32768
    private var remoteWindow = 0L
    private var localWindow = LOCAL_WINDOW
    @Volatile private var closed = false
    @Volatile var exitStatus: Int? = null
        private set

    // ------------------------------------------------------------ connect

    fun connect(password: String) {
        try {
            sock.connect(InetSocketAddress(host, port), 15000)
        } catch (e: IOException) {
            throw SshException("CANNOT REACH $host:$port: " + (e.message ?: e.javaClass.simpleName).uppercase())
        }
        sock.tcpNoDelay = true
        sock.keepAlive = true
        tp = SshTransport(sock.getInputStream().buffered(), sock.getOutputStream())
        try {
            sock.soTimeout = 20000 // a silent server during the handshake; lifted for the session
            tp.writeIdent(vc)
            vs = tp.readIdent()
            kex(null)
            login(password)
            sock.soTimeout = 0
        } catch (e: IOException) {
            close()
            throw SshException("CONNECTION LOST: " + (e.message ?: e.javaClass.simpleName).uppercase())
        } catch (e: SshException) {
            close()
            throw e
        }
    }

    // ------------------------------------------------------------ key exchange

    private fun buildInit(): ByteArray {
        val cookie = ByteArray(16)
        rnd.nextBytes(cookie)
        return SshOut().byte(MSG_KEXINIT).raw(cookie)
            .nameList(kexAlgs).nameList(hostKeyAlgs)
            .nameList(cipherNames).nameList(cipherNames)
            .nameList(macNames).nameList(macNames)
            .nameList(listOf("none")).nameList(listOf("none"))
            .nameList(emptyList()).nameList(emptyList())
            .bool(false).u32(0).toByteArray()
    }

    /** Waits for a particular message, dealing with the ones that may come in between. */
    private fun waitFor(type: Int): ByteArray {
        while (true) {
            val p = tp.read()
            when (p[0].toInt() and 0xFF) {
                type -> return p
                MSG_IGNORE, MSG_DEBUG, MSG_EXT_INFO -> Unit
                MSG_DISCONNECT -> throw SshException(disconnectText(p))
                else -> throw SshException("UNEXPECTED MESSAGE ${p[0].toInt() and 0xFF} FROM SERVER")
            }
        }
    }

    private fun disconnectText(p: ByteArray): String {
        val r = SshIn(p, 1)
        r.u32()
        return "SERVER ENDED THE SESSION: " + r.str().uppercase()
    }

    private fun pick(what: String, ours: List<String>, theirs: List<String>): String =
        ours.firstOrNull { it in theirs }
            ?: throw SshException("NO COMMON $what; SERVER OFFERS " + theirs.joinToString(",").uppercase().take(120))

    /** Key exchange and switch to the new keys. [serverInit] is the server's KEXINIT when it started a re-exchange. */
    private fun kex(serverInit: ByteArray?) {
        val ours = buildInit()
        tp.write(ours)
        val theirs = serverInit ?: waitFor(MSG_KEXINIT)
        val r = SshIn(theirs, 17) // message number and cookie
        val kexAlg = pick("KEY EXCHANGE", kexAlgs, r.nameList())
        val hostAlg = pick("HOST KEY TYPE (ED25519-ONLY SERVERS NEED AN RSA OR ECDSA KEY ADDED)", hostKeyAlgs, r.nameList())
        val encC = SshAlgs.cipher(pick("CIPHER", cipherNames, r.nameList()))
        val encS = SshAlgs.cipher(pick("CIPHER", cipherNames, r.nameList()))
        val macC = SshAlgs.mac(pick("MAC", macNames, r.nameList()))
        val macS = SshAlgs.mac(pick("MAC", macNames, r.nameList()))

        val hash = SshAlgs.hashFor(kexAlg)
        val h: ByteArray
        val k: BigInteger
        val ks: ByteArray
        val sig: ByteArray
        if (kexAlg == SshAlgs.KEX_ECDH) {
            val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val pub = gen.public as ECPublicKey
            val qc = SshAlgs.encodePoint(pub.w.affineX, pub.w.affineY)
            tp.write(SshOut().byte(MSG_KEX_INIT).string(qc).toByteArray())
            val rep = SshIn(waitFor(MSG_KEX_REPLY), 1)
            ks = rep.string()
            val qs = rep.string()
            sig = rep.string()
            val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(SshAlgs.decodePoint(qs), SshAlgs.P256))
            val secret = KeyAgreement.getInstance("ECDH").run {
                init(gen.private)
                doPhase(peer, true)
                generateSecret()
            }
            k = BigInteger(1, secret)
            h = digest(hash, SshOut().string(vc).string(vs).string(ours).string(theirs).string(ks).string(qc).string(qs).mpint(k).toByteArray())
        } else {
            val p = SshAlgs.GROUP14_P
            val x = BigInteger(512, rnd).setBit(511)
            val e = BigInteger.valueOf(2).modPow(x, p)
            tp.write(SshOut().byte(MSG_KEX_INIT).mpint(e).toByteArray())
            val rep = SshIn(waitFor(MSG_KEX_REPLY), 1)
            ks = rep.string()
            val f = rep.mpint()
            sig = rep.string()
            if (f <= BigInteger.ONE || f >= p.subtract(BigInteger.ONE)) throw SshException("BAD KEY EXCHANGE VALUE FROM SERVER")
            k = f.modPow(x, p)
            h = digest(hash, SshOut().string(vc).string(vs).string(ours).string(theirs).string(ks).mpint(e).mpint(f).mpint(k).toByteArray())
        }

        if (!SshAlgs.verifyHostSignature(hostAlg, ks, h, sig)) throw SshException("HOST SIGNATURE INVALID: NOT THE SERVER IT CLAIMS TO BE")
        val fp = SshAlgs.fingerprint(ks)
        val known = hostFingerprint
        if (known == null) {
            if (!onHostKey(SshAlgs.keyType(ks), fp)) throw SshException("HOST KEY NOT TRUSTED")
            hostFingerprint = fp
        } else if (known != fp) {
            throw SshException("SERVER CHANGED ITS HOST KEY DURING THE SESSION")
        }

        val sid = sessionId ?: h.also { sessionId = it }
        fun key(letter: Char, need: Int) = derive(hash, k, h, sid, letter, need)
        tp.write(byteArrayOf(MSG_NEWKEYS.toByte()))
        tp.enableOut(encC, key('C', encC.keyLen), key('A', 16), macC, key('E', macC.len))
        waitFor(MSG_NEWKEYS)
        tp.enableIn(encS, key('D', encS.keyLen), key('B', 16), macS, key('F', macS.len))
    }

    private fun digest(alg: String, data: ByteArray): ByteArray = MessageDigest.getInstance(alg).digest(data)

    /** RFC 4253 section 7.2: K1 = HASH(K || H || letter || session_id), extended by HASH(K || H || K1...) as needed. */
    private fun derive(hash: String, k: BigInteger, h: ByteArray, sid: ByteArray, letter: Char, need: Int): ByteArray {
        val kk = SshOut().mpint(k).toByteArray()
        var out = digest(hash, kk + h + byteArrayOf(letter.code.toByte()) + sid)
        while (out.size < need) out += digest(hash, kk + h + out)
        return out.copyOf(need)
    }

    // ------------------------------------------------------------ login

    private fun login(password: String) {
        tp.write(SshOut().byte(MSG_SERVICE_REQUEST).string("ssh-userauth").toByteArray())
        waitFor(MSG_SERVICE_ACCEPT)
        request("none")
        var methods = authReply() ?: return
        if ("password" in methods) {
            tp.write(SshOut().byte(MSG_USERAUTH_REQUEST).string(user).string("ssh-connection").string("password").bool(false).string(password).toByteArray())
            methods = authReply() ?: return
        }
        if ("keyboard-interactive" in methods) {
            tp.write(SshOut().byte(MSG_USERAUTH_REQUEST).string(user).string("ssh-connection").string("keyboard-interactive").string("").string("").toByteArray())
            while (true) {
                val p = tp.read()
                when (p[0].toInt() and 0xFF) {
                    MSG_USERAUTH_SUCCESS -> return
                    MSG_USERAUTH_FAILURE -> throw SshException("LOGIN REFUSED: WRONG USER OR PASSWORD")
                    MSG_USERAUTH_BANNER -> bannerOf(p)
                    MSG_USERAUTH_INFO -> {
                        val r = SshIn(p, 1)
                        r.str(); r.str(); r.str()
                        val n = r.int()
                        val out = SshOut().byte(MSG_USERAUTH_INFO_RESPONSE).u32(n)
                        for (i in 0 until n) out.string(password)
                        tp.write(out.toByteArray())
                    }
                    MSG_IGNORE, MSG_DEBUG -> Unit
                    MSG_DISCONNECT -> throw SshException(disconnectText(p))
                    else -> throw SshException("UNEXPECTED MESSAGE DURING LOGIN")
                }
            }
        }
        throw SshException(
            if ("password" in methods) "LOGIN REFUSED: WRONG USER OR PASSWORD"
            else "SERVER OFFERS NO PASSWORD LOGIN (ONLY " + methods.joinToString(",").uppercase() + ")",
        )
    }

    private fun request(method: String) {
        tp.write(SshOut().byte(MSG_USERAUTH_REQUEST).string(user).string("ssh-connection").string(method).toByteArray())
    }

    private fun bannerOf(p: ByteArray) {
        val msg = SshIn(p, 1).str().trim()
        if (msg.isNotEmpty()) onBanner(msg)
    }

    /** Null on success; otherwise the methods the server will still accept. */
    private fun authReply(): List<String>? {
        while (true) {
            val p = tp.read()
            when (p[0].toInt() and 0xFF) {
                MSG_USERAUTH_SUCCESS -> return null
                MSG_USERAUTH_FAILURE -> return SshIn(p, 1).nameList()
                MSG_USERAUTH_BANNER -> bannerOf(p)
                MSG_USERAUTH_PK_OK -> throw SshException("UNEXPECTED LOGIN REPLY")
                MSG_IGNORE, MSG_DEBUG -> Unit
                MSG_DISCONNECT -> throw SshException(disconnectText(p))
                else -> throw SshException("UNEXPECTED MESSAGE DURING LOGIN")
            }
        }
    }

    // ------------------------------------------------------------ the shell

    fun openShell(cols: Int, rows: Int) {
        try {
            sock.soTimeout = 20000
            sendPacket(SshOut().byte(MSG_CHANNEL_OPEN).string("session").u32(0).u32(localWindow).u32(MAX_PACKET).toByteArray())
            val conf = waitChannel(MSG_CHANNEL_OPEN_CONFIRMATION)
            val r = SshIn(conf, 1)
            r.u32()
            remoteId = r.u32()
            remoteWindow = r.u32()
            remoteMax = r.u32().coerceIn(1024, 1 shl 20).toInt()
            sendPacket(
                SshOut().byte(MSG_CHANNEL_REQUEST).u32(remoteId).string("pty-req").bool(true)
                    .string("xterm-256color").u32(cols).u32(rows).u32(0).u32(0).string(byteArrayOf(0)).toByteArray(),
            )
            waitChannel(MSG_CHANNEL_SUCCESS, "THE SERVER REFUSED A TERMINAL")
            sendPacket(SshOut().byte(MSG_CHANNEL_REQUEST).u32(remoteId).string("shell").bool(true).toByteArray())
            waitChannel(MSG_CHANNEL_SUCCESS, "THE SERVER REFUSED A SHELL")
            sock.soTimeout = 0
        } catch (e: IOException) {
            close()
            throw SshException("CONNECTION LOST: " + (e.message ?: e.javaClass.simpleName).uppercase())
        }
    }

    private fun waitChannel(type: Int, failText: String = "THE SERVER REFUSED THE SESSION"): ByteArray {
        while (true) {
            val p = tp.read()
            when (val t = p[0].toInt() and 0xFF) {
                type -> return p
                MSG_CHANNEL_OPEN_FAILURE, MSG_CHANNEL_FAILURE -> throw SshException(failText)
                MSG_CHANNEL_WINDOW_ADJUST -> adjust(p)
                MSG_GLOBAL_REQUEST -> refuseGlobal(p)
                MSG_IGNORE, MSG_DEBUG, MSG_USERAUTH_BANNER, MSG_EXT_INFO -> Unit
                MSG_DISCONNECT -> throw SshException(disconnectText(p))
                else -> if (t != MSG_CHANNEL_DATA) throw SshException("UNEXPECTED MESSAGE $t")
            }
        }
    }

    private fun adjust(p: ByteArray) {
        val r = SshIn(p, 1)
        r.u32()
        val add = r.u32()
        synchronized(windowLock) {
            remoteWindow += add
            windowLock.notifyAll()
        }
    }

    private fun refuseGlobal(p: ByteArray) {
        val r = SshIn(p, 1)
        r.str()
        if (r.bool()) sendPacket(byteArrayOf(MSG_REQUEST_FAILURE.toByte()))
    }

    /** Carries the session until it ends: terminal output to [l], window and housekeeping messages handled. */
    fun run(l: Listener): String {
        try {
            while (!closed) {
                val p = tp.read()
                when (p[0].toInt() and 0xFF) {
                    MSG_CHANNEL_DATA -> {
                        val r = SshIn(p, 1)
                        r.u32()
                        val n = r.u32().toInt()
                        l.onData(p, 9, minOf(n, p.size - 9))
                        consumed(n)
                    }
                    MSG_CHANNEL_EXTENDED_DATA -> {
                        val r = SshIn(p, 1)
                        r.u32(); r.u32()
                        val n = r.u32().toInt()
                        l.onData(p, 13, minOf(n, p.size - 13))
                        consumed(n)
                    }
                    MSG_CHANNEL_WINDOW_ADJUST -> adjust(p)
                    MSG_CHANNEL_EOF -> Unit
                    MSG_CHANNEL_CLOSE -> {
                        sendPacket(SshOut().byte(MSG_CHANNEL_CLOSE).u32(remoteId).toByteArray())
                        return if (exitStatus != null) "SESSION ENDED (EXIT ${exitStatus})" else "SESSION ENDED"
                    }
                    MSG_CHANNEL_REQUEST -> {
                        val r = SshIn(p, 1)
                        r.u32()
                        val what = r.str()
                        val want = r.bool()
                        if (what == "exit-status") exitStatus = r.int()
                        if (want) sendPacket(SshOut().byte(MSG_CHANNEL_FAILURE).u32(remoteId).toByteArray())
                    }
                    MSG_GLOBAL_REQUEST -> refuseGlobal(p)
                    MSG_KEXINIT -> synchronized(writeLock) { kex(p) }
                    MSG_DISCONNECT -> return disconnectText(p)
                    MSG_IGNORE, MSG_DEBUG, MSG_UNIMPLEMENTED, MSG_EXT_INFO, MSG_CHANNEL_SUCCESS, MSG_CHANNEL_FAILURE -> Unit
                    else -> Unit // a message this client has no use for
                }
            }
            return "DISCONNECTED"
        } catch (e: IOException) {
            return if (closed) "DISCONNECTED" else "CONNECTION LOST: " + (e.message ?: e.javaClass.simpleName).uppercase()
        } catch (e: SshException) {
            return e.message ?: "PROTOCOL ERROR"
        } finally {
            close()
        }
    }

    private fun consumed(n: Int) {
        localWindow -= n
        if (localWindow < LOCAL_WINDOW / 2) {
            val add = LOCAL_WINDOW - localWindow
            localWindow = LOCAL_WINDOW
            sendPacket(SshOut().byte(MSG_CHANNEL_WINDOW_ADJUST).u32(remoteId).u32(add).toByteArray())
        }
    }

    // ------------------------------------------------------------ writing

    private fun sendPacket(payload: ByteArray) {
        synchronized(writeLock) { tp.write(payload) }
    }

    /** Keystrokes to the shell, in pieces the server's window and packet size allow. Not for the reading thread. */
    fun send(data: ByteArray, off: Int = 0, len: Int = data.size) {
        var at = off
        val end = off + len
        while (at < end && !closed) {
            val room = synchronized(windowLock) {
                var waited = 0
                while (remoteWindow <= 0 && !closed && waited < 30) {
                    windowLock.wait(1000)
                    waited++
                }
                minOf(remoteWindow, remoteMax - 64L, (end - at).toLong()).toInt()
            }
            if (room <= 0) throw IOException("SERVER STOPPED READING")
            synchronized(windowLock) { remoteWindow -= room }
            try {
                sendPacket(SshOut().byte(MSG_CHANNEL_DATA).u32(remoteId).string(data, at, room).toByteArray())
            } catch (e: IOException) {
                close()
                throw e
            }
            at += room
        }
    }

    fun resize(cols: Int, rows: Int) {
        if (closed) return
        try {
            sendPacket(SshOut().byte(MSG_CHANNEL_REQUEST).u32(remoteId).string("window-change").bool(false).u32(cols).u32(rows).u32(0).u32(0).toByteArray())
        } catch (_: IOException) {
        }
    }

    fun close() {
        if (closed) return
        closed = true
        try { sock.close() } catch (_: IOException) {}
        synchronized(windowLock) { windowLock.notifyAll() }
    }

    companion object {
        private const val LOCAL_WINDOW = 1L shl 21
        private const val MAX_PACKET = 32768

        const val MSG_DISCONNECT = 1
        const val MSG_IGNORE = 2
        const val MSG_UNIMPLEMENTED = 3
        const val MSG_DEBUG = 4
        const val MSG_SERVICE_REQUEST = 5
        const val MSG_SERVICE_ACCEPT = 6
        const val MSG_EXT_INFO = 7
        const val MSG_KEXINIT = 20
        const val MSG_NEWKEYS = 21
        const val MSG_KEX_INIT = 30 // KEXDH_INIT / KEX_ECDH_INIT
        const val MSG_KEX_REPLY = 31 // KEXDH_REPLY / KEX_ECDH_REPLY
        const val MSG_USERAUTH_REQUEST = 50
        const val MSG_USERAUTH_FAILURE = 51
        const val MSG_USERAUTH_SUCCESS = 52
        const val MSG_USERAUTH_BANNER = 53
        const val MSG_USERAUTH_PK_OK = 60 // also INFO_REQUEST
        const val MSG_USERAUTH_INFO = 60
        const val MSG_USERAUTH_INFO_RESPONSE = 61
        const val MSG_GLOBAL_REQUEST = 80
        const val MSG_REQUEST_FAILURE = 82
        const val MSG_CHANNEL_OPEN = 90
        const val MSG_CHANNEL_OPEN_CONFIRMATION = 91
        const val MSG_CHANNEL_OPEN_FAILURE = 92
        const val MSG_CHANNEL_WINDOW_ADJUST = 93
        const val MSG_CHANNEL_DATA = 94
        const val MSG_CHANNEL_EXTENDED_DATA = 95
        const val MSG_CHANNEL_EOF = 96
        const val MSG_CHANNEL_CLOSE = 97
        const val MSG_CHANNEL_REQUEST = 98
        const val MSG_CHANNEL_SUCCESS = 99
        const val MSG_CHANNEL_FAILURE = 100
    }
}

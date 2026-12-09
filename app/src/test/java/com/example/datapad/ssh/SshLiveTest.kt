package com.example.datapad.ssh

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Talks to a real SSH server. Does nothing unless SSH_LIVE_HOST is set, so the
 * normal test run never touches the network.
 *
 *   SSH_LIVE_HOST=github.com SSH_LIVE_USER=git        : key exchange, host key and the encrypted
 *                                                       login conversation, ending at "no password login".
 *   SSH_LIVE_HOST=... SSH_LIVE_USER=... SSH_LIVE_PASS=... [SSH_LIVE_CMD=...] : a full shell session.
 */
class SshLiveTest {

    @Test
    fun liveServer() {
        val hosts = (System.getenv("SSH_LIVE_HOST") ?: return).split(',')
        for (host in hosts) one(host)
    }

    private fun one(host: String) {
        val user = System.getenv("SSH_LIVE_USER") ?: "git"
        val pass = System.getenv("SSH_LIVE_PASS")
        val port = System.getenv("SSH_LIVE_PORT")?.toInt() ?: 22
        if (pass == null) {
            // Each path the client has, one at a time: (kex, host key, cipher, mac).
            val paths = listOf(
                listOf("ecdh-sha2-nistp256", "ecdsa-sha2-nistp256", "aes128-ctr", "hmac-sha2-256"),
                listOf("diffie-hellman-group14-sha256", "rsa-sha2-512", "aes256-ctr", "hmac-sha2-512"),
                listOf("diffie-hellman-group14-sha256", "rsa-sha2-256", "aes192-ctr", "hmac-sha2-256"),
                listOf("diffie-hellman-group14-sha1", "ssh-rsa", "aes128-ctr", "hmac-sha1"),
                listOf("ecdh-sha2-nistp256", "ecdsa-sha2-nistp256", "aes256-cbc", "hmac-sha2-256"),
                listOf("ecdh-sha2-nistp256", "ecdsa-sha2-nistp256", "aes128-cbc", "hmac-sha1"),
            )
            for (p in paths) {
                val c = SshConnection(host, port, user, onHostKey = { type, fp -> println("HOSTKEY $type $fp"); true }, onBanner = { println("BANNER $it") },
                    kexAlgs = listOf(p[0]), hostKeyAlgs = listOf(p[1]), cipherNames = listOf(p[2]), macNames = listOf(p[3]))
                try {
                    c.connect("x")
                    throw AssertionError("a server that wants no login?")
                } catch (e: SshException) {
                    println("RESULT $host $p -> ${e.message}")
                    // A path the server does not offer is not this client's fault.
                    assertTrue("$host $p: ${e.message}", e.message!!.startsWith("NO COMMON") || e.message!!.contains("NO PASSWORD LOGIN") || e.message!!.contains("WRONG USER"))
                }
            }
            return
        }
        val c = SshConnection(host, port, user, onHostKey = { type, fp -> println("HOSTKEY $type $fp"); true }, onBanner = { println("BANNER $it") })
        c.connect(pass)
        c.openShell(80, 24)
        val out = StringBuilder()
        val t = Thread { c.run(object : SshConnection.Listener {
            override fun onData(b: ByteArray, off: Int, len: Int) { synchronized(out) { out.append(String(b, off, len)) } }
        }) }
        t.start()
        Thread.sleep(1500)
        c.send(((System.getenv("SSH_LIVE_CMD") ?: "echo datapad-$((6*7))") + "\r").toByteArray())
        Thread.sleep(1500)
        c.send("exit\r".toByteArray())
        t.join(5000)
        println("SESSION OUTPUT:\n" + synchronized(out) { out.toString() })
    }
}

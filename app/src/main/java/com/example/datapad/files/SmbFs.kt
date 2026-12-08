package com.example.datapad.files

import android.util.Log
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.NamedPipe
import com.hierynomus.smbj.share.PipeShare
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** The share wants a user name and password (or a better one). */
class AuthNeeded(val host: String, reason: String) : IOException(reason)

/** A sign-in to a server. */
class Login(val user: String, val password: String, val domain: String = "")

/**
 * Windows and Samba shares through smbj. One connection per share, kept for
 * the next listing and dropped when it breaks. [login] says what to sign in
 * with; with nothing saved, a guest sign-in is tried, and a server that wants
 * more raises [AuthNeeded].
 */
class SmbFs(private val login: (host: String) -> Login?) : FileSys {

    private val client by lazy {
        SMBClient(
            SmbConfig.builder()
                .withTimeout(20, TimeUnit.SECONDS)
                .withSoTimeout(60, TimeUnit.SECONDS)
                .build(),
        )
    }

    private val shares = HashMap<String, DiskShare>()

    private val TAG = "SmbFs"

    private val MOST_REPLY = 4 * 1024 * 1024

    private fun key(host: String, share: String) = "$host\\$share".lowercase()

    /** Forget the connections to [host], so the next call signs in again. */
    @Synchronized
    fun disconnect(host: String? = null) {
        val prefix = host?.lowercase()?.plus("\\")
        for (k in shares.keys.toList()) {
            if (prefix != null && !k.startsWith(prefix)) continue
            val s = shares.remove(k) ?: continue
            try { s.treeConnect.session.connection.close(true) } catch (_: Exception) {}
        }
    }

    @Synchronized
    private fun share(host: String, name: String): DiskShare {
        shares[key(host, name)]?.let {
            if (it.isConnected) return it
            shares.remove(key(host, name))
        }
        val saved = login(host)
        try {
            val connection = client.connect(host)
            val session = connection.authenticate(
                if (saved == null) AuthenticationContext.guest()
                else AuthenticationContext(saved.user, saved.password.toCharArray(), saved.domain),
            )
            val share = session.connectShare(name) as? DiskShare ?: throw IOException("NOT A FILE SHARE")
            shares[key(host, name)] = share
            return share
        } catch (e: UnknownHostException) {
            throw IOException("NO SUCH SERVER: $host")
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_BAD_NETWORK_NAME) throw IOException("NO SUCH SHARE: $name")
            Log.i(TAG, "sign-in needed: ${e.status}")
            throw AuthNeeded(host, if (saved == null) "SIGN IN TO $host" else "SIGN-IN REFUSED (${e.status})")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cannot connect: $e")
            // A guest session some servers allow but smbj will not sign for.
            // Anything else (a missing cipher, a dropped link) must not pose as a bad password.
            if (saved == null && e.message?.contains("Guest", ignoreCase = true) == true) throw AuthNeeded(host, "SIGN IN TO $host")
            throw IOException(FileOps.reason(e))
        }
    }

    /** The folders a server offers. A server that wants a sign-in raises [AuthNeeded]. */
    private fun shares(host: String): List<FileItem> {
        val saved = login(host)
        try {
            client.connect(host).use { connection ->
                val session = connection.authenticate(
                    if (saved == null) AuthenticationContext.guest()
                    else AuthenticationContext(saved.user, saved.password.toCharArray(), saved.domain),
                )
                val ipc = session.connectShare("IPC$") as? PipeShare ?: throw IOException("THE SERVER WILL NOT LIST ITS SHARES")
                ipc.use {
                    val pipe = it.open(
                        "srvsvc", SMB2ImpersonationLevel.Impersonation, EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                        null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
                    )
                    pipe.use { p ->
                        ShareList.checkBind(p.transact(ShareList.bind()))
                        p.write(ShareList.request(host))
                        return ShareList.parse(reply(p)).filter { s -> s.browsable }.map { s -> FileItem(s.name, true) }
                    }
                }
            }
        } catch (e: UnknownHostException) {
            throw IOException("NO SUCH SERVER: $host")
        } catch (e: SMBApiException) {
            Log.i(TAG, "no share list: ${e.status}")
            throw AuthNeeded(host, if (saved == null) "SIGN IN TO $host" else "SIGN-IN REFUSED (${e.status})")
        } catch (e: IOException) {
            if (saved == null && e.message == "ACCESS DENIED") throw AuthNeeded(host, "SIGN IN TO $host")
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cannot list shares: $e")
            if (saved == null && e.message?.contains("Guest", ignoreCase = true) == true) throw AuthNeeded(host, "SIGN IN TO $host")
            throw IOException(FileOps.reason(e))
        }
    }

    /** One whole reply from the pipe: its fragments' stubs, joined. */
    private fun reply(pipe: NamedPipe): ByteArray {
        val stub = ByteArrayOutputStream()
        var have = ByteArray(0)
        val buf = ByteArray(8 * 1024)
        while (stub.size() < MOST_REPLY) {
            val whole = have.size >= 16 && have.size >= ShareList.fragmentLength(have)
            if (!whole) {
                val n = pipe.read(buf)
                if (n <= 0) throw IOException("THE SHARE LIST BROKE OFF")
                have += buf.copyOf(n)
                continue
            }
            val length = ShareList.fragmentLength(have)
            if (length < 16) break
            val fragment = have.copyOf(length)
            stub.write(ShareList.stubOf(fragment))
            if (ShareList.isLast(fragment)) return stub.toByteArray()
            have = have.copyOfRange(length, have.size)
        }
        throw IOException("A DAMAGED SHARE LIST")
    }

    /** Runs [work] on the share of [path], turning smbj's errors into ours. */
    private fun <T> on(path: String, work: (DiskShare, String) -> T): T {
        val (host, name, inside) = Paths.netParts(path)
        val share = share(host, name)
        try {
            return work(share, inside)
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_ACCESS_DENIED && login(host) == null) {
                disconnect(host)
                throw AuthNeeded(host, "SIGN IN TO $host")
            }
            throw IOException(e.status.name.removePrefix("STATUS_").replace('_', ' '))
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            disconnect(host)
            throw IOException("CONNECTION LOST: ${FileOps.reason(e)}")
        }
    }

    private fun isDir(attributes: Long) = attributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L

    private fun isLink(attributes: Long) = attributes and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value != 0L

    override fun list(dir: String): List<FileItem> = if (Paths.isServer(dir)) shares(Paths.netParts(dir).first) else on(dir) { share, p ->
        share.list(p).filter { it.fileName != "." && it.fileName != ".." }.map {
            val folder = isDir(it.fileAttributes)
            FileItem(
                it.fileName, folder, if (folder) 0 else it.endOfFile,
                it.lastWriteTime.toEpochMillis(), isLink(it.fileAttributes),
            )
        }
    }

    override fun info(path: String): FileItem? = if (Paths.isServer(path)) FileItem(Paths.netParts(path).first, true) else on(path) { share, p ->
        try {
            val i = share.getFileInformation(p)
            val folder = i.standardInformation.isDirectory
            FileItem(
                Paths.name(path), folder, if (folder) 0 else i.standardInformation.endOfFile,
                i.basicInformation.lastWriteTime.toEpochMillis(), isLink(i.basicInformation.fileAttributes),
            )
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || e.status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND) null
            else throw e
        }
    }

    private fun open(share: DiskShare, p: String, access: AccessMask, how: SMB2CreateDisposition) =
        share.openFile(p, EnumSet.of(access), null, SMB2ShareAccess.ALL, how, null)

    override fun read(path: String): InputStream = on(path) { share, p ->
        val f = open(share, p, AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN)
        object : FilterInputStream(f.inputStream) {
            override fun read(): Int = guarded { super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = guarded { super.read(b, off, len) }
            override fun close() = guarded { try { super.close() } finally { f.close() } }
        }
    }

    override fun write(path: String): OutputStream = on(path) { share, p ->
        val f = open(share, p, AccessMask.GENERIC_WRITE, SMB2CreateDisposition.FILE_OVERWRITE_IF)
        val out = f.outputStream
        object : FilterOutputStream(out) {
            override fun write(b: Int) = guarded { out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = guarded { out.write(b, off, len) }
            override fun close() = guarded { try { out.close() } finally { f.close() } }
        }
    }

    private fun <T> guarded(work: () -> T): T = try {
        work()
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(FileOps.reason(e))
    }

    override fun mkdir(path: String) = on(path) { share, p -> share.mkdir(p) }

    override fun delete(path: String) {
        if (Paths.netParts(path).third.isEmpty()) throw IOException("A SHARE CANNOT BE DELETED")
        val folder = info(path)?.let { it.isDir } ?: return
        on(path) { share, p -> if (folder) share.rmdir(p, false) else share.rm(p) }
    }

    override fun rename(from: String, to: String, replace: Boolean) = on(from) { share, p ->
        share.open(
            p, EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        ).use { it.rename(Paths.netParts(to).third, replace) }
    }

    override fun canRename(from: String, to: String): Boolean {
        if (!Paths.isNet(from) || !Paths.isNet(to)) return false
        val a = Paths.netParts(from)
        val b = Paths.netParts(to)
        return a.first.equals(b.first, true) && a.second.equals(b.second, true)
    }

    override fun scrub(path: String, size: Long, step: (Int) -> Unit) = on(path) { share, p ->
        val random = SecureRandom()
        val buf = ByteArray(64 * 1024)
        open(share, p, AccessMask.GENERIC_WRITE, SMB2CreateDisposition.FILE_OPEN).use { f ->
            var at = 0L
            while (at < size) {
                val n = minOf(size - at, buf.size.toLong()).toInt()
                random.nextBytes(buf)
                f.write(buf, at, 0, n)
                at += n
                step(n)
            }
            f.flush()
        }
    }
}

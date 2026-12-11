package com.example.datapad.media

import com.example.datapad.security.SecureFolder
import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import com.example.datapad.files.Paths
import com.example.datapad.media.tracker.Module
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Where the music comes from: the datapad's own Music folder, which needs no
 * permission, and the device's music library once the user has allowed it from
 * a media tool's menu. Scans run off the main thread.
 */
object MediaLibrary {

    private const val TAG = "MediaLibrary"

    /** What Android's own player can be expected to open. */
    private val EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "mid", "midi", "amr", "3gp", "mp4", "m4v", "mkv", "webm") +
        Module.EXTENSIONS

    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "media-scan") } }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    val permission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    /** What a media tool asks for: the audio library and, from Android 13, the video library too. */
    val permissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun videoPermitted(c: Context) =
        if (Build.VERSION.SDK_INT >= 33) c.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        else permitted(c)

    /** True for a track that is a video: by its file's type, or by coming from the video library. */
    fun isVideo(t: Track): Boolean =
        com.example.datapad.files.FileKind.of(t.path.ifEmpty { t.title }) == com.example.datapad.files.FileKind.VIDEO ||
            t.uri.contains("/video/media/")

    fun permitted(c: Context) = c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** The datapad's own music folder (Android/data/.../files/Music over USB), created on first use. */
    fun folder(c: Context): File =
        (c.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(c.filesDir, "Music")).also { it.mkdirs() }

    /**
     * Where the recorder puts its files: DOCS/Recordings in the folder ZZZ erases
     * when there is one to write to, else the datapad's own
     * (Android/data/.../files/Recordings over USB).
     */
    fun recordings(c: Context): File =
        SecureFolder.docs(c)?.let { File(it, "Recordings") }?.takeIf { it.isDirectory || it.mkdirs() }
            ?: ownRecordings(c)

    private fun ownRecordings(c: Context): File =
        (c.getExternalFilesDir("Recordings") ?: File(c.filesDir, "Recordings")).also { it.mkdirs() }

    /** The recordings, newest first (by when they were made: a renamed one keeps its place), on the main thread. */
    fun scanRecordings(c: Context, done: (List<Track>) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            // Both places: notes made before the folder was chosen stay in sight.
            val folders = listOf(recordings(app), ownRecordings(app)).distinct()
            val list = folders.flatMap { own(it) }.sortedByDescending { File(Uri.parse(it.uri).path ?: "").lastModified() }
            main.post { done(list) }
        }
    }

    /** The videos: those in the datapad's own folder and the device's video library once allowed. Main thread. */
    fun scanVideos(c: Context, done: (List<Track>) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val list = own(folder(app)).filter { isVideo(it) } + if (videoPermitted(app)) videoLibrary(app) else emptyList()
            main.post { done(list) }
        }
    }

    private fun videoLibrary(c: Context): List<Track> {
        val out = ArrayList<Track>()
        val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATA, MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
        )
        try {
            c.contentResolver.query(base, columns, null, null, "${MediaStore.Video.Media.TITLE} COLLATE NOCASE")?.use { q ->
                while (q.moveToNext()) {
                    out += Track(
                        ContentUris.withAppendedId(base, q.getLong(0)).toString(),
                        q.getString(1) ?: "?", "", q.getLong(2),
                        album = q.getString(4) ?: "",
                        file = q.getString(3) ?: "",
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "video library refused", e)
        }
        return out
    }

    /** Scans and hands the tracks to [done] on the main thread. */
    fun scan(c: Context, done: (List<Track>) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val list = own(folder(app)) + if (permitted(app)) library(app) else emptyList()
            main.post { done(list) }
        }
    }

    /** Gives a voice note another name, keeping its type. Returns why not, or null when done. */
    fun renameNote(note: File, name: String): String? {
        val clean = name.trim()
        Paths.badName(clean, true)?.let { return it }
        val to = File(note.parentFile, "$clean.${note.extension}")
        if (to == note) return null
        if (to.exists() && !to.name.equals(note.name, true)) return "THERE IS A NOTE OF THAT NAME"
        return if (note.renameTo(to)) null else "CANNOT RENAME IT"
    }

    fun playable(name: String) = name.substringAfterLast('.', "").lowercase(Locale.US) in EXTENSIONS

    /** Playable files under [dir], by path. */
    private fun own(dir: File): List<Track> = dir.walkTopDown().maxDepth(4)
        .filter { it.isFile && playable(it.name) }
        .sortedBy { it.path.lowercase(Locale.US) }
        .map { tagged(it) }
        .toList()

    // Reading tags opens the file: remembered until the file changes. Scan thread only.
    private val tags = HashMap<String, Pair<Long, Track>>()

    /** An own file with its length, title and artist where it carries them. */
    private fun tagged(f: File): Track {
        val stamp = f.lastModified()
        tags[f.path]?.let { if (it.first == stamp) return it.second }
        var t = Track(Uri.fromFile(f).toString(), f.nameWithoutExtension)
        // Android cannot read a tracker module's tags.
        if (f.extension.lowercase(Locale.US) in Module.EXTENSIONS) return t
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(f.path)
            fun tag(key: Int) = m.extractMetadata(key)?.trim().orEmpty()
            t = t.copy(
                title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE).ifEmpty { t.title },
                artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = tag(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationMs = tag(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0,
            )
        } catch (e: Exception) {
            Log.w(TAG, "no tags in ${f.name}: $e")
        } finally {
            m.release()
        }
        tags[f.path] = stamp to t
        return t
    }

    private fun library(c: Context): List<Track> {
        val out = ArrayList<Track>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DATA,
        )
        try {
            c.contentResolver.query(
                base, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE",
            )?.use { q ->
                while (q.moveToNext()) {
                    val artist = q.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: ""
                    out += Track(
                        ContentUris.withAppendedId(base, q.getLong(0)).toString(),
                        q.getString(1) ?: "?", artist, q.getLong(3),
                        album = q.getString(4)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: "",
                        file = q.getString(5) ?: "",
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "library refused", e)
        }
        return out
    }
}

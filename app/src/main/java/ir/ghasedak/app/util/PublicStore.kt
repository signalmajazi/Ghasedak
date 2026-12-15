package ir.ghasedak.app.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Hands a finished download to the user instead of burying it in app storage.
 *
 * Android 10+ goes through MediaStore with a type specific collection: a video
 * lands in Movies/Ghasedak so it shows up in every gallery, music in
 * Music/Ghasedak, pictures in Pictures/Ghasedak and everything else in
 * Download/Ghasedak. Older releases write to the same public folders when the
 * storage permission is present and fall back to the app's own folder if not.
 */
object PublicStore {

    private const val FOLDER = "Ghasedak"

    /** Returns the location of the saved file (content URI or absolute path), or null. */
    fun save(context: Context, source: File, name: String, mime: String, subDir: String? = null): String? {
        val cleanMime = mime.ifBlank { "application/octet-stream" }
        val tail = buildString {
            append(FOLDER)
            if (!subDir.isNullOrBlank()) {
                append('/')
                append(subDir.split('/', '\\').filter { it.isNotBlank() }.joinToString("/"))
            }
        }
        val relative = kindFolder(cleanMime) + "/" + tail
        val fallback = Environment.DIRECTORY_DOWNLOADS + "/" + tail
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToMediaStore(context, source, name, cleanMime, relative, fallback)
        } else {
            saveToPublicDir(context, source, name, cleanMime, relative)
                ?: saveToAppDir(context, source, name, relative)
        }
    }

    /** Top level public folder that matches the file type. */
    private fun kindFolder(mime: String): String = when {
        mime.startsWith("video/") -> Environment.DIRECTORY_MOVIES
        mime.startsWith("audio/") -> Environment.DIRECTORY_MUSIC
        mime.startsWith("image/") -> Environment.DIRECTORY_PICTURES
        else -> Environment.DIRECTORY_DOWNLOADS
    }

    /** The collection that makes the file visible to the matching system app. */
    private fun collectionFor(mime: String): Uri = when {
        mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    private fun saveToMediaStore(
        context: Context,
        source: File,
        name: String,
        mime: String,
        relative: String,
        fallbackRelative: String
    ): String? {
        preferredMediaStore(context, source, name, mime, relative)?.let { return it }
        // Some vendors refuse the typed collection for a given path; the
        // Downloads collection is the most permissive fallback.
        return preferredMediaStore(
            context, source, name, mime, fallbackRelative,
            collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        )
    }

    private fun preferredMediaStore(
        context: Context,
        source: File,
        name: String,
        mime: String,
        relative: String,
        collection: Uri = collectionFor(mime)
    ): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        val ok = runCatching {
            val out = resolver.openOutputStream(uri)
            if (out == null) {
                false
            } else {
                out.use { sink -> source.inputStream().use { input -> input.copyTo(sink, 256 * 1024) } }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            }
        }.getOrDefault(false)
        if (!ok) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        return uri.toString()
    }

    private fun saveToPublicDir(
        context: Context,
        source: File,
        name: String,
        mime: String,
        relative: String
    ): String? = runCatching {
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStorageDirectory()
        val dir = File(base, relative).apply { mkdirs() }
        if (!dir.isDirectory || !dir.canWrite()) return null
        val target = uniqueFile(dir, name)
        source.inputStream().use { input ->
            target.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
        }
        android.media.MediaScannerConnection.scanFile(
            context, arrayOf(target.absolutePath), arrayOf(mime), null
        )
        target.absolutePath
    }.getOrNull()

    private fun saveToAppDir(context: Context, source: File, name: String, relative: String): String? =
        runCatching {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
            val dir = File(base, relative).apply { mkdirs() }
            val target = uniqueFile(dir, name)
            source.inputStream().use { input ->
                target.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            }
            target.absolutePath
        }.getOrNull()

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (candidate.exists() && i < 500) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }

    /** Opens a stored location whether it is a content URI or a plain path. */
    fun uriOf(context: Context, location: String): Uri? =
        if (location.startsWith("content://")) Uri.parse(location)
        else runCatching {
            androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", File(location)
            )
        }.getOrNull()

    /** A short human readable place for a stored location, for the UI. */
    fun describeLocation(location: String, mime: String): String? {
        if (location.startsWith("content://")) {
            return kindFolder(mime) + "/" + FOLDER
        }
        val parent = File(location).parent ?: return null
        return parent.substringAfter("emulated/0/", parent)
    }
}

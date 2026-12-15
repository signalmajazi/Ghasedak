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
 * Android 10+ goes through MediaStore, so the file shows up in the Files app
 * and every gallery/player can open it. Older releases fall back to the public
 * Downloads folder when the storage permission is present, and to the app's
 * own external folder otherwise.
 */
object PublicStore {

    private const val FOLDER = "Ghasedak"

    /** Returns the location of the saved copy (a content URI or an absolute path), or null. */
    fun save(context: Context, source: File, name: String, mime: String, subDir: String? = null): String? {
        val relative = buildString {
            append(FOLDER)
            if (!subDir.isNullOrBlank()) {
                append('/')
                append(subDir.split('/', '\\').filter { it.isNotBlank() }.joinToString("/"))
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToMediaStore(context, source, name, mime, relative)
        } else {
            saveToDownloads(context, source, name, relative) ?: saveToAppDir(context, source, name, relative)
        }
    }

    private fun saveToMediaStore(
        context: Context,
        source: File,
        name: String,
        mime: String,
        relative: String
    ): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + relative
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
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

    private fun saveToDownloads(
        context: Context,
        source: File,
        name: String,
        relative: String
    ): String? = runCatching {
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(base, relative).apply { mkdirs() }
        if (!dir.isDirectory || !dir.canWrite()) return null
        val target = uniqueFile(dir, name)
        source.inputStream().use { input ->
            target.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
        }
        android.media.MediaScannerConnection.scanFile(
            context, arrayOf(target.absolutePath), null, null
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
}

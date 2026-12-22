package dev.modulo.app.core

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.modulo.app.ModuloApp
import dev.modulo.app.diag.Diagnostics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Automatic backup into the shared folder Documents/Modulo, which Android keeps when the app is
 * uninstalled. Same content as "Export configuration" with the library, gzipped. After a reinstall
 * Android no longer lets us see the old file, so the user picks it (system file picker).
 * shortcut: Android 10+ only (older versions need a storage permission); manual export works everywhere.
 */
class Backup(private val app: ModuloApp) {
    private val stamp = File(app.moduloDir, "backup-at")
    private var pending: Job? = null

    /** Epoch ms of the last backup, or null. */
    fun lastAt(): Long? = runCatching { stamp.readText().toLong() }.getOrNull()

    /** Something worth keeping changed: write within [EVERY_MS] (leaving the app writes at once). */
    @Synchronized fun dirty() {
        if (pending?.isActive == true) return
        pending = app.background.launch { delay(EVERY_MS); auto() }
    }

    @Synchronized fun flush() {
        if (pending?.isActive != true) return
        pending?.cancel(); pending = null
        app.background.launch { auto() }
    }

    private fun auto() {
        if (Build.VERSION.SDK_INT < 29 || !app.settings.bool("autoBackup") || app.library.isEmpty()) return
        runCatching { write() }.onFailure { app.diagnostics.record(Diagnostics.Phase.ADDON, "backup_failed", message = it.toString()) }
    }

    /** Writes a new file first and removes our older ones only when it is complete. */
    @Synchronized fun write() {
        require(Build.VERSION.SDK_INT >= 29) { "Automatic backup needs Android 10; use Export instead" }
        val cr = app.contentResolver
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val name = "modulo-backup-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")) + ".json.gz"
        val uri = checkNotNull(cr.insert(files, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/gzip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })) { "Could not create the backup file" }
        try {
            GZIPOutputStream(checkNotNull(cr.openOutputStream(uri))).use { it.write(app.addons.exportConfig(true).toString().toByteArray()) }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) { cr.delete(uri, null, null); throw e }
        stamp.writeText(System.currentTimeMillis().toString())
        // Without a storage permission this lists only files this installation created.
        cr.query(files, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'modulo-backup-%' AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?",
            arrayOf("$DIR/", app.packageName), null)?.use { c ->
            while (c.moveToNext()) ContentUris.withAppendedId(files, c.getLong(0)).takeIf { it.lastPathSegment != uri.lastPathSegment }?.let { cr.delete(it, null, null) }
        }
    }

    companion object {
        private val DIR = Environment.DIRECTORY_DOCUMENTS + "/Modulo"
        private const val EVERY_MS = 10 * 60_000L
        private const val MAX_BYTES = 100_000_000
        /** Folder the restore picker opens in. */
        val FOLDER: Uri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments%2FModulo")

        /** Plain or gzipped text, size-limited. */
        fun readText(input: InputStream): String {
            val b = input.buffered()
            b.mark(2); val gz = b.read() == 0x1f && b.read() == 0x8b; b.reset()
            val src = if (gz) GZIPInputStream(b) else b
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
            while (true) { val n = src.read(buf); if (n < 0) break; out.write(buf, 0, n); require(out.size() <= MAX_BYTES) { "File too large" } }
            return out.toByteArray().decodeToString()
        }
    }
}

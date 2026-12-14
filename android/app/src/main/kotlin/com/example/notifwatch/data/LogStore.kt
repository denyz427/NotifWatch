package com.example.notifwatch.data

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The recording log: notifications captured in RECORD mode, as plain text in the private file
 * filesDir/logs/notifications.txt (never backed up). Past [MAX_BYTES] the oldest half is dropped.
 * All functions do disk I/O: call them from a background thread.
 */
class LogStore(context: Context) {

    private val filesDir: File = context.applicationContext.filesDir
    val file: File = File(File(filesDir, DIRECTORY), FILE_NAME)
    private val lock = Any()
    @Volatile private var migrated = false

    /**
     * Appends one notification. [ruleName] is the rule that would have fired, or null. A notification
     * the posting app marked secret is logged without its title and text.
     */
    fun append(packageName: String, title: String, text: String, ruleName: String?, contentHidden: Boolean) {
        val entry = buildString {
            append(TIME_FORMAT.format(LocalDateTime.now()))
            append(if (ruleName != null) "  [$ruleName]  " else "  ")
            append(packageName)
            if (contentHidden) {
                append("\n    ").append(HIDDEN_NOTE)
            } else {
                append("\n    title: ").append(title.replace('\n', ' '))
                append("\n    text : ").append(text.replace('\n', ' '))
            }
            append("\n\n")
        }
        synchronized(lock) {
            ensureReady()
            file.appendText(entry)
            if (file.length() > MAX_BYTES) keepNewestHalf()
        }
    }

    /** The newest [maxBytes] of the log, for the screen (a 5 MB text would freeze the UI). */
    fun readTail(maxBytes: Int = 256 * 1024): String = synchronized(lock) {
        ensureReady()
        if (!file.exists()) return ""
        val length = file.length()
        if (length <= maxBytes) return file.readText()
        val buffer = ByteArray(maxBytes)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(length - maxBytes)
            raf.readFully(buffer)
        }
        // The first line is cut in the middle (maybe inside a UTF-8 character): drop it.
        TRUNCATED_MARK + String(buffer, Charsets.UTF_8).substringAfter('\n')
    }

    fun sizeBytes(): Long = synchronized(lock) {
        ensureReady()
        if (file.exists()) file.length() else 0L
    }

    fun clear() = synchronized(lock) {
        ensureReady()
        file.delete()
        Unit
    }

    /** Rewrites the file with its newest half, through a temporary file renamed over it (atomic). */
    private fun keepNewestHalf() {
        val keep = (MAX_BYTES / 2).toInt()
        val buffer = ByteArray(keep)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(raf.length() - keep)
            raf.readFully(buffer)
        }
        val start = buffer.indexOf('\n'.code.toByte()) + 1
        val temp = File(file.parentFile, "$FILE_NAME.tmp")
        temp.outputStream().use { it.write(buffer, start, buffer.size - start) }
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IOException("could not trim the log")
        }
    }

    private fun ensureReady() {
        if (migrated) return
        file.parentFile?.mkdirs()
        val legacy = File(filesDir, LEGACY_FILE_NAME)
        if (legacy.exists()) {
            if (!file.exists()) legacy.renameTo(file) else legacy.delete()
        }
        migrated = true
    }

    companion object {
        /** The folder name is shared with res/xml/file_paths.xml: FileProvider may share only this folder. */
        const val DIRECTORY = "logs"
        const val FILE_NAME = "notifications.txt"
        /** Where version 1 wrote the log, in filesDir; it is moved to [file] on first use. */
        private const val LEGACY_FILE_NAME = "notif_log.txt"
        const val MAX_BYTES = 5L * 1024 * 1024
        private const val TRUNCATED_MARK = "…(older entries not shown)…\n\n"
        private const val HIDDEN_NOTE = "(content hidden: the app marked this notification secret)"

        // Thread-safe; Locale.US keeps the digits ASCII so the log reads the same on every phone.
        private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss", Locale.US)
    }
}

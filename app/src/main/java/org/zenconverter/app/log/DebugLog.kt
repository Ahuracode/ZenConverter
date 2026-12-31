package org.zenconverter.app.log

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Android glue for [AppLog]: process-wide structured logger with a bounded
 * in-memory buffer, append-only persistence in app-private storage with
 * rotation, uncaught-exception capture and Markdown report export/share.
 *
 * Safe to call before [init] (entries stay in memory only). Never log file
 * contents or OCR text; [redact] masks secrets and user paths on store.
 */
object DebugLog {
    private val buffer = LogBuffer()
    private val fileLock = Any()
    @Volatile private var logDir: File? = null
    @Volatile private var sessionStartedAtMs: Long = System.currentTimeMillis()
    @Volatile private var crashHandlerInstalled = false

    fun init(context: Context) {
        sessionStartedAtMs = System.currentTimeMillis()
        logDir = File(context.filesDir, "logs").apply { mkdirs() }
        installCrashHandler()
        info(
            "app", "session started",
            "android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "abi" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
        )
    }

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                error(
                    "crash", "uncaught exception on thread ${thread.name}",
                    error = error
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        vararg context: Pair<String, String>,
        error: Throwable? = null
    ) {
        val entry = buffer.add(
            LogEntry(
                timestampMs = System.currentTimeMillis(),
                level = level,
                tag = tag,
                message = message,
                context = context.toMap(),
                stackTrace = error?.let(::stackTraceOf)
            )
        ) ?: return
        when (level) {
            LogLevel.DEBUG -> Log.d("ZenConverter/$tag", entry.message)
            LogLevel.INFO -> Log.i("ZenConverter/$tag", entry.message)
            LogLevel.WARN -> Log.w("ZenConverter/$tag", entry.message)
            LogLevel.ERROR -> Log.e("ZenConverter/$tag", entry.message)
        }
        appendToFile(entry)
    }

    fun debug(tag: String, message: String, vararg context: Pair<String, String>) =
        log(LogLevel.DEBUG, tag, message, *context)

    fun info(tag: String, message: String, vararg context: Pair<String, String>) =
        log(LogLevel.INFO, tag, message, *context)

    fun warn(
        tag: String, message: String,
        vararg context: Pair<String, String>, error: Throwable? = null
    ) = log(LogLevel.WARN, tag, message, *context, error = error)

    fun error(
        tag: String, message: String,
        vararg context: Pair<String, String>, error: Throwable? = null
    ) = log(LogLevel.ERROR, tag, message, *context, error = error)

    fun entries(): List<LogEntry> = buffer.snapshot()

    fun entryCount(): Int = buffer.size()

    private fun appendToFile(entry: LogEntry) {
        val dir = logDir ?: return
        val line = entry.toLine() + "\n"
        synchronized(fileLock) {
            runCatching {
                val file = File(dir, LOG_FILE)
                if (LogRotation.shouldRotate(file.length(), line.toByteArray(Charsets.UTF_8).size.toLong())) {
                    rotate(dir)
                }
                file.appendText(line, Charsets.UTF_8)
            }
        }
    }

    private fun rotate(dir: File) {
        for (i in LogRotation.MAX_BACKUPS downTo 1) {
            val from = if (i == 1) File(dir, LOG_FILE) else File(dir, "$LOG_FILE.${i - 1}")
            val to = File(dir, "$LOG_FILE.$i")
            if (to.exists()) to.delete()
            if (from.exists()) from.renameTo(to)
        }
    }

    /** Builds the Markdown report text for the current session. */
    fun markdownReport(context: Context): String {
        val version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        }.getOrDefault("unknown")
        return renderMarkdownReport(
            meta = DebugReportMeta(
                appVersion = version,
                device = "${Build.MANUFACTURER} ${Build.MODEL}",
                androidVersion = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                generatedAtMs = System.currentTimeMillis(),
                sessionStartedAtMs = sessionStartedAtMs
            ),
            entries = buffer.snapshot(),
            dropped = buffer.droppedCount()
        )
    }

    /** Writes the report to app-private storage and returns the file. */
    fun writeMarkdownReport(context: Context): File {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "zenconverter-debug-$stamp.md")
        file.writeText(markdownReport(context), Charsets.UTF_8)
        info("log", "markdown report exported", "bytes" to file.length().toString())
        return file
    }

    /** Share intent for the exported .md report (FileProvider URI). */
    fun shareReportIntent(context: Context, chooserTitle: String): Intent {
        val file = writeMarkdownReport(context)
        val uri: Uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private const val LOG_FILE = "app.log"
}

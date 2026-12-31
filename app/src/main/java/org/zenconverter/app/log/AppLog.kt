package org.zenconverter.app.log

import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Advanced structured logging core (pure JVM, no Android dependencies).
 *
 * Entries carry a level, timestamp, tag, message, optional key/value context
 * and an optional stack trace. They live in a bounded in-memory ring buffer
 * and can be rendered as a Markdown debug report for export.
 *
 * Privacy: messages and context values pass through [redact] before they are
 * stored, so obvious secrets (tokens, passwords, keys) and home-directory
 * paths never reach the buffer, the log file or the exported report. Callers
 * must still avoid logging file contents or OCR text.
 */
enum class LogLevel(val priority: Int) {
    DEBUG(10), INFO(20), WARN(30), ERROR(40)
}

data class LogEntry(
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val context: Map<String, String> = emptyMap(),
    val stackTrace: String? = null
) {
    /** One-line plain-text form used for the persisted log file. */
    fun toLine(): String {
        val ctx = if (context.isEmpty()) "" else
            context.entries.joinToString(" ", prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
        val trace = stackTrace?.let { "\n" + it.trimEnd() } ?: ""
        return "${isoUtc(timestampMs)} ${level.name.padEnd(5)} $tag: $message$ctx$trace"
    }
}

fun isoUtc(timestampMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(timestampMs))

private val secretPattern = Regex(
    """(?i)\b(token|password|passwd|secret|api[_-]?key|authorization|bearer)\b\s*[:=]?\s*(?:bearer\s+)?\S+"""
)
private val longHexPattern = Regex("""\b[0-9a-fA-F]{32,}\b""")
private val homePathPattern = Regex("""(?i)(/home/|/Users/|[A-Z]:\\Users\\)[^/\s\\]+""")
private val androidUserPathPattern = Regex("""/storage/emulated/\d+/""")

/** Masks secrets and user-identifying path segments in free text. */
fun redact(text: String): String {
    var out = secretPattern.replace(text) { "${it.groupValues[1]}=***" }
    out = longHexPattern.replace(out, "***")
    out = homePathPattern.replace(out) { it.groupValues[1] + "***" }
    out = androidUserPathPattern.replace(out, "/storage/***/")
    return out
}

fun stackTraceOf(error: Throwable): String {
    val writer = StringWriter()
    error.printStackTrace(PrintWriter(writer))
    return redact(writer.toString().trimEnd())
}

/**
 * Thread-safe bounded ring buffer of log entries with a minimum level.
 * Oldest entries are dropped once [capacity] is exceeded.
 */
class LogBuffer(
    val capacity: Int = DEFAULT_CAPACITY,
    @Volatile var minLevel: LogLevel = LogLevel.DEBUG
) {
    private val lock = Any()
    private val entries = ArrayDeque<LogEntry>()
    private var dropped = 0L

    /** Returns the stored entry, or null when filtered out by [minLevel]. */
    fun add(entry: LogEntry): LogEntry? {
        if (entry.level.priority < minLevel.priority) return null
        val safe = entry.copy(
            message = redact(entry.message),
            context = entry.context.mapValues { redact(it.value) },
            stackTrace = entry.stackTrace?.let(::redact)
        )
        synchronized(lock) {
            entries.addLast(safe)
            while (entries.size > capacity) {
                entries.removeFirst()
                dropped++
            }
        }
        return safe
    }

    fun snapshot(): List<LogEntry> = synchronized(lock) { entries.toList() }

    fun size(): Int = synchronized(lock) { entries.size }

    fun droppedCount(): Long = synchronized(lock) { dropped }

    fun clear() = synchronized(lock) { entries.clear(); dropped = 0 }

    fun countByLevel(): Map<LogLevel, Int> =
        snapshot().groupingBy { it.level }.eachCount()

    companion object {
        const val DEFAULT_CAPACITY = 2000
    }
}

/** Rotation decision for the persisted log file (pure, unit-testable). */
object LogRotation {
    const val MAX_FILE_BYTES: Long = 512L * 1024
    const val MAX_BACKUPS = 2

    fun shouldRotate(currentBytes: Long, incomingBytes: Long, maxBytes: Long = MAX_FILE_BYTES): Boolean =
        currentBytes > 0 && currentBytes + incomingBytes > maxBytes
}

/** Metadata shown at the top of the exported Markdown report. */
data class DebugReportMeta(
    val appVersion: String,
    val device: String,
    val androidVersion: String,
    val generatedAtMs: Long,
    val sessionStartedAtMs: Long
)

private fun mdCell(text: String): String =
    text.replace("\\", "\\\\").replace("|", "\\|")
        .replace("\r\n", "<br>").replace("\n", "<br>").replace("\r", "<br>")

/**
 * Renders the buffer as a structured Markdown debug report: header metadata,
 * a per-level summary, a table of entries and full stack traces.
 */
fun renderMarkdownReport(meta: DebugReportMeta, entries: List<LogEntry>, dropped: Long = 0): String {
    val sb = StringBuilder()
    sb.appendLine("# ZenConverter — Debug Log")
    sb.appendLine()
    sb.appendLine("| Field | Value |")
    sb.appendLine("|---|---|")
    sb.appendLine("| App version | ${mdCell(meta.appVersion)} |")
    sb.appendLine("| Device | ${mdCell(meta.device)} |")
    sb.appendLine("| Android | ${mdCell(meta.androidVersion)} |")
    sb.appendLine("| Session started (UTC) | ${isoUtc(meta.sessionStartedAtMs)} |")
    sb.appendLine("| Report generated (UTC) | ${isoUtc(meta.generatedAtMs)} |")
    sb.appendLine("| Entries | ${entries.size} |")
    if (dropped > 0) sb.appendLine("| Dropped (buffer full) | $dropped |")
    sb.appendLine()
    sb.appendLine("## Summary")
    sb.appendLine()
    val counts = entries.groupingBy { it.level }.eachCount()
    for (level in LogLevel.entries) {
        sb.appendLine("- ${level.name}: ${counts[level] ?: 0}")
    }
    val tags = entries.groupingBy { it.tag }.eachCount().entries.sortedByDescending { it.value }
    if (tags.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("Tags: " + tags.joinToString(", ") { "${it.key} (${it.value})" })
    }
    sb.appendLine()
    sb.appendLine("## Entries")
    sb.appendLine()
    if (entries.isEmpty()) {
        sb.appendLine("_No log entries in this session._")
        return sb.toString()
    }
    sb.appendLine("| Time (UTC) | Level | Tag | Message | Context |")
    sb.appendLine("|---|---|---|---|---|")
    for (entry in entries) {
        val ctx = entry.context.entries.joinToString(", ") { "${it.key}=${it.value}" }
        sb.appendLine(
            "| ${isoUtc(entry.timestampMs)} | ${entry.level.name} | ${mdCell(entry.tag)} " +
                "| ${mdCell(entry.message)} | ${mdCell(ctx)} |"
        )
    }
    val traced = entries.filter { !it.stackTrace.isNullOrBlank() }
    if (traced.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("## Stack traces")
        for (entry in traced) {
            sb.appendLine()
            sb.appendLine("### ${isoUtc(entry.timestampMs)} ${entry.level.name} ${entry.tag}: ${entry.message}")
            sb.appendLine()
            sb.appendLine("```")
            sb.appendLine(entry.stackTrace!!.trimEnd())
            sb.appendLine("```")
        }
    }
    sb.appendLine()
    sb.appendLine("_Generated by ZenConverter's built-in debug logger. " +
        "File contents and OCR text are never logged; secrets and user paths are redacted._")
    return sb.toString()
}

package org.zenconverter.app

import org.zenconverter.app.log.DebugReportMeta
import org.zenconverter.app.log.LogBuffer
import org.zenconverter.app.log.LogEntry
import org.zenconverter.app.log.LogLevel
import org.zenconverter.app.log.LogRotation
import org.zenconverter.app.log.redact
import org.zenconverter.app.log.renderMarkdownReport
import org.zenconverter.app.log.stackTraceOf

// Standalone JVM checks for the advanced debug logger core.
// Run with scripts/run-app-log-tests.sh.
private var checks = 0

private fun expectEq(name: String, actual: Any?, expected: Any?) {
    check(actual == expected) { "$name: expected <$expected> but was <$actual>" }
    checks++
}

private fun expectTrue(name: String, value: Boolean) {
    check(value) { "$name: expected true" }
    checks++
}

private fun entry(level: LogLevel, msg: String, ts: Long = 1_700_000_000_000) =
    LogEntry(ts, level, "test", msg)

private fun checkRingBuffer() {
    val buffer = LogBuffer(capacity = 3)
    repeat(5) { buffer.add(entry(LogLevel.INFO, "m$it")) }
    expectEq("buffer bounded", buffer.size(), 3)
    expectEq("oldest dropped", buffer.snapshot().map { it.message }, listOf("m2", "m3", "m4"))
    expectEq("dropped counted", buffer.droppedCount(), 2L)
    buffer.clear()
    expectEq("clear empties", buffer.size(), 0)
    expectEq("clear resets dropped", buffer.droppedCount(), 0L)
}

private fun checkLevelFiltering() {
    val buffer = LogBuffer(minLevel = LogLevel.WARN)
    expectEq("debug filtered", buffer.add(entry(LogLevel.DEBUG, "d")), null)
    expectEq("info filtered", buffer.add(entry(LogLevel.INFO, "i")), null)
    expectTrue("warn kept", buffer.add(entry(LogLevel.WARN, "w")) != null)
    expectTrue("error kept", buffer.add(entry(LogLevel.ERROR, "e")) != null)
    expectEq("counts by level", buffer.countByLevel(),
        mapOf(LogLevel.WARN to 1, LogLevel.ERROR to 1))
}

private fun checkRedaction() {
    expectTrue("token masked", !redact("token=abc123xyz").contains("abc123xyz"))
    expectTrue("password masked", !redact("password: hunter2").contains("hunter2"))
    expectTrue("api key masked", !redact("api_key=sk-live-123").contains("sk-live-123"))
    expectTrue("bearer masked", !redact("Authorization: Bearer abc.def").contains("abc.def"))
    expectTrue("long hex masked",
        !redact("hash " + "a".repeat(40)).contains("a".repeat(40)))
    expectTrue("home path masked", !redact("/home/ahura/secret.txt").contains("ahura"))
    expectTrue("windows path masked",
        !redact("C:\\Users\\ahura\\file.txt").contains("ahura"))
    expectTrue("android path masked",
        !redact("/storage/emulated/0/Download/x.pdf").contains("emulated/0"))
    expectEq("plain text untouched", redact("conversion finished in 12ms"),
        "conversion finished in 12ms")
    // Redaction also applies on store, not just in the helper.
    val buffer = LogBuffer()
    buffer.add(entry(LogLevel.INFO, "token=supersecret")
        .copy(context = mapOf("k" to "password=hunter2")))
    val stored = buffer.snapshot().single()
    expectTrue("stored message redacted", !stored.message.contains("supersecret"))
    expectTrue("stored context redacted", !stored.context.getValue("k").contains("hunter2"))
}

private fun checkRotation() {
    expectTrue("no rotate when empty", !LogRotation.shouldRotate(0, 10_000_000))
    expectTrue("no rotate under cap", !LogRotation.shouldRotate(100, 100))
    expectTrue("rotate over cap",
        LogRotation.shouldRotate(LogRotation.MAX_FILE_BYTES - 10, 100))
    expectTrue("rotate exactly at cap+1",
        LogRotation.shouldRotate(LogRotation.MAX_FILE_BYTES, 1))
}

private fun checkMarkdownReport() {
    val meta = DebugReportMeta(
        appVersion = "0.2.7 (27)", device = "Google Pixel", androidVersion = "15 (API 35)",
        generatedAtMs = 1_700_000_060_000, sessionStartedAtMs = 1_700_000_000_000
    )
    val entries = listOf(
        entry(LogLevel.INFO, "session started"),
        entry(LogLevel.WARN, "pipe | and\nnewline")
            .copy(context = mapOf("format" to "pdf")),
        entry(LogLevel.ERROR, "boom")
            .copy(stackTrace = "java.lang.RuntimeException: boom\n\tat Test.main(Test.kt:1)")
    )
    val md = renderMarkdownReport(meta, entries, dropped = 4)
    expectTrue("title", md.startsWith("# ZenConverter — Debug Log"))
    expectTrue("version in header", md.contains("0.2.7 (27)"))
    expectTrue("device in header", md.contains("Google Pixel"))
    expectTrue("dropped noted", md.contains("| Dropped (buffer full) | 4 |"))
    expectTrue("summary counts", md.contains("- ERROR: 1") && md.contains("- INFO: 1"))
    expectTrue("pipe escaped", md.contains("pipe \\| and<br>newline"))
    expectTrue("context cell", md.contains("format=pdf"))
    expectTrue("stack trace section", md.contains("## Stack traces"))
    expectTrue("stack trace fenced", md.contains("```\njava.lang.RuntimeException: boom"))
    val empty = renderMarkdownReport(meta, emptyList())
    expectTrue("empty report", empty.contains("_No log entries in this session._"))
}

private fun checkStackTrace() {
    val trace = stackTraceOf(RuntimeException("kaput token=abc123"))
    expectTrue("trace has exception", trace.contains("RuntimeException"))
    expectTrue("trace redacted", !trace.contains("abc123"))
}

private fun checkLineFormat() {
    val line = entry(LogLevel.WARN, "hello")
        .copy(context = mapOf("a" to "1", "b" to "2")).toLine()
    expectTrue("line has level", line.contains("WARN"))
    expectTrue("line has context", line.contains("[a=1 b=2]"))
    expectTrue("line has iso time", line.startsWith("2023-11-14T"))
}

fun main() {
    checkRingBuffer()
    checkLevelFiltering()
    checkRedaction()
    checkRotation()
    checkMarkdownReport()
    checkStackTrace()
    checkLineFormat()
    println("Passed $checks app-log checks")
}

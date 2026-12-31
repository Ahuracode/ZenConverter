package org.zenconverter.app.conversion

import java.util.Locale

/**
 * Pure-JVM document-conversion helpers around blood-anydoc: which inputs it may
 * be tried on, and stripping its Markdown down to plain text for TXT output.
 * Kept out of the Android service/WebView code so they are unit-testable.
 */
object DocumentText {
    /** blood-anydoc's input cap (the Wasm engine rejects anything larger). */
    const val MAX_INPUT_BYTES = 32 * 1024 * 1024

    private val supportedFormats = setOf(
        "csv", "rtf", "docx", "pptx", "xlsx", "odt", "odp", "ods",
        "epub", "pdf", "doc", "ppt", "xls", "xlsb"
    )

    /** Accepts "pdf", ".pdf", " PDF " alike; null/unknown formats are unsupported. */
    fun normalizeFormat(format: String?): String? =
        format?.trim()?.removePrefix(".")?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    fun supports(format: String?): Boolean = normalizeFormat(format) in supportedFormats

    /** Which engine a document conversion runs on, and why. */
    enum class Engine { BLOOD_ANYDOC, INTERNAL_FALLBACK }

    /**
     * Routing decision, logged verbatim in the debug log so the chosen engine
     * is provable from the exported Markdown report. [reason] is a stable
     * machine-readable token, never user content.
     */
    data class RouteDecision(val engine: Engine, val reason: String) {
        val useBloodAnyDoc: Boolean get() = engine == Engine.BLOOD_ANYDOC
    }

    /**
     * blood-anydoc is the PRIMARY engine for every supported document ->
     * TXT/Markdown conversion. The internal Office/PDF service is only a
     * fallback for genuinely unsupported cases, each named in [RouteDecision]:
     * non-text output (blood-anydoc emits Markdown only), unsupported input
     * format, encrypted PDF (no password support in the engine), empty input,
     * or input over the engine's 32 MiB cap. A blood-anydoc runtime failure
     * also falls back, logged by the caller as `blood-anydoc-failed`.
     */
    fun route(
        outputExtension: String?,
        inputFormat: String?,
        inputBytes: Long? = null,
        hasPassword: Boolean = false
    ): RouteDecision {
        val ext = normalizeFormat(outputExtension)
        if (ext != "txt" && ext != "md") {
            return RouteDecision(Engine.INTERNAL_FALLBACK, "unsupported-output")
        }
        if (!supports(inputFormat)) {
            return RouteDecision(Engine.INTERNAL_FALLBACK, "unsupported-input")
        }
        if (hasPassword) {
            return RouteDecision(Engine.INTERNAL_FALLBACK, "encrypted-pdf")
        }
        if (inputBytes != null && inputBytes <= 0L) {
            return RouteDecision(Engine.INTERNAL_FALLBACK, "empty-input")
        }
        if (inputBytes != null && inputBytes > MAX_INPUT_BYTES) {
            return RouteDecision(Engine.INTERNAL_FALLBACK, "input-too-large")
        }
        return RouteDecision(Engine.BLOOD_ANYDOC, "blood-anydoc-primary")
    }

    fun shouldTryAnyDoc(outputExtension: String?, inputFormat: String?): Boolean =
        route(outputExtension, inputFormat).useBloodAnyDoc

    /**
     * PDF inputs: blood-anydoc runs per file, so multi-file PDFs are primary
     * too (parts are concatenated by the caller). Only an encrypted file
     * falls back, since the engine has no password support.
     */
    fun shouldTryAnyDocForPdf(outputExtension: String?, uriCount: Int, hasPassword: Boolean): Boolean =
        uriCount >= 1 && route(outputExtension, "pdf", hasPassword = hasPassword).useBloodAnyDoc

    /** Join per-file blood-anydoc Markdown parts into one TXT/Markdown output. */
    fun combineParts(parts: List<String>, plainText: Boolean): String =
        parts.joinToString("\n\n") { part ->
            (if (plainText) markdownToPlainText(part) else part).trimEnd()
        } + "\n"

    /** Strip Markdown (as emitted by blood-anydoc) down to plain text for TXT output. */
    fun markdownToPlainText(markdown: String): String = markdown.lineSequence()
        .mapNotNull { raw ->
            val line = raw.trimEnd()
            when {
                // Table separator row (|---|---|) and horizontal rules carry no text.
                line.matches(Regex("""^\s*\|?[\s:|-]+\|?\s*$""")) && line.contains('-') -> null
                line.matches(Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")) -> null
                else -> line
                    .replace(Regex("""^#{1,6}\s+"""), "")
                    .replace(Regex("""^>\s?"""), "")
                    .replace(Regex("""^\s*[-*+]\s+"""), "")
                    .replace(Regex("""^\s*\d+[.)]\s+"""), "")
                    .replace(Regex("""!\[([^]]*)]\([^)]*\)"""), "$1")
                    .replace(Regex("""\[([^]]+)]\([^)]*\)"""), "$1")
                    .replace(Regex("""\*\*([^*]+)\*\*"""), "$1")
                    .replace(Regex("""__([^_]+)__"""), "$1")
                    .replace(Regex("""~~([^~]+)~~"""), "$1")
                    .replace(Regex("""`([^`]+)`"""), "$1")
                    .replace(Regex("""^\s*\|\s?"""), "")
                    .replace(Regex("""\s?\|\s*$"""), "")
                    .replace(Regex("""\s*\|\s*"""), "\t")
            }
        }
        .joinToString("\n")
}

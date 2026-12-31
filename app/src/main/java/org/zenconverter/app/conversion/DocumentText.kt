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

    /** blood-anydoc is only a first attempt for TXT/Markdown output; anything else uses the old path. */
    fun shouldTryAnyDoc(outputExtension: String?, inputFormat: String?): Boolean {
        val ext = normalizeFormat(outputExtension) ?: return false
        return (ext == "txt" || ext == "md") && supports(inputFormat)
    }

    /**
     * PDF inputs additionally require a single, unencrypted file: blood-anydoc
     * has no password support and the merge path owns multi-file PDFs.
     */
    fun shouldTryAnyDocForPdf(outputExtension: String?, uriCount: Int, hasPassword: Boolean): Boolean =
        shouldTryAnyDoc(outputExtension, "pdf") && uriCount == 1 && !hasPassword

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

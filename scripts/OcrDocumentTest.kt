package org.zenconverter.app

import org.zenconverter.app.conversion.DocumentText
import org.zenconverter.app.ocr.core.BinaMicroscopy
import org.zenconverter.app.ocr.core.BinaOutputs
import org.zenconverter.app.ocr.core.OcrLine
import org.zenconverter.app.ocr.core.OcrModel
import org.zenconverter.app.ocr.core.OcrPage
import org.zenconverter.app.ocr.core.OcrPageResult
import org.zenconverter.app.ocr.core.PpOcr
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.abs

// Standalone JVM checks for the v0.2.7 OCR/document logic.
// Run with scripts/run-ocr-document-tests.sh (see docs/testing-ocr-document.md).
private var checks = 0

private fun expectEq(name: String, actual: Any?, expected: Any?) {
    check(actual == expected) { "$name: expected <$expected> but was <$actual>" }
    checks++
}

private fun expectTrue(name: String, value: Boolean) {
    check(value) { "$name: expected true" }
    checks++
}

private fun expectClose(name: String, actual: Double, expected: Double) {
    check(abs(actual - expected) < 1e-6) { "$name: expected $expected but was $actual" }
    checks++
}

// ---- OcrModel selection ----------------------------------------------------

private fun checkModelSelection() {
    expectEq("default key", OcrModel.fromKey(null), OcrModel.PersianBina)
    expectEq("unknown key falls back", OcrModel.fromKey("xx_unknown"), OcrModel.PersianBina)
    expectEq("empty key falls back", OcrModel.fromKey(""), OcrModel.PersianBina)
    for (model in OcrModel.entries) {
        expectEq("round trip ${model.key}", OcrModel.fromKey(model.key), model)
    }
    expectTrue("persian is rtl", OcrModel.PersianBina.rtl)
    expectTrue("english is ltr", !OcrModel.EnglishPpOcrV4.rtl)
    expectTrue("latin is ltr", !OcrModel.LatinPpOcrV5.rtl)
    expectEq("english default is latin v5", OcrModel.englishDefault, OcrModel.LatinPpOcrV5)
    expectEq("keys are unique", OcrModel.entries.map { it.key }.toSet().size, OcrModel.entries.size)
}

// ---- PP-OCR charset parsing -------------------------------------------------

private fun checkCharsetParsing() {
    expectEq("empty dict", PpOcr.parseCharset(""), emptyList<String>())
    expectEq("trailing newline", PpOcr.parseCharset("a\nb\nc\n"), listOf("a", "b", "c"))
    expectEq("no trailing newline", PpOcr.parseCharset("a\nb"), listOf("a", "b"))
    expectEq("crlf does not leak", PpOcr.parseCharset("a\r\nb\r\n"), listOf("a", "b"))
    // The en dict's last entry is a single space; it must survive parsing.
    expectEq("space entry preserved", PpOcr.parseCharset("a\n \n"), listOf("a", " "))
    expectEq("multi-char entry", PpOcr.parseCharset("fi\nfl\n"), listOf("fi", "fl"))
}

private fun checkBundledCharsets() {
    val en = PpOcr.parseCharset(File("app/src/main/assets/ocr/en-v4/dict.txt").readText(Charsets.UTF_8))
    expectEq("en dict size", en.size, 95)
    expectEq("en dict last entry is space", en.last(), " ")
    expectTrue("en dict has letters", en.containsAll(listOf("a", "Z", "0", "9")))
    val latin = PpOcr.parseCharset(File("app/src/main/assets/ocr/latin-v5/dict.txt").readText(Charsets.UTF_8))
    expectEq("latin dict size", latin.size, 502)
    expectTrue("latin dict has no CR", latin.none { it.contains('\r') })
    expectTrue("latin dict entries non-empty", latin.all { it.isNotEmpty() })
}

// ---- PP-OCR crop geometry ---------------------------------------------------

private fun checkCropWidth() {
    expectEq("square line", PpOcr.cropWidth(48, 48), 48)
    expectEq("typical line", PpOcr.cropWidth(480, 48), 480)
    expectEq("tall narrow line floors at 8", PpOcr.cropWidth(4, 200), 8)
    expectEq("degenerate height", PpOcr.cropWidth(96, 0), PpOcr.MAX_CROP_WIDTH)
    // Regression: an uncapped width OOMs the batched tensor on banner lines.
    expectEq("banner line capped", PpOcr.cropWidth(20000, 40), PpOcr.MAX_CROP_WIDTH)
    expectTrue("cap keeps batch tensor bounded", 16 * 3 * 48 * PpOcr.MAX_CROP_WIDTH * 4 < 64 * 1024 * 1024)
}

// ---- CTC greedy decode ------------------------------------------------------

private fun probsOf(vararg steps: Int, classes: Int, peak: Float = 0.9f): FloatArray {
    val probs = FloatArray(steps.size * classes) { 0.01f }
    steps.forEachIndexed { t, cls -> probs[t * classes + cls] = peak }
    return probs
}

private fun checkCtcDecode() {
    val charset = listOf("a", "b", "c") // classes: 0 blank, 1..3 charset, 4 appended space
    val classes = 5
    // a a blank a -> "aa" (repeat collapsed, blank separates)
    val (text1, conf1) = PpOcr.ctcGreedyDecode(probsOf(1, 1, 0, 1, classes = classes), 0, 4, classes, charset)
    expectEq("ctc repeat+blank", text1, "aa")
    expectClose("ctc confidence", conf1, 0.9)
    // a space b -> "a b"
    val (text2, _) = PpOcr.ctcGreedyDecode(probsOf(1, 4, 2, classes = classes), 0, 3, classes, charset)
    expectEq("ctc appended space class", text2, "a b")
    // all blank -> empty, zero confidence
    val (text3, conf3) = PpOcr.ctcGreedyDecode(probsOf(0, 0, 0, classes = classes), 0, 3, classes, charset)
    expectEq("ctc all blank", text3, "")
    expectClose("ctc blank confidence", conf3, 0.0)
    // leading/trailing space classes are trimmed
    val (text4, _) = PpOcr.ctcGreedyDecode(probsOf(4, 3, 4, classes = classes), 0, 3, classes, charset)
    expectEq("ctc trims spaces", text4, "c")
    // offset into a batched buffer: second line starts after the first
    val batch = probsOf(1, 2, classes = classes) + probsOf(3, 3, classes = classes)
    val (line2, _) = PpOcr.ctcGreedyDecode(batch, 2 * classes, 2, classes, charset)
    expectEq("ctc batch offset", line2, "c")
    // multi-char charset entries append whole
    val (text5, _) = PpOcr.ctcGreedyDecode(probsOf(1, 2, classes = 3), 0, 2, 3, listOf("fi", "x"))
    expectEq("ctc multi-char entry", text5, "fix")
}

// ---- Reading order (RTL Persian vs LTR English) -----------------------------

private fun box(x0: Double, y0: Double, x1: Double, y1: Double) = doubleArrayOf(x0, y0, x1, y1)

private fun checkReadingOrder() {
    // Two columns, two rows each; column gap is wide.
    val rightTop = box(600.0, 0.0, 900.0, 40.0)
    val rightBottom = box(600.0, 60.0, 900.0, 100.0)
    val leftTop = box(0.0, 0.0, 300.0, 40.0)
    val leftBottom = box(0.0, 60.0, 300.0, 100.0)
    val all = listOf(leftBottom, rightTop, leftTop, rightBottom)
    expectEq(
        "rtl reads right column first",
        BinaMicroscopy.order(all, rtl = true),
        listOf(rightTop, rightBottom, leftTop, leftBottom)
    )
    expectEq(
        "ltr reads left column first",
        BinaMicroscopy.order(all, rtl = false),
        listOf(leftTop, leftBottom, rightTop, rightBottom)
    )
    // Same row, two boxes: RTL takes the rightmost first, LTR the leftmost.
    val row = listOf(box(0.0, 0.0, 200.0, 40.0), box(400.0, 2.0, 600.0, 42.0))
    expectEq("rtl row order", BinaMicroscopy.order(row, rtl = true).map { it[0] }, listOf(400.0, 0.0))
    expectEq("ltr row order", BinaMicroscopy.order(row, rtl = false).map { it[0] }, listOf(0.0, 400.0))
    expectEq("empty input", BinaMicroscopy.order(emptyList(), rtl = false), emptyList<DoubleArray>())
    expectEq("single box", BinaMicroscopy.order(listOf(leftTop), rtl = false), listOf(leftTop))
}

// ---- OCR output writers -----------------------------------------------------

private fun page(number: Int, text: String) = OcrPageResult(
    number, 1000, 1400,
    OcrPage(text, listOf(OcrLine(box(1.0, 2.0, 300.0, 40.0), text, 0.98)), "det_main")
)

private fun checkOutputs() {
    expectEq("txt single page", BinaOutputs.txt(listOf(page(1, "hello"))), "hello\n")
    expectEq(
        "txt multi page ltr markers",
        BinaOutputs.txt(listOf(page(1, "one"), page(2, "two")), rtl = false),
        "=== Page 1 ===\none\n\n=== Page 2 ===\ntwo\n"
    )
    expectTrue(
        "txt multi page rtl markers",
        BinaOutputs.txt(listOf(page(1, "یک"), page(2, "دو"))).contains("=== صفحه 1 ===")
    )
    val json = BinaOutputs.json(listOf(page(1, "say \"hi\" \\ ok")), "scan.png", OcrModel.EnglishPpOcrV4.displayName)
    expectTrue("json names the english model", json.contains("en_PP-OCRv4_mobile_rec"))
    expectTrue("json escapes quotes", json.contains("say \\\"hi\\\" \\\\ ok"))
    expectTrue(
        "json defaults to bina model",
        BinaOutputs.json(listOf(page(1, "x")), "a.png").contains("Bina-0.4-Microscopy")
    )
    // DOCX: LTR output must not carry bidi/rtl markup; RTL output must.
    fun docxXml(rtl: Boolean): String {
        val out = ByteArrayOutputStream()
        BinaOutputs.docx(listOf(page(1, "hello world")), out, rtl = rtl)
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") return zip.readBytes().toString(Charsets.UTF_8)
                entry = zip.nextEntry
            }
        }
        error("document.xml missing")
    }
    expectTrue("docx ltr has no bidi", !docxXml(rtl = false).contains("<w:bidi/>"))
    expectTrue("docx ltr keeps text", docxXml(rtl = false).contains("hello world"))
    expectTrue("docx rtl has bidi", docxXml(rtl = true).contains("<w:bidi/>"))
    val escaped = run {
        val out = ByteArrayOutputStream()
        BinaOutputs.docx(listOf(page(1, "a<b>&c")), out, rtl = false)
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            var entry = zip.nextEntry
            var xml = ""
            while (entry != null) {
                if (entry.name == "word/document.xml") xml = zip.readBytes().toString(Charsets.UTF_8)
                entry = zip.nextEntry
            }
            xml
        }
    }
    expectTrue("docx escapes xml", escaped.contains("a&lt;b&gt;&amp;c"))
}

// ---- blood-anydoc decision logic -------------------------------------------

private fun checkAnyDocDecisions() {
    expectTrue("supports pdf", DocumentText.supports("pdf"))
    expectTrue("supports .PDF with dot/case", DocumentText.supports(".PDF"))
    expectTrue("supports padded docx", DocumentText.supports(" docx "))
    expectTrue("rejects png", !DocumentText.supports("png"))
    expectTrue("rejects null", !DocumentText.supports(null))
    expectTrue("rejects empty", !DocumentText.supports(""))
    expectEq("normalize", DocumentText.normalizeFormat(".XLSX"), "xlsx")

    expectTrue("try anydoc docx->txt", DocumentText.shouldTryAnyDoc("txt", "docx"))
    expectTrue("try anydoc docx->md", DocumentText.shouldTryAnyDoc("md", "docx"))
    expectTrue("no anydoc for pdf output", !DocumentText.shouldTryAnyDoc("pdf", "docx"))
    expectTrue("no anydoc for image input", !DocumentText.shouldTryAnyDoc("txt", "png"))
    expectTrue("no anydoc for docx output", !DocumentText.shouldTryAnyDoc("docx", "pdf"))

    expectTrue("pdf single unencrypted", DocumentText.shouldTryAnyDocForPdf("txt", 1, hasPassword = false))
    expectTrue("pdf encrypted skipped", !DocumentText.shouldTryAnyDocForPdf("txt", 1, hasPassword = true))
    expectTrue("pdf multi-file primary per file", DocumentText.shouldTryAnyDocForPdf("md", 3, hasPassword = false))
    expectTrue("pdf zero files skipped", !DocumentText.shouldTryAnyDocForPdf("md", 0, hasPassword = false))

    // Routing: blood-anydoc primary, internal only as named fallback.
    val primary = DocumentText.route("md", "docx", 1024L)
    expectTrue("route docx->md blood primary", primary.useBloodAnyDoc)
    expectEq("route primary reason", primary.reason, "blood-anydoc-primary")
    expectTrue("route pdf->txt blood primary", DocumentText.route("txt", "pdf", 2048L).useBloodAnyDoc)
    expectTrue("route xlsx->md blood primary", DocumentText.route("md", "xlsx").useBloodAnyDoc)
    val pdfOut = DocumentText.route("pdf", "docx")
    expectTrue("route docx->pdf internal", !pdfOut.useBloodAnyDoc)
    expectEq("route pdf output reason", pdfOut.reason, "unsupported-output")
    expectEq("route png reason", DocumentText.route("txt", "png").reason, "unsupported-input")
    expectEq("route encrypted reason", DocumentText.route("txt", "pdf", hasPassword = true).reason, "encrypted-pdf")
    expectEq("route empty reason", DocumentText.route("txt", "docx", 0L).reason, "empty-input")
    expectEq(
        "route too large reason",
        DocumentText.route("md", "docx", DocumentText.MAX_INPUT_BYTES + 1L).reason,
        "input-too-large"
    )
    expectTrue(
        "route exactly at cap still primary",
        DocumentText.route("md", "docx", DocumentText.MAX_INPUT_BYTES.toLong()).useBloodAnyDoc
    )
    expectEq(
        "combine md parts",
        DocumentText.combineParts(listOf("# A\n", "# B"), plainText = false),
        "# A\n\n# B\n"
    )
    expectEq(
        "combine txt parts strips markdown",
        DocumentText.combineParts(listOf("# A", "**B**"), plainText = true),
        "A\n\nB\n"
    )
}

// ---- Markdown to plain text -------------------------------------------------

private fun checkMarkdownToPlainText() {
    val md = """
        # Title
        ## Section **bold** and `code` and ~~gone~~
        > quoted [link](https://example.com) text
        - first item
        1. numbered item
        ![alt text](image.png)
        | Name | Value |
        |---|---|
        | alpha | 1 |
        ---
        plain line
    """.trimIndent()
    val plain = DocumentText.markdownToPlainText(md)
    expectTrue("heading stripped", plain.lines()[0] == "Title")
    expectTrue("bold/code/strike stripped", plain.contains("Section bold and code and gone"))
    expectTrue("quote+link stripped", plain.contains("quoted link text"))
    expectTrue("bullet stripped", plain.contains("\nfirst item"))
    expectTrue("numbering stripped", plain.contains("\nnumbered item"))
    expectTrue("image alt kept, no bang", plain.contains("alt text") && !plain.contains("!alt"))
    expectTrue("table header tabbed", plain.contains("Name\tValue"))
    expectTrue("table row tabbed", plain.contains("alpha\t1"))
    expectTrue("table separator dropped", !plain.contains("---"))
    expectTrue("no markdown residue", !plain.contains("**") && !plain.contains("]("))
    expectEq("empty markdown", DocumentText.markdownToPlainText(""), "")
    expectEq("persian text untouched", DocumentText.markdownToPlainText("# سلام\nمتن **فارسی**"), "سلام\nمتن فارسی")
}

fun main() {
    checkModelSelection()
    checkCharsetParsing()
    checkBundledCharsets()
    checkCropWidth()
    checkCtcDecode()
    checkReadingOrder()
    checkOutputs()
    checkAnyDocDecisions()
    checkMarkdownToPlainText()
    println("Passed $checks OCR/document checks.")
}

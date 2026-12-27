package org.zenconverter.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import org.zenconverter.app.conversion.TargetId
import org.zenconverter.app.ocr.core.BinaMicroscopy
import org.zenconverter.app.ocr.core.BinaModels
import org.zenconverter.app.ocr.core.OcrPageResult
import org.zenconverter.app.ocr.core.U8Image
import java.io.File
import java.io.OutputStream

/** OCR output formats offered for image and PDF inputs. */
enum class OcrOutputFormat(val extension: String, val mimeType: String) {
    Txt("txt", "text/plain"),
    Docx("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    Pdf("pdf", "application/pdf"),
    Json("json", "application/json");

    companion object {
        fun forTarget(id: TargetId?): OcrOutputFormat? = when (id) {
            TargetId.OcrTxt -> Txt
            TargetId.OcrDocx -> Docx
            TargetId.OcrPdf -> Pdf
            TargetId.OcrJson -> Json
            else -> null
        }
    }
}

/**
 * Android glue for the on-device Persian OCR (Bina 0.4 Microscopy by Reza2kn,
 * CC BY-NC 4.0). The models ship in `assets/ocr/bina/`; inference runs on ONNX
 * Runtime's CPU provider through the pure-Kotlin port in `ocr.core`.
 */
object BinaOcr {
    private const val ASSET_DIR = "ocr/bina"
    private const val FONT_ASSET = "fonts/Vazirmatn-Regular.ttf"

    /** ONNX Runtime's arm64 library crashes under the x86 emulator's ARM translation (see ADR 0019). */
    fun isLikelyEmulator(): Boolean {
        val fp = Build.FINGERPRINT.orEmpty()
        val hw = Build.HARDWARE.orEmpty()
        return fp.startsWith("generic") || fp.contains("emulator") || fp.contains("sdk_gphone") ||
            hw.contains("goldfish") || hw.contains("ranchu") || Build.PRODUCT.orEmpty().contains("sdk")
    }

    fun open(context: Context, threads: Int = defaultThreads()): BinaMicroscopy {
        val assets = context.assets
        fun bytes(name: String) = assets.open("$ASSET_DIR/$name").use { it.readBytes() }
        val models = BinaModels(
            detMain = bytes("det_main.onnx"),
            detPrint = bytes("det_print.onnx"),
            reader = bytes("reader.int8.onnx"),
            vocabJson = String(bytes("vocab.json"), Charsets.UTF_8)
        )
        return BinaMicroscopy(models, single = false, threads = threads)
    }

    private fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    /** Bitmap to RGB bytes; transparent pixels are composited onto white first. */
    fun toRgb(bitmap: Bitmap): U8Image {
        val w = bitmap.width
        val h = bitmap.height
        val out = ByteArray(w * h * 3)
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                val a = p ushr 24
                var r = p shr 16 and 0xFF
                var g = p shr 8 and 0xFF
                var b = p and 0xFF
                if (a != 0xFF) {
                    r = (r * a + 255 * (255 - a) + 127) / 255
                    g = (g * a + 255 * (255 - a) + 127) / 255
                    b = (b * a + 255 * (255 - a) + 127) / 255
                }
                val o = (y * w + x) * 3
                out[o] = r.toByte(); out[o + 1] = g.toByte(); out[o + 2] = b.toByte()
            }
        }
        return U8Image(w, h, 3, out)
    }

    /**
     * Text PDF: Vazirmatn, right-to-left paragraphs laid out by StaticLayout (which
     * shapes Arabic script), A4 pages; each source page starts a new PDF page.
     */
    fun writePdf(context: Context, pages: List<OcrPageResult>, out: OutputStream) {
        val typeface = runCatching { Typeface.createFromAsset(context.assets, FONT_ASSET) }.getOrDefault(Typeface.DEFAULT)
        val pageW = 595
        val pageH = 842
        val margin = 48
        val contentW = pageW - 2 * margin
        val body = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = 12f
            color = Color.BLACK
        }
        val header = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = 9f
            color = Color.GRAY
        }
        val doc = PdfDocument()
        try {
            var pdfPageNo = 0
            for (src in pages) {
                val text = src.page.text
                val layout = StaticLayout.Builder.obtain(text, 0, text.length, body, contentW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setTextDirection(TextDirectionHeuristics.RTL)
                    .setLineSpacing(0f, 1.35f)
                    .setIncludePad(true)
                    .build()
                val headerLayout = if (pages.size > 1) {
                    val label = "صفحه ${src.pageNumber}"
                    StaticLayout.Builder.obtain(label, 0, label.length, header, contentW)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setTextDirection(TextDirectionHeuristics.RTL)
                        .build()
                } else null
                var line = 0
                do {
                    pdfPageNo++
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pdfPageNo).create())
                    val canvas = page.canvas
                    val top = margin.toFloat()
                    if (headerLayout != null) {
                        canvas.save()
                        canvas.translate(margin.toFloat(), (margin - 28).toFloat())
                        headerLayout.draw(canvas)
                        canvas.restore()
                    }
                    if (layout.lineCount > 0 && line < layout.lineCount) {
                        val startY = layout.getLineTop(line)
                        var endLine = line
                        while (endLine < layout.lineCount &&
                            layout.getLineBottom(endLine) - startY <= pageH - 2 * margin
                        ) endLine++
                        if (endLine == line) endLine = line + 1
                        val endY = layout.getLineBottom(endLine - 1)
                        canvas.save()
                        canvas.translate(margin.toFloat(), top - startY)
                        canvas.clipRect(0f, startY.toFloat(), contentW.toFloat(), endY.toFloat())
                        layout.draw(canvas)
                        canvas.restore()
                        line = endLine
                    }
                    doc.finishPage(page)
                } while (line < layout.lineCount)
            }
            if (pdfPageNo == 0) {
                doc.finishPage(doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()))
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    fun writePdf(context: Context, pages: List<OcrPageResult>, file: File) {
        file.outputStream().use { writePdf(context, pages, it) }
    }
}

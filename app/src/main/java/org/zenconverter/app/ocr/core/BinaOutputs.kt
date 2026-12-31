package org.zenconverter.app.ocr.core

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One OCR'd source page together with the pixel size it was read at. */
data class OcrPageResult(val pageNumber: Int, val width: Int, val height: Int, val page: OcrPage)

/** TXT, JSON and DOCX writers for OCR results. Pure JVM (the PDF writer lives in the app layer). */
object BinaOutputs {
    fun pageMarker(n: Int, rtl: Boolean = true): String =
        if (rtl) "=== صفحه ${n} ===" else "=== Page ${n} ==="

    /** Plain text; with more than one page every page starts with a page marker. */
    fun txt(pages: List<OcrPageResult>, rtl: Boolean = true): String {
        if (pages.size == 1) return pages[0].page.text + "\n"
        return pages.joinToString("\n\n") { pageMarker(it.pageNumber, rtl) + "\n" + it.page.text } + "\n"
    }

    private fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch < ' ' -> sb.append(String.format("\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    private fun num(v: Double): String {
        if (v == Math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) return v.toLong().toString() + ".0"
        return v.toString()
    }

    /** Per page: detector, text and lines with box [x0, y0, x1, y1] (source pixels), text, confidence. */
    fun json(pages: List<OcrPageResult>, sourceName: String, modelName: String = "Reza2kn/Bina-0.4-Microscopy"): String {
        val sb = StringBuilder()
        sb.append("{\n \"source\": ").append(jsonString(sourceName)).append(",\n")
        sb.append(" \"model\": ").append(jsonString(modelName)).append(",\n")
        sb.append(" \"pages\": [")
        pages.forEachIndexed { pi, p ->
            if (pi > 0) sb.append(',')
            sb.append("\n  {\n   \"page\": ").append(p.pageNumber)
            sb.append(",\n   \"width\": ").append(p.width)
            sb.append(",\n   \"height\": ").append(p.height)
            sb.append(",\n   \"detector\": ").append(jsonString(p.page.detector))
            sb.append(",\n   \"text\": ").append(jsonString(p.page.text))
            sb.append(",\n   \"lines\": [")
            p.page.lines.forEachIndexed { li, l ->
                if (li > 0) sb.append(',')
                sb.append("\n    {\"box\": [").append(l.box.joinToString(", ") { num(it) }).append("], ")
                sb.append("\"text\": ").append(jsonString(l.text)).append(", ")
                sb.append("\"confidence\": ").append(num(l.confidence)).append('}')
            }
            sb.append(if (p.page.lines.isEmpty()) "]" else "\n   ]")
            sb.append("\n  }")
        }
        sb.append(if (pages.isEmpty()) "]\n}\n" else "\n ]\n}\n")
        return sb.toString()
    }

    private fun xml(s: String): String = buildString {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> if (ch >= ' ' || ch == '\t') append(ch)
            }
        }
    }

    /**
     * Minimal WordprocessingML package: one OCR line per paragraph, a page break
     * between source pages; [rtl] paragraphs are bidi/right-aligned, LTR ones are not.
     */
    fun docx(pages: List<OcrPageResult>, out: OutputStream, rtl: Boolean = true) {
        val font = "Tahoma"
        val body = StringBuilder()
        pages.forEachIndexed { i, p ->
            val pPr = if (rtl) "<w:pPr><w:bidi/></w:pPr>" else ""
            val rPr = if (rtl) "<w:rPr><w:rtl/></w:rPr>" else ""
            if (i > 0) body.append("<w:p>$pPr<w:r><w:br w:type=\"page\"/></w:r></w:p>")
            val lines = p.page.text.split('\n').filter { it.isNotEmpty() }
            if (lines.isEmpty()) body.append("<w:p>$pPr</w:p>")
            for (line in lines) {
                body.append("<w:p>$pPr<w:r>$rPr<w:t xml:space=\"preserve\">")
                    .append(xml(line)).append("</w:t></w:r></w:p>")
            }
        }
        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="709" w:footer="709" w:gutter="0"/>${if (rtl) "<w:bidi/>" else ""}</w:sectPr></w:body></w:document>"""
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="$font" w:hAnsi="$font" w:cs="$font" w:eastAsia="$font"/><w:sz w:val="24"/><w:szCs w:val="24"/><w:lang w:val="en-US" w:bidi="fa-IR"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:bidi/><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:pPr><w:bidi/></w:pPr><w:rPr><w:rtl/></w:rPr></w:style></w:styles>"""
        val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>"""
        val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""
        val docRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"""
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("[Content_Types].xml", contentTypes)
            put("_rels/.rels", rels)
            put("word/document.xml", document)
            put("word/_rels/document.xml.rels", docRels)
            put("word/styles.xml", styles)
        }
    }
}

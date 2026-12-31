package org.zenconverter.app.ocr.core

import kotlin.math.max

/**
 * Pure-JVM PP-OCR recognition helpers: charset parsing, CTC greedy decoding and
 * line-crop geometry. Kept out of [BinaMicroscopy] so they are unit-testable
 * without ONNX Runtime or Android.
 */
object PpOcr {
    /** Recognition crop height the PP-OCR mobile models were trained on. */
    const val CROP_HEIGHT = 48

    /**
     * Widest recognition crop fed to the model. Without a cap, a very long
     * detected line (e.g. a full-width banner) makes the batched input tensor
     * n*3*48*width floats — 16 lines at width 10000 is ~368 MB and OOMs.
     * Wider lines are downscaled to this width instead.
     */
    const val MAX_CROP_WIDTH = 3200

    /**
     * Parse a PP-OCR dict.txt: one entry per line, in class order after the CTC
     * blank. A trailing newline does not add an entry, CRLF line endings do not
     * leak '\r' into entries, and a single-space entry (the en dict's last line)
     * is preserved.
     */
    fun parseCharset(dictText: String): List<String> {
        if (dictText.isEmpty()) return emptyList()
        val lines = dictText.split('\n').map { it.removeSuffix("\r") }
        return if (lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    /** Width of a [cropW]x[cropH] line resized to [CROP_HEIGHT], clamped to [8, MAX_CROP_WIDTH]. */
    fun cropWidth(cropW: Int, cropH: Int): Int {
        val scaled = Math.rint(cropW * CROP_HEIGHT.toDouble() / max(1, cropH)).toInt()
        return scaled.coerceIn(8, MAX_CROP_WIDTH)
    }

    /**
     * CTC greedy decode of one line: [probs] holds [tLen] steps of [classes]
     * probabilities starting at [offset]; class 0 is the blank, classes 1..N map
     * to [charset], and a class past the charset is PaddleOCR's appended space.
     * Returns the trimmed text and the mean probability of the kept characters
     * (0.0 when nothing was kept).
     */
    fun ctcGreedyDecode(
        probs: FloatArray,
        offset: Int,
        tLen: Int,
        classes: Int,
        charset: List<String>
    ): Pair<String, Double> {
        val sb = StringBuilder()
        var confSum = 0.0
        var kept = 0
        var prev = -1
        for (t in 0 until tLen) {
            val base = offset + t * classes
            var bi = 0
            var bv = probs[base]
            for (q in 1 until classes) {
                val v = probs[base + q]
                if (v > bv) { bv = v; bi = q }
            }
            if (bi != 0 && bi != prev) {
                sb.append(if (bi - 1 < charset.size) charset[bi - 1] else " ")
                confSum += bv.toDouble()
                kept++
            }
            prev = bi
        }
        return sb.toString().trim() to (if (kept > 0) confSum / kept else 0.0)
    }
}

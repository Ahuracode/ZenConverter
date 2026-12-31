package org.zenconverter.app.ocr.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class OcrLine(val box: DoubleArray, val text: String, val confidence: Double)

data class OcrPage(val text: String, val lines: List<OcrLine>, val detector: String)

/** Recognition head plugged into the shared DB line detectors. */
enum class ReaderKind {
    /** Bina 0.4 Persian reader: 64-px gray crops, log-probs, RTL flip. */
    BinaPersian,

    /** PP-OCR CTC reader (Apache-2.0): 48-px BGR crops, probabilities, LTR. */
    PpOcr
}

/** Model files as bytes (Android assets) or read from disk. */
class BinaModels(
    val detMain: ByteArray,
    val detPrint: ByteArray,
    val reader: ByteArray,
    val vocabJson: String,
    val readerKind: ReaderKind = ReaderKind.BinaPersian,
    /** PP-OCR charset, one entry per class after the CTC blank; unused for Bina. */
    val charset: List<String> = emptyList()
)

/**
 * Kotlin port of `microscopy.py` (Bina 0.4 Microscopy, Reza2kn, CC BY-NC 4.0):
 * two DB-style line detectors, a 64-px CTC line reader, greedy decoding, RTL
 * reading order and duplicate clean-up. ONNX Runtime only; pure JVM code so the
 * same file runs in the app and in the JVM parity harness.
 *
 * Not thread-safe: run one page at a time per instance. Close it when done.
 */
class BinaMicroscopy(
    models: BinaModels,
    private val single: Boolean = false,
    threads: Int = 4
) : AutoCloseable {
    private class Det(val name: String, val thr: Float, val hf: Double, val session: OrtSession)

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val readerKind = models.readerKind
    private val alpha: List<String> =
        if (readerKind == ReaderKind.PpOcr) models.charset else parseVocab(models.vocabJson)
    private val readerSession: OrtSession
    private val dets: List<Det>

    init {
        // Local-only app: never let ONNX Runtime emit telemetry events.
        runCatching { env.setTelemetry(false) }
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) }
        val created = ArrayList<OrtSession>()
        try {
            readerSession = env.createSession(models.reader, opts).also { created += it }
            val list = ArrayList<Det>()
            list += Det("det_main.onnx", 0.3f, 1.6, env.createSession(models.detMain, opts).also { created += it })
            if (!single) {
                list += Det("det_print.onnx", 0.2f, 1.9, env.createSession(models.detPrint, opts).also { created += it })
            }
            dets = list
        } catch (t: Throwable) {
            created.forEach { runCatching { it.close() } }
            throw t
        } finally {
            opts.close()
        }
    }

    override fun close() {
        runCatching { readerSession.close() }
        dets.forEach { runCatching { it.session.close() } }
    }

    /**
     * OCR one page. [cancelled] is polled between stages and reader batches (it ends
     * the call with a CancellationException); [onProgress] receives 0..1 for this page.
     */
    fun recognize(
        rgb: U8Image,
        cancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {}
    ): OcrPage {
        val gray = BinaImageOps.toGray(rgb)
        val outs = dets.mapIndexed { i, d ->
            checkCancel(cancelled)
            val n = dets.size.toFloat()
            run(rgb, gray, d, cancelled) { f -> onProgress((i + f) / n) }
        }
        fun score(p: OcrPage) = p.lines.filter { it.confidence >= 0.8 }
            .sumOf { cpLen(it.text) * it.confidence }
        var best = outs[0]
        for (r in outs.drop(1)) if (score(r) > score(best)) best = r
        return best
    }

    private fun checkCancel(cancelled: () -> Boolean) {
        if (cancelled()) throw java.util.concurrent.CancellationException("OCR cancelled")
    }

    private fun run(rgb: U8Image, gray: U8Image, det: Det, cancelled: () -> Boolean, onProgress: (Float) -> Unit): OcrPage {
        val boxes = order(lines(rgb, det), rtl = readerKind == ReaderKind.BinaPersian)
        checkCancel(cancelled)
        onProgress(0.3f)
        val reads = if (boxes.isEmpty()) emptyList()
            else if (readerKind == ReaderKind.PpOcr) readPpOcr(rgb, boxes, cancelled, onProgress = { f -> onProgress(0.3f + 0.7f * f) })
            else read(gray, boxes, cancelled, onProgress = { f: Float -> onProgress(0.3f + 0.7f * f) })
        onProgress(1f)
        var lines = ArrayList<OcrLine>()
        for (i in boxes.indices) {
            val (t, c) = reads[i]
            if (pyStrip(t).isNotEmpty() && c >= 0.5) {
                lines += OcrLine(DoubleArray(4) { round1(boxes[i][it]) }, t, round4(c))
            }
        }
        lines = ArrayList(clean(lines))
        return OcrPage(lines.joinToString("\n") { it.text }, lines, det.name)
    }

    // -- detection: DB-style kernel map at 1/2 resolution -> line boxes
    private fun lines(rgb: U8Image, det: Det, longSide: Int = 1024, wf: Double = 0.6): List<DoubleArray> {
        val oh = rgb.height
        val ow = rgb.width
        val sc = min(1.0, longSide.toDouble() / max(oh, ow))
        val h = max(32, (Math.rint(oh * sc / 32)).toInt() * 32)
        val w = max(32, (Math.rint(ow * sc / 32)).toInt() * 32)
        val resized = BinaImageOps.resize(rgb, w, h, BinaImageOps.Interp.AREA)
        val plane = w * h
        val fb = FloatBuffer.allocate(3 * plane)
        val arr = fb.array()
        for (i in 0 until plane) for (c in 0 until 3) {
            arr[c * plane + i] = (resized.data[i * 3 + c].toInt() and 0xFF).toFloat() / 127.5f - 1f
        }
        val ph: Int
        val pw: Int
        val prob: FloatArray
        OnnxTensor.createTensor(env, fb, longArrayOf(1, 3, h.toLong(), w.toLong())).use { x ->
            det.session.run(mapOf("x" to x), setOf("prob")).use { res ->
                val t = res.get(0) as OnnxTensor
                val shape = t.info.shape
                ph = shape[2].toInt(); pw = shape[3].toInt()
                val buf = t.floatBuffer
                prob = FloatArray(buf.remaining()).also { buf.get(it) }
            }
        }
        val mask = BooleanArray(ph * pw) { prob[it] > det.thr }
        val cc = BinaImageOps.connectedComponents8(mask, pw, ph)
        // Gather pixel lists per label in raster order (as np.nonzero(lab == i)).
        val counts = IntArray(cc.count)
        for (l in cc.labels) if (l > 0) counts[l]++
        val starts = IntArray(cc.count + 1)
        for (i in 1 until cc.count) starts[i + 1] = starts[i] + counts[i]
        val fill = starts.copyOf()
        val px = IntArray(starts[cc.count])
        for (p in cc.labels.indices) { val l = cc.labels[p]; if (l > 0) px[fill[l]++] = p }
        val fx = ow.toDouble() / pw
        val fy = oh.toDouble() / ph
        val boxes = ArrayList<DoubleArray>()
        for (i in 1 until cc.count) {
            if (cc.areas[i] < 4) continue
            val n = counts[i]
            val xs = IntArray(n) { px[starts[i] + it] % pw }
            val ys = IntArray(n) { px[starts[i] + it] / pw }
            val r = BinaImageOps.minAreaRect(xs, ys)
            val lh = r.kh * det.hf
            val bw = r.kw + wf * lh
            val b = doubleArrayOf(
                max(0.0, (r.cx - bw / 2) * fx), max(0.0, (r.cy - lh / 2) * fy),
                min(ow.toDouble(), (r.cx + bw / 2) * fx), min(oh.toDouble(), (r.cy + lh / 2) * fy)
            )
            if (b[2] - b[0] >= 2 && b[3] - b[1] >= 2) boxes += b
        }
        return boxes
    }

    // -- reading: 64-px line crops, batched by width, CTC greedy decode
    private fun read(
        gray: U8Image,
        boxes: List<DoubleArray>,
        cancelled: () -> Boolean,
        onProgress: (Float) -> Unit,
        batch: Int = 32
    ): List<Pair<String, Double>> {
        val crops = boxes.map { cropLine64(gray, it) }
        val res = arrayOfNulls<Pair<String, Double>>(crops.size)
        val idx = crops.indices.sortedBy { crops[it].width }
        var k = 0
        while (k < idx.size) {
            checkCancel(cancelled)
            val ids = idx.subList(k, min(k + batch, idx.size))
            val ws = ids.map { crops[it].width }
            val p = (ceil(ws.max() / 8.0) * 8).toInt()
            val n = ids.size
            val x = FloatBuffer.allocate(n * 64 * p)
            val xa = x.array()
            for (j in 0 until n) {
                val c = crops[ids[j]]
                for (yy in 0 until 64) System.arraycopy(c.data, yy * c.width, xa, (j * 64 + yy) * p, c.width)
            }
            val wsBuf = LongBuffer.wrap(LongArray(n) { ws[it].toLong() })
            OnnxTensor.createTensor(env, x, longArrayOf(n.toLong(), 1, 64, p.toLong())).use { xt ->
                OnnxTensor.createTensor(env, wsBuf, longArrayOf(n.toLong())).use { wt ->
                    readerSession.run(mapOf("x" to xt, "widths" to wt)).use { out ->
                        val lpT = out.get(0) as OnnxTensor
                        val lnT = out.get(1) as OnnxTensor
                        val shape = lpT.info.shape
                        val tLen = shape[1].toInt()
                        val cls = shape[2].toInt()
                        val lpb = lpT.floatBuffer
                        val lp = FloatArray(lpb.remaining()).also { lpb.get(it) }
                        val lnb = lnT.longBuffer
                        val ln = LongArray(lnb.remaining()).also { lnb.get(it) }
                        for (j in 0 until n) {
                            val len = ln[j].toInt()
                            val sb = StringBuilder()
                            var confSum = 0.0
                            var kept = 0
                            var prev = -1
                            for (t in 0 until len) {
                                val base = (j * tLen + t) * cls
                                var bi = 0
                                var bv = lp[base]
                                for (q in 1 until cls) { val v = lp[base + q]; if (v > bv) { bv = v; bi = q } }
                                if (bi != 0 && bi != prev) {
                                    sb.append(alpha[bi - 1])
                                    confSum += exp(bv.toDouble()).toFloat().toDouble()
                                    kept++
                                }
                                prev = bi
                            }
                            val text = BinaRtl.flip(sb.toString(), baseRtl = true)
                            res[ids[j]] = text to (if (kept > 0) confSum / kept else 0.0)
                        }
                    }
                }
            }
            k += batch
            onProgress(min(k, idx.size).toFloat() / idx.size)
        }
        return res.map { it!! }
    }


    // -- PP-OCR reading: 48-px BGR line crops, CTC greedy decode over probabilities
    private fun readPpOcr(
        rgb: U8Image,
        boxes: List<DoubleArray>,
        cancelled: () -> Boolean,
        onProgress: (Float) -> Unit,
        batch: Int = 16
    ): List<Pair<String, Double>> {
        val crops = boxes.map { cropLine48(rgb, it) }
        val res = arrayOfNulls<Pair<String, Double>>(crops.size)
        val idx = crops.indices.sortedBy { crops[it].width }
        var k = 0
        while (k < idx.size) {
            checkCancel(cancelled)
            val ids = idx.subList(k, min(k + batch, idx.size))
            val p = ids.maxOf { crops[it].width }
            val n = ids.size
            val x = FloatBuffer.allocate(n * 3 * 48 * p)
            val xa = x.array()
            for (j in 0 until n) {
                val c = crops[ids[j]]
                for (ch in 0 until 3) {
                    // Model was trained on BGR (PaddleOCR DecodeImage img_mode=BGR).
                    val src = 2 - ch
                    for (yy in 0 until 48) {
                        val dst = ((j * 3 + ch) * 48 + yy) * p
                        for (xx in 0 until c.width) {
                            val v = c.data[(yy * c.width + xx) * 3 + src].toInt() and 0xFF
                            xa[dst + xx] = (v / 255f - 0.5f) / 0.5f
                        }
                    }
                }
            }
            OnnxTensor.createTensor(env, x, longArrayOf(n.toLong(), 3, 48, p.toLong())).use { xt ->
                readerSession.run(mapOf("x" to xt)).use { out ->
                    val t = out.get(0) as OnnxTensor
                    val shape = t.info.shape
                    val tLen = shape[1].toInt()
                    val cls = shape[2].toInt()
                    val buf = t.floatBuffer
                    val probs = FloatArray(buf.remaining()).also { buf.get(it) }
                    for (j in 0 until n) {
                        val sb = StringBuilder()
                        var confSum = 0.0
                        var kept = 0
                        var prev = -1
                        for (tIdx in 0 until tLen) {
                            val base = (j * tLen + tIdx) * cls
                            var bi = 0
                            var bv = probs[base]
                            for (q in 1 until cls) { val v = probs[base + q]; if (v > bv) { bv = v; bi = q } }
                            if (bi != 0 && bi != prev) {
                                // Class past the charset is PaddleOCR's appended space.
                                sb.append(if (bi - 1 < alpha.size) alpha[bi - 1] else " ")
                                confSum += bv.toDouble()
                                kept++
                            }
                            prev = bi
                        }
                        res[ids[j]] = sb.toString().trim() to (if (kept > 0) confSum / kept else 0.0)
                    }
                }
            }
            k += batch
            onProgress(min(k, idx.size).toFloat() / idx.size)
        }
        return res.map { it!! }
    }

    private fun cropLine48(rgb: U8Image, box: DoubleArray, padY: Double = 0.15, padX: Double = 0.05): U8Image {
        val height = box[3] - box[1]
        val ix0 = floor(box[0] - padX * height).toInt(); val ix1 = ceil(box[2] + padX * height).toInt()
        val iy0 = floor(box[1] - padY * height).toInt(); val iy1 = ceil(box[3] + padY * height).toInt()
        val cw = max(1, ix1 - ix0); val ch = max(1, iy1 - iy0)
        val sx0 = max(0, ix0); val sy0 = max(0, iy0)
        val sx1 = min(rgb.width, ix1); val sy1 = min(rgb.height, iy1)
        val canvas = ByteArray(cw * ch * 3) { 255.toByte() }
        if (sx1 > sx0 && sy1 > sy0) {
            for (y in sy0 until sy1) {
                System.arraycopy(
                    rgb.data, (y * rgb.width + sx0) * 3,
                    canvas, ((y - iy0) * cw + (sx0 - ix0)) * 3, (sx1 - sx0) * 3
                )
            }
        }
        val width = max(8, Math.rint(cw * 48.0 / ch).toInt())
        return BinaImageOps.resize(
            U8Image(cw, ch, 3, canvas), width, 48,
            if (ch > 48) BinaImageOps.Interp.AREA else BinaImageOps.Interp.LINEAR
        )
    }

    private class Crop(val width: Int, val data: FloatArray)

    private fun isDarkLine(gray: U8Image, box: DoubleArray): Boolean {
        val hgt = gray.height
        val wid = gray.width
        val y0 = max(0, box[1].toInt()); val y1 = min(hgt, box[3].toInt() + 1)
        val x0 = max(0, box[0].toInt()); val x1 = min(wid, box[2].toInt() + 1)
        if (y1 <= y0 || x1 <= x0) return false
        val hist = LongArray(256)
        for (y in y0 until y1) for (x in x0 until x1) hist[gray.at(x, y)]++
        val n = (y1 - y0).toLong() * (x1 - x0)
        val cum = LongArray(256)
        var s = 0L
        for (i in 0 until 256) { s += hist[i]; cum[i] = s }
        fun searchRight(v: Long): Double {
            // np.searchsorted(cum, v, side="right"): first index with cum[i] > v
            var lo = 0; var hi = 256
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (cum[mid] <= v) lo = mid + 1 else hi = mid }
            return lo.toDouble()
        }
        fun pct(q: Double): Double {
            val xq = q * (n - 1)
            val i = floor(xq).toLong()
            val g = xq - i
            val lo = searchRight(i)
            val hi = searchRight(min(i + 1, n - 1))
            return lo + g * (hi - lo)
        }
        val lo = pct(0.02); val med = pct(0.5); val hi = pct(0.98)
        return hi - med > 2 * (med - lo) + 8
    }

    private fun cropLine64(gray: U8Image, box: DoubleArray, padY: Double = 0.2, padX: Double = 0.3): Crop {
        val x0 = box[0]; val y0 = box[1]; val x1 = box[2]; val y1 = box[3]
        val height = y1 - y0
        val ix0 = floor(x0 - padX * height).toInt(); val ix1 = ceil(x1 + padX * height).toInt()
        val iy0 = floor(y0 - padY * height).toInt(); val iy1 = ceil(y1 + padY * height).toInt()
        val cw = ix1 - ix0; val ch = iy1 - iy0
        val hgt = gray.height; val wid = gray.width
        val sx0 = max(0, ix0); val sy0 = max(0, iy0); val sx1 = min(wid, ix1); val sy1 = min(hgt, iy1)
        val dark = isDarkLine(gray, box)
        val canvas = ByteArray(cw * ch) { (if (dark) 0 else 255).toByte() }
        if (sx1 > sx0 && sy1 > sy0) {
            for (y in sy0 until sy1) {
                System.arraycopy(gray.data, y * wid + sx0, canvas, (y - iy0) * cw + (sx0 - ix0), sx1 - sx0)
            }
        }
        val width = max(1, Math.rint(cw * 64.0 / ch).toInt())
        val r = BinaImageOps.resize(
            U8Image(cw, ch, 1, canvas), width, 64,
            if (ch > 64) BinaImageOps.Interp.AREA else BinaImageOps.Interp.LINEAR
        )
        val out = FloatArray(width * 64)
        for (i in out.indices) {
            val v = (r.data[i].toInt() and 0xFF).toFloat() / 255f
            out[i] = if (dark) v else 1f - v
        }
        return Crop(width, out)
    }

    companion object {
        /** Right-to-left reading order: columns at gaps > colg line heights, then rows. */
        fun order(boxes: List<DoubleArray>, colg: Double = 0.4, rowt: Double = 0.55, rtl: Boolean = true): List<DoubleArray> {
            fun cut(bs: List<DoubleArray>): List<DoubleArray> {
                if (bs.size <= 1) return bs
                val hh = median(bs.map { it[3] - it[1] })
                val ivs = bs.map { doubleArrayOf(it[0], it[2]) }
                    .sortedWith(compareBy<DoubleArray>({ it[0] }, { it[1] }))
                val merged = arrayListOf(ivs[0].copyOf())
                for (iv in ivs.drop(1)) {
                    if (iv[0] <= merged.last()[1] + colg * hh) merged.last()[1] = max(merged.last()[1], iv[1])
                    else merged += iv.copyOf()
                }
                if (merged.size > 1) {
                    val out = ArrayList<DoubleArray>()
                    for (m in if (rtl) merged.sortedBy { -it[0] } else merged.sortedBy { it[0] }) {
                        out += cut(bs.filter { it[0] >= m[0] - 1 && it[2] <= m[1] + 1 })
                    }
                    return out
                }
                class Row(var c: Double, val b: ArrayList<DoubleArray>)
                val rows = ArrayList<Row>()
                for (b in bs.sortedBy { (it[1] + it[3]) / 2 }) {
                    val c = (b[1] + b[3]) / 2
                    if (rows.isNotEmpty() && c - rows.last().c < rowt * hh) {
                        val r = rows.last()
                        r.b += b
                        r.c = r.b.map { (it[1] + it[3]) / 2 }.average()
                    } else {
                        rows += Row(c, arrayListOf(b))
                    }
                }
                return rows.flatMap { r -> if (rtl) r.b.sortedBy { -it[2] } else r.b.sortedBy { it[0] } }
            }
            return if (boxes.isEmpty()) emptyList() else cut(boxes)
        }

        /** Drop tiny noise boxes and duplicate reads of the same text. */
        fun clean(input: List<OcrLine>): List<OcrLine> {
            if (input.isEmpty()) return input
            val hs = input.map { it.box[3] - it.box[1] }
            val ws = input.map { max(1, cpLen(it.text.replace(" ", ""))).toDouble() }
            val o = hs.indices.sortedBy { hs[it] }
            val c = DoubleArray(o.size)
            var acc = 0.0
            for (i in o.indices) { acc += ws[o[i]]; c[i] = acc }
            val half = c.last() / 2
            var pos = c.indexOfFirst { it >= half }
            if (pos < 0) pos = c.size - 1
            val med = hs[o[pos]]
            val lines = input.filter { it.box[3] - it.box[1] >= 0.4 * med }

            fun ios(a: DoubleArray, b: DoubleArray): Double {
                val iw = min(a[2], b[2]) - max(a[0], b[0])
                val ih = min(a[3], b[3]) - max(a[1], b[1])
                if (iw <= 0 || ih <= 0) return 0.0
                return iw * ih / max(1e-6, min((a[2] - a[0]) * (a[3] - a[1]), (b[2] - b[0]) * (b[3] - b[1])))
            }
            val drop = HashSet<Int>()
            for (i in lines.indices) {
                val a = lines[i]
                val la = cpLen(a.text)
                for (j in lines.indices) {
                    val b = lines[j]
                    val lb = cpLen(b.text)
                    if (i == j || j in drop || la > lb || (la == lb && i > j)) continue
                    if (ios(a.box, b.box) > 0.5 &&
                        BinaFuzz.partialRatio(a.text.replace(" ", ""), b.text.replace(" ", "")) >= 80
                    ) {
                        drop += i
                        break
                    }
                }
            }
            return lines.filterIndexed { i, _ -> i !in drop }
        }

        private fun median(v: List<Double>): Double {
            val s = v.sorted()
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
        }

        internal fun cpLen(s: String): Int = s.codePointCount(0, s.length)

        private fun round1(v: Double): Double = BigDecimal(v).setScale(1, RoundingMode.HALF_EVEN).toDouble()
        private fun round4(v: Double): Double = BigDecimal(v).setScale(4, RoundingMode.HALF_EVEN).toDouble()

        /** Python's str.strip(): whitespace per str.isspace(). */
        internal fun pyStrip(s: String): String {
            fun ws(c: Char) = c in "\t\n\u000b\u000c\r\u001c\u001d\u001e\u001f \u0085\u00a0\u1680\u2028\u2029\u202f\u205f\u3000" ||
                c in '\u2000'..'\u200a'
            return s.trim { ws(it) }
        }

        /** Reads the "chars" array of vocab.json without a JSON library. */
        fun parseVocab(json: String): List<String> {
            val key = json.indexOf("\"chars\"")
            require(key >= 0) { "vocab.json has no chars" }
            var i = json.indexOf('[', key) + 1
            val out = ArrayList<String>()
            while (i < json.length) {
                val ch = json[i]
                when {
                    ch == ']' -> return out
                    ch == '"' -> {
                        val sb = StringBuilder()
                        i++
                        while (json[i] != '"') {
                            if (json[i] == '\\') {
                                i++
                                when (val e = json[i]) {
                                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                                    'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                                    'u' -> { sb.append(json.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                                    else -> sb.append(e)
                                }
                            } else sb.append(json[i])
                            i++
                        }
                        out += sb.toString()
                        i++
                    }
                    else -> i++
                }
            }
            error("unterminated chars array")
        }
    }
}

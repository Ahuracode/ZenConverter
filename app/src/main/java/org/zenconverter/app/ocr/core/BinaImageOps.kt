package org.zenconverter.app.ocr.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/** Interleaved 8-bit image: [channels] is 1 (gray) or 3 (RGB), row-major. */
class U8Image(val width: Int, val height: Int, val channels: Int, val data: ByteArray) {
    init {
        require(data.size == width * height * channels) { "bad image buffer" }
    }

    fun at(x: Int, y: Int, c: Int = 0): Int = data[(y * width + x) * channels + c].toInt() and 0xFF

    companion object {
        /** From ARGB ints (Android Bitmap.getPixels / BufferedImage.getRGB). Alpha is ignored. */
        fun rgbFromArgb(width: Int, height: Int, argb: IntArray): U8Image {
            val out = ByteArray(width * height * 3)
            for (i in 0 until width * height) {
                val p = argb[i]
                out[i * 3] = (p ushr 16 and 0xFF).toByte()
                out[i * 3 + 1] = (p ushr 8 and 0xFF).toByte()
                out[i * 3 + 2] = (p and 0xFF).toByte()
            }
            return U8Image(width, height, 3, out)
        }
    }
}

/**
 * Image primitives that reproduce, bit for bit where practical, the OpenCV / Pillow
 * calls used by Bina's `microscopy.py`: `Image.convert("L")`, `cv2.resize`
 * (INTER_AREA / INTER_LINEAR on uint8), `cv2.connectedComponentsWithStats` and
 * `cv2.minAreaRect`. Pure JVM code.
 */
object BinaImageOps {
    private const val COEF_BITS = 11
    private const val COEF_SCALE = 1 shl COEF_BITS

    /** Pillow's ITU-R 601-2 luma: (R*19595 + G*38470 + B*7471 + 0x8000) >> 16. */
    fun toGray(rgb: U8Image): U8Image {
        require(rgb.channels == 3)
        val n = rgb.width * rgb.height
        val out = ByteArray(n)
        val d = rgb.data
        for (i in 0 until n) {
            val r = d[i * 3].toInt() and 0xFF
            val g = d[i * 3 + 1].toInt() and 0xFF
            val b = d[i * 3 + 2].toInt() and 0xFF
            out[i] = ((r * 19595 + g * 38470 + b * 7471 + 0x8000) ushr 16).toByte()
        }
        return U8Image(rgb.width, rgb.height, 1, out)
    }

    /** C's lrint / OpenCV cvRound: round half to even. */
    private fun cvRound(v: Double): Int = Math.rint(v).toInt()
    private fun cvRound(v: Float): Int = Math.rint(v.toDouble()).toInt()
    private fun sat8(v: Int): Byte = (if (v < 0) 0 else if (v > 255) 255 else v).toByte()

    enum class Interp { AREA, LINEAR }

    /** `cv2.resize(src, (dw, dh), interpolation=...)` for uint8 images. */
    fun resize(src: U8Image, dw: Int, dh: Int, interp: Interp): U8Image {
        if (dw == src.width && dh == src.height) return U8Image(dw, dh, src.channels, src.data.copyOf())
        val invScaleX = dw.toDouble() / src.width
        val invScaleY = dh.toDouble() / src.height
        val scaleX = 1.0 / invScaleX
        val scaleY = 1.0 / invScaleY
        val iscaleX = cvRound(scaleX).coerceAtLeast(0)
        val iscaleY = cvRound(scaleY).coerceAtLeast(0)
        val areaFast = abs(scaleX - iscaleX) < Math.ulp(1.0) && abs(scaleY - iscaleY) < Math.ulp(1.0)
        var mode = interp
        if (mode == Interp.LINEAR && areaFast && iscaleX == 2 && iscaleY == 2) mode = Interp.AREA
        if (mode == Interp.AREA && scaleX >= 1 && scaleY >= 1) {
            return if (areaFast) resizeAreaFast(src, dw, dh, iscaleX, iscaleY)
            else resizeAreaGeneric(src, dw, dh, scaleX, scaleY)
        }
        return resizeLinearFixed(src, dw, dh, scaleX, scaleY, invScaleX, invScaleY, mode == Interp.AREA)
    }

    private fun resizeAreaFast(src: U8Image, dw: Int, dh: Int, sx: Int, sy: Int): U8Image {
        val cn = src.channels
        val out = ByteArray(dw * dh * cn)
        val area = sx * sy
        val scale = 1f / area
        for (dy in 0 until dh) for (dx in 0 until dw) for (c in 0 until cn) {
            var sum = 0
            for (yy in 0 until sy) for (xx in 0 until sx) sum += src.at(dx * sx + xx, dy * sy + yy, c)
            val v = if (sx == 2 && sy == 2) (sum + 2) shr 2 else cvRound(sum * scale)
            out[(dy * dw + dx) * cn + c] = sat8(v)
        }
        return U8Image(dw, dh, cn, out)
    }

    private class AreaTab(val di: IntArray, val si: IntArray, val alpha: FloatArray)

    private fun areaTab(ssize: Int, dsize: Int, scale: Double): AreaTab {
        val di = ArrayList<Int>()
        val si = ArrayList<Int>()
        val al = ArrayList<Float>()
        for (dx in 0 until dsize) {
            val fsx1 = dx * scale
            val fsx2 = fsx1 + scale
            val cellWidth = min(scale, ssize - fsx1)
            var sx1 = ceil(fsx1).toInt()
            var sx2 = floor(fsx2).toInt()
            sx2 = min(sx2, ssize - 1)
            sx1 = min(sx1, sx2)
            if (sx1 - fsx1 > 1e-3) {
                di.add(dx); si.add(sx1 - 1); al.add(((sx1 - fsx1) / cellWidth).toFloat())
            }
            for (sx in sx1 until sx2) {
                di.add(dx); si.add(sx); al.add((1.0 / cellWidth).toFloat())
            }
            if (fsx2 - sx2 > 1e-3) {
                di.add(dx); si.add(sx2); al.add((min(min(fsx2 - sx2, 1.0), cellWidth) / cellWidth).toFloat())
            }
        }
        return AreaTab(di.toIntArray(), si.toIntArray(), al.toFloatArray())
    }

    private fun resizeAreaGeneric(src: U8Image, dw: Int, dh: Int, scaleX: Double, scaleY: Double): U8Image {
        val cn = src.channels
        val xt = areaTab(src.width, dw, scaleX)
        val yt = areaTab(src.height, dh, scaleY)
        val out = ByteArray(dw * dh * cn)
        val buf = FloatArray(dw * cn)
        val sum = FloatArray(dw * cn)
        var prevDy = yt.di[0]
        fun flush(dy: Int) {
            val base = dy * dw * cn
            for (i in 0 until dw * cn) out[base + i] = sat8(cvRound(sum[i]))
        }
        for (j in yt.di.indices) {
            val beta = yt.alpha[j]
            val dy = yt.di[j]
            val sy = yt.si[j]
            java.util.Arrays.fill(buf, 0f)
            val rowBase = sy * src.width * cn
            for (k in xt.di.indices) {
                val dxn = xt.di[k] * cn
                val sxn = rowBase + xt.si[k] * cn
                val alpha = xt.alpha[k]
                for (c in 0 until cn) buf[dxn + c] += (src.data[sxn + c].toInt() and 0xFF) * alpha
            }
            if (dy != prevDy) {
                flush(prevDy)
                for (i in 0 until dw * cn) sum[i] = beta * buf[i]
                prevDy = dy
            } else {
                for (i in 0 until dw * cn) sum[i] += beta * buf[i]
            }
        }
        flush(prevDy)
        return U8Image(dw, dh, cn, out)
    }

    /** Index + fixed-point weight tables of OpenCV's linear (or "area" upscale) resize. */
    private fun linearTab(ssize: Int, dsize: Int, scale: Double, invScale: Double, areaMode: Boolean, clampEdges: Boolean): Pair<IntArray, ShortArray> {
        val ofs = IntArray(dsize)
        val alpha = ShortArray(dsize * 2)
        for (d in 0 until dsize) {
            var sx: Int
            var f: Float
            if (!areaMode) {
                f = ((d + 0.5) * scale - 0.5).toFloat()
                sx = floor(f.toDouble()).toInt()
                f -= sx
            } else {
                sx = floor(d * scale).toInt()
                f = ((d + 1) - (sx + 1) * invScale).toFloat()
                f = if (f <= 0) 0f else f - floor(f.toDouble()).toFloat()
            }
            // OpenCV clamps the x table only; y rows are clamped when they are read.
            if (clampEdges) {
                if (sx < 0) { f = 0f; sx = 0 }
                if (sx >= ssize - 1) { f = 0f; sx = ssize - 1 }
            }
            ofs[d] = sx
            alpha[d * 2] = cvRound((1f - f) * COEF_SCALE).toShort()
            alpha[d * 2 + 1] = cvRound(f * COEF_SCALE).toShort()
        }
        return ofs to alpha
    }

    private fun resizeLinearFixed(
        src: U8Image, dw: Int, dh: Int, scaleX: Double, scaleY: Double,
        invScaleX: Double, invScaleY: Double, areaMode: Boolean
    ): U8Image {
        val cn = src.channels
        val (xofs, xa) = linearTab(src.width, dw, scaleX, invScaleX, areaMode, true)
        val (yofs, ya) = linearTab(src.height, dh, scaleY, invScaleY, areaMode, false)
        val sw = src.width
        // Horizontal pass for every source row that is needed (cached lazily).
        val rows = arrayOfNulls<IntArray>(src.height)
        fun hrow(sy: Int): IntArray {
            rows[sy]?.let { return it }
            val r = IntArray(dw * cn)
            val base = sy * sw * cn
            for (dx in 0 until dw) {
                val sx = xofs[dx]
                val a0 = xa[dx * 2].toInt()
                val a1 = xa[dx * 2 + 1].toInt()
                val sx1 = if (sx + 1 < sw) sx + 1 else sx
                for (c in 0 until cn) {
                    val s0 = src.data[base + sx * cn + c].toInt() and 0xFF
                    val s1 = src.data[base + sx1 * cn + c].toInt() and 0xFF
                    r[dx * cn + c] = if (sx + 1 < sw) s0 * a0 + s1 * a1 else s0 * COEF_SCALE
                }
            }
            rows[sy] = r
            return r
        }
        val out = ByteArray(dw * dh * cn)
        for (dy in 0 until dh) {
            val sy = yofs[dy]
            val b0 = ya[dy * 2].toInt()
            val b1 = ya[dy * 2 + 1].toInt()
            val r0 = hrow(sy.coerceIn(0, src.height - 1))
            val r1 = hrow((sy + 1).coerceIn(0, src.height - 1))
            val base = dy * dw * cn
            for (i in 0 until dw * cn) {
                // VResizeLinearVec_32s8u: ((S0>>4)*b0 >> 16) + ((S1>>4)*b1 >> 16) + 2 >> 2
                val v = ((((r0[i] shr 4) * b0) shr 16) + (((r1[i] shr 4) * b1) shr 16) + 2) shr 2
                out[base + i] = sat8(v)
            }
            if (dy > 0) { val prev = yofs[dy - 1]; if (prev in 0 until sy - 1) rows[prev] = null }
        }
        return U8Image(dw, dh, cn, out)
    }

    /** `cv2.connectedComponentsWithStats(mask, 8)`: labels numbered in raster order of first pixel. */
    class Components(val count: Int, val labels: IntArray, val areas: IntArray)

    fun connectedComponents8(mask: BooleanArray, w: Int, h: Int): Components {
        val labels = IntArray(w * h)
        val areas = ArrayList<Int>()
        areas.add(0)
        var next = 1
        val stack = IntArray(w * h)
        for (start in 0 until w * h) {
            if (!mask[start] || labels[start] != 0) continue
            val lab = next++
            var sp = 0
            stack[sp++] = start
            labels[start] = lab
            var area = 0
            while (sp > 0) {
                val p = stack[--sp]
                area++
                val px = p % w
                val py = p / w
                for (dy in -1..1) {
                    val ny = py + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        val nx = px + dx
                        if (nx < 0 || nx >= w) continue
                        val q = ny * w + nx
                        if (mask[q] && labels[q] == 0) {
                            labels[q] = lab
                            stack[sp++] = q
                        }
                    }
                }
            }
            areas.add(area)
        }
        return Components(next, labels, areas.toIntArray())
    }

    /**
     * Minimum-area rectangle of integer points, as `cv2.minAreaRect`, reduced to what
     * Bina needs: centre, the side that runs nearer horizontal ([kw]) and the side that
     * runs nearer vertical ([kh]).
     */
    class Rect(val cx: Double, val cy: Double, val kw: Double, val kh: Double)

    fun minAreaRect(xs: IntArray, ys: IntArray): Rect {
        val n = xs.size
        val idx = (0 until n).sortedWith(compareBy<Int>({ xs[it] }, { ys[it] }))
        // Andrew's monotone chain on integer coordinates.
        val hull = IntArray(2 * n + 2)
        var k = 0
        fun cross(o: Int, a: Int, b: Int): Long =
            (xs[a] - xs[o]).toLong() * (ys[b] - ys[o]) - (ys[a] - ys[o]).toLong() * (xs[b] - xs[o])
        for (i in idx) {
            while (k >= 2 && cross(hull[k - 2], hull[k - 1], i) <= 0) k--
            hull[k++] = i
        }
        val lower = k + 1
        for (t in idx.indices.reversed()) {
            val i = idx[t]
            while (k >= lower && cross(hull[k - 2], hull[k - 1], i) <= 0) k--
            hull[k++] = i
        }
        val m = if (n > 1) k - 1 else 1
        val hx = DoubleArray(m) { xs[hull[it]].toDouble() }
        val hy = DoubleArray(m) { ys[hull[it]].toDouble() }
        if (m == 1) return Rect(hx[0], hy[0], 0.0, 0.0)
        if (m == 2) {
            val dx = hx[1] - hx[0]
            val dy = hy[1] - hy[0]
            val len = sqrt(dx * dx + dy * dy)
            val vertical = atan2(abs(dy), abs(dx)) >= Math.PI / 4
            return Rect((hx[0] + hx[1]) / 2, (hy[0] + hy[1]) / 2, if (vertical) 0.0 else len, if (vertical) len else 0.0)
        }
        var best: Rect? = null
        var bestArea = Double.MAX_VALUE
        for (e in 0 until m) {
            val ex = hx[(e + 1) % m] - hx[e]
            val ey = hy[(e + 1) % m] - hy[e]
            val len = sqrt(ex * ex + ey * ey)
            if (len == 0.0) continue
            val ux = ex / len
            val uy = ey / len
            var minU = Double.MAX_VALUE; var maxU = -Double.MAX_VALUE
            var minV = Double.MAX_VALUE; var maxV = -Double.MAX_VALUE
            for (i in 0 until m) {
                val u = hx[i] * ux + hy[i] * uy
                val v = -hx[i] * uy + hy[i] * ux
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val wU = maxU - minU
            val hV = maxV - minV
            val area = wU * hV
            if (area < bestArea) {
                bestArea = area
                val cu = (minU + maxU) / 2
                val cv = (minV + maxV) / 2
                val cx = cu * ux - cv * uy
                val cy = cu * uy + cv * ux
                val edgeVertical = atan2(abs(uy), abs(ux)) >= Math.PI / 4
                best = if (edgeVertical) Rect(cx, cy, hV, wU) else Rect(cx, cy, wU, hV)
            }
        }
        return best!!
    }
}

package org.zenconverter.app.ocr.core

/**
 * Kotlin port of `bina_rtl.py` from Reza2kn/Bina-0.4-Microscopy (CC BY-NC 4.0).
 *
 * A CTC recognizer emits characters left to right (visual order); [flip] turns
 * visual order into logical order and back. It is a small subset of UAX #9 and
 * is its own inverse. Pure JVM code: no Android dependencies, so the JVM parity
 * harness compiles this file unchanged.
 */
object BinaRtl {
    private val MIRROR: Map<String, String> = "()[]{}<>«»‹›".zip(")(][}{><»«›‹")
        .associate { (a, b) -> a.toString() to b.toString() }

    private fun dir(cp: Int): Byte = Character.getDirectionality(cp)

    fun isRtl(cp: Int): Boolean {
        val d = dir(cp)
        return d == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }

    private fun isStrongLtr(cp: Int): Boolean = dir(cp) == Character.DIRECTIONALITY_LEFT_TO_RIGHT

    private fun isLtrish(cp: Int): Boolean {
        val d = dir(cp)
        return d == Character.DIRECTIONALITY_LEFT_TO_RIGHT ||
            d == Character.DIRECTIONALITY_EUROPEAN_NUMBER ||
            d == Character.DIRECTIONALITY_ARABIC_NUMBER
    }

    private fun isMark(cp: Int): Boolean {
        val t = Character.getType(cp)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt()
    }

    private fun codePoints(text: String): IntArray = text.codePoints().toArray()

    fun hasRtl(text: String): Boolean = codePoints(text).any { isRtl(it) }

    fun rtlBase(text: String): Boolean {
        val cps = codePoints(text)
        return cps.count { isRtl(it) } > cps.count { isStrongLtr(it) }
    }

    fun clusters(text: String): List<String> {
        val out = ArrayList<StringBuilder>()
        for (cp in codePoints(text)) {
            if (out.isNotEmpty() && isMark(cp)) out.last().appendCodePoint(cp)
            else out.add(StringBuilder().appendCodePoint(cp))
        }
        return out.map { it.toString() }
    }

    private fun kind(cluster: String): Char {
        val c = cluster.codePointAt(0)
        return when {
            isRtl(c) -> 'R'
            isLtrish(c) -> 'L'
            else -> 'N'
        }
    }

    /** [start, end) spans from a [strong] cluster to the last [strong] cluster before a [stop] kind. */
    private fun runs(kinds: List<Char>, strong: Char, stop: Char): List<IntArray> {
        val spans = ArrayList<IntArray>()
        var start = -1
        var last = -1
        for (i in 0..kinds.size) {
            val k = if (i < kinds.size) kinds[i] else '#'
            if (k == strong) {
                if (start < 0) start = i
                last = i
            } else if (k == stop || k == '#') {
                if (start >= 0) spans.add(intArrayOf(start, last + 1))
                start = -1
                last = -1
            }
        }
        return spans
    }

    private fun mirror(cluster: String): String {
        val first = String(Character.toChars(cluster.codePointAt(0)))
        val rest = cluster.substring(first.length)
        return (MIRROR[first] ?: first) + rest
    }

    /** Logical order to visual order and back. [baseRtl] null decides by [rtlBase]. */
    fun flip(text: String, mirror: Boolean = true, baseRtl: Boolean? = null): String {
        if (!hasRtl(text)) return text
        val cls = clusters(text)
        val kinds = cls.map { kind(it) }
        val rtl = baseRtl ?: rtlBase(text)
        if (rtl) {
            val units = ArrayList<String>()
            val spans = runs(kinds, 'L', 'R') + listOf(intArrayOf(cls.size, cls.size))
            var i = 0
            for (span in spans) {
                val a = span[0]
                val b = span[1]
                for (j in i until a) units.add(if (mirror) mirror(cls[j]) else cls[j])
                if (a < b) units.add(cls.subList(a, b).joinToString(""))
                i = b
            }
            return units.asReversed().joinToString("")
        }
        val out = cls.toMutableList()
        for (span in runs(kinds, 'R', 'L')) {
            val a = span[0]
            val b = span[1]
            val seg = cls.subList(a, b).asReversed()
            for (k in seg.indices) out[a + k] = if (mirror) mirror(seg[k]) else seg[k]
        }
        return out.joinToString("")
    }
}

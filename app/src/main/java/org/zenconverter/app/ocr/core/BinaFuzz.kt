package org.zenconverter.app.ocr.core

/**
 * `rapidfuzz.fuzz.partial_ratio` (no processor) as used by Bina's duplicate clean-up:
 * the best normalized InDel similarity (0..100) between the shorter string and any
 * window of the longer one, including the partial windows at either end.
 * Exhaustive search; inputs are single OCR lines, so the cost is small.
 */
object BinaFuzz {
    private fun cps(s: String): IntArray = s.codePoints().toArray()

    private fun lcs(a: IntArray, b: IntArray, b0: Int, b1: Int): Int {
        val m = b1 - b0
        if (a.isEmpty() || m <= 0) return 0
        var prev = IntArray(m + 1)
        var cur = IntArray(m + 1)
        for (i in 1..a.size) {
            for (j in 1..m) {
                cur[j] = if (a[i - 1] == b[b0 + j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            }
            val t = prev; prev = cur; cur = t
            java.util.Arrays.fill(cur, 0)
        }
        return prev[m]
    }

    private fun ratio(a: IntArray, b: IntArray, b0: Int, b1: Int): Double {
        val total = a.size + (b1 - b0)
        if (total == 0) return 100.0
        return 100.0 * 2.0 * lcs(a, b, b0, b1) / total
    }

    private fun partialShort(s1: IntArray, s2: IntArray): Double {
        val len1 = s1.size
        val len2 = s2.size
        if (len1 == 0) return if (len2 == 0) 100.0 else 0.0
        var best = 0.0
        for (i in 1 until len1) {
            if (i > len2) break
            best = maxOf(best, ratio(s1, s2, 0, i))
        }
        for (i in 0..(len2 - len1)) best = maxOf(best, ratio(s1, s2, i, i + len1))
        for (i in maxOf(0, len2 - len1 + 1) until len2) best = maxOf(best, ratio(s1, s2, i, len2))
        return best
    }

    fun partialRatio(a: String, b: String): Double {
        var s1 = cps(a)
        var s2 = cps(b)
        if (s1.size > s2.size) { val t = s1; s1 = s2; s2 = t }
        if (s1.isEmpty()) return if (s2.isEmpty()) 100.0 else 0.0
        var r = partialShort(s1, s2)
        if (s1.size == s2.size && r < 100.0) r = maxOf(r, partialShort(s2, s1))
        return r
    }
}

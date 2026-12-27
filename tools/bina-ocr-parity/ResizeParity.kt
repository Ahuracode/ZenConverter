// Compares BinaImageOps.resize with cv2.resize cases written by resize_cases.py.
import org.zenconverter.app.ocr.core.BinaImageOps
import org.zenconverter.app.ocr.core.U8Image
import java.io.File

fun main(args: Array<String>) {
    val dir = File(args[0])
    val rx = Regex("""\{"k": (\d+), "w": (\d+), "h": (\d+), "c": (\d+), "dw": (\d+), "dh": (\d+), "mode": "(\w+)"\}""")
    var bad = 0; var total = 0; var maxDiff = 0
    for (m in rx.findAll(File(dir, "cases.json").readText())) {
        val (k, w, h, c, dw, dh) = m.destructured
        val mode = m.groupValues[7]
        val src = U8Image(w.toInt(), h.toInt(), c.toInt(), File(dir, "$k.in").readBytes())
        val exp = File(dir, "$k.out").readBytes()
        val got = BinaImageOps.resize(src, dw.toInt(), dh.toInt(), BinaImageOps.Interp.valueOf(mode)).data
        var nd = 0; var md = 0
        for (i in exp.indices) { val d = Math.abs((exp[i].toInt() and 255) - (got[i].toInt() and 255)); if (d > 0) nd++; if (d > md) md = d }
        total++
        if (nd > 0) { bad++; println("case $k $mode ${w}x$h c$c -> ${dw}x$dh: $nd px differ (max $md)") }
        maxDiff = maxOf(maxDiff, md)
    }
    println("resize parity: ${total - bad}/$total cases bit-identical, max pixel diff $maxDiff")
}

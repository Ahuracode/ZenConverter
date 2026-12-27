// JVM parity harness: runs the app's Kotlin port of Bina 0.4 Microscopy on images
// and writes <name>.txt / <name>.json next to the Python reference output.
// Build/run: tools/bina-ocr-parity/run.sh (see README.md there).
import org.zenconverter.app.ocr.core.BinaMicroscopy
import org.zenconverter.app.ocr.core.BinaModels
import org.zenconverter.app.ocr.core.BinaOutputs
import org.zenconverter.app.ocr.core.OcrPageResult
import org.zenconverter.app.ocr.core.U8Image
import java.io.File
import javax.imageio.ImageIO

fun main(args: Array<String>) {
    val modelDir = File(args[0])
    val outDir = File(args[1]).apply { mkdirs() }
    val models = BinaModels(
        File(modelDir, "det_main.onnx").readBytes(),
        File(modelDir, "det_print.onnx").readBytes(),
        File(modelDir, "reader.int8.onnx").readBytes(),
        File(modelDir, "vocab.json").readText()
    )
    BinaMicroscopy(models).use { ocr ->
        val results = ArrayList<OcrPageResult>()
        for ((i, path) in args.drop(2).withIndex()) {
            val img = ImageIO.read(File(path))
            val w = img.width
            val h = img.height
            val argb = img.getRGB(0, 0, w, h, null, 0, w)
            val t0 = System.nanoTime()
            val page = ocr.recognize(U8Image.rgbFromArgb(w, h, argb))
            val name = File(path).nameWithoutExtension
            File(outDir, "$name.txt").writeText(page.text + "\n")
            val r = OcrPageResult(i + 1, w, h, page)
            results += r
            File(outDir, "$name.json").writeText(BinaOutputs.json(listOf(r), name))
            println("$name: ${page.lines.size} lines, ${"%.2f".format((System.nanoTime() - t0) / 1e9)}s, detector=${page.detector}")
        }
        File(outDir, "all.txt").writeText(BinaOutputs.txt(results))
        File(outDir, "all.docx").outputStream().use { BinaOutputs.docx(results, it) }
    }
}

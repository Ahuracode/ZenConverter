package org.zenconverter.app.conversion

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * blood-anydoc (MIT, github.com/saravanan10393/blood-anydoc): document-to-Markdown
 * Wasm engine, bundled unmodified in `assets/anydoc/` and run in a hidden WebView
 * (the engine is zero-import Wasm; JS only does the ABI transport). Release-candidate
 * quality with partial compatibility, so callers must fall back to the existing
 * conversion path when this returns null. No OCR: scanned PDFs yield no text here.
 *
 * Blocking; call from a background thread. Input is capped at the engine's 32 MiB.
 */
object BloodAnyDoc {
    private const val MAX_INPUT_BYTES = 32 * 1024 * 1024
    private const val TIMEOUT_SECONDS = 90L

    private val supportedFormats = setOf(
        "csv", "rtf", "docx", "pptx", "xlsx", "odt", "odp", "ods",
        "epub", "pdf", "doc", "ppt", "xls", "xlsb"
    )

    fun supports(format: String?): Boolean = format?.lowercase() in supportedFormats

    /**
     * Convert [bytes] to Markdown, or null on any failure (unsupported format,
     * engine error, timeout, empty result) so the caller can fall back.
     * Persian/Arabic PDF text layers use the engine's auto RTL ordering.
     */
    fun toMarkdown(context: Context, bytes: ByteArray, format: String): String? {
        if (!supports(format) || bytes.isEmpty() || bytes.size > MAX_INPUT_BYTES) return null
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)
        val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        Handler(Looper.getMainLooper()).post {
            runInWebView(context.applicationContext, base64, format.lowercase()) { markdown ->
                result.set(markdown)
                latch.countDown()
            }
        }
        if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) return null
        return result.get()?.takeIf { it.isNotBlank() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun runInWebView(
        context: Context,
        base64: String,
        format: String,
        done: (String?) -> Unit
    ) {
        var finished = false
        lateinit var webView: WebView
        fun finish(markdown: String?) {
            if (finished) return
            finished = true
            runCatching { webView.destroy() }
            done(markdown)
        }
        try {
            webView = WebView(context)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun onResult(markdown: String) {
                    Handler(Looper.getMainLooper()).post { finish(markdown) }
                }

                @JavascriptInterface
                fun onError(message: String) {
                    Handler(Looper.getMainLooper()).post { finish(null) }
                }
            }, "AnyDocBridge")
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(
                        "window.convertAnyDoc(${org.json.JSONObject.quote(base64)}, " +
                            "${org.json.JSONObject.quote(format)})",
                        null
                    )
                }
            }
            webView.loadDataWithBaseURL(
                "file:///android_asset/anydoc/",
                RUNNER_HTML,
                "text/html",
                "UTF-8",
                null
            )
        } catch (t: Throwable) {
            finish(null)
        }
    }

    private val RUNNER_HTML = """
        <!DOCTYPE html><html><body><script type="module">
        import { initSync } from './index.mjs';
        let engine = null;
        window.convertAnyDoc = async (base64, format) => {
          try {
            if (!engine) {
              const wasm = await (await fetch('anydoc.wasm')).arrayBuffer();
              engine = initSync(wasm);
            }
            const bin = atob(base64);
            const data = new Uint8Array(bin.length);
            for (let i = 0; i < bin.length; i++) data[i] = bin.charCodeAt(i);
            const options = format === 'pdf' ? { rtl: 'auto' } : {};
            AnyDocBridge.onResult(engine.toMarkdownBytes(data, format, options));
          } catch (e) {
            AnyDocBridge.onError(String(e && e.message || e));
          }
        };
        </script></body></html>
    """.trimIndent()
}

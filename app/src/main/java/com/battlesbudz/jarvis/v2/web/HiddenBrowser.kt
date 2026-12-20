package com.battlesbudz.jarvis.v2.web

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import kotlin.coroutines.resume

object HiddenBrowser {
    data class HiddenBrowserResult(
        val ok: Boolean,
        val title: String = "",
        val text: String = "",
        val finalUrl: String = "",
        val host: String = "",
        val error: String = "",
    )

    private const val VIRTUAL_DISPLAY = "virtual_display"
    private const val DETACHED_FALLBACK = "detached_fallback"
    private const val TIMEOUT_MS = 30_000L
    private const val SETTLE_MS = 400L
    private val readMutex = Mutex()

    /** Returns a validation error, or null when [url] is an HTTP(S) URL with a host. */
    fun validateUrl(url: String): String? {
        if (url.isBlank()) return "URL is blank"
        val parsed = try {
            URI(url)
        } catch (_: Exception) {
            return "URL is invalid"
        }
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "URL scheme must be http or https"
        if (parsed.host.isNullOrBlank()) return "URL must include a host"
        return null
    }

    suspend fun read(context: Context, url: String): HiddenBrowserResult {
        validateUrl(url)?.let { return HiddenBrowserResult(ok = false, error = it) }
        return try {
            readMutex.withLock {
                withContext(Dispatchers.Main) { readOnMain(context.applicationContext, url, READ_SCRIPT, false) }
            }
        } catch (e: Exception) {
            HiddenBrowserResult(ok = false, error = e.message?.takeIf { it.isNotBlank() }
                ?: "hidden browser failed")
        }
    }

    suspend fun evaluate(context: Context, url: String, script: String): HiddenBrowserResult {
        validateUrl(url)?.let { return HiddenBrowserResult(ok = false, error = it) }
        if (script.isBlank() || script.length > 4000)
            return HiddenBrowserResult(ok = false, error = "script must be 1..4000 characters")
        val wrapped = """(function(){try{var r=eval(${
            JSONObject.quote(script)
        });return {ok:true,value:String(r).slice(0,4000),url:location.href};}catch(e){return {ok:false,error:String(e).slice(0,500),url:location.href};}})()"""
        return try {
            readMutex.withLock {
                withContext(Dispatchers.Main) { readOnMain(context.applicationContext, url, wrapped, true) }
            }
        } catch (e: Exception) {
            HiddenBrowserResult(ok = false, error = e.message?.takeIf { it.isNotBlank() } ?: "hidden browser failed")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun readOnMain(context: Context, url: String, pageScript: String, evaluating: Boolean): HiddenBrowserResult {
        var imageReader: ImageReader? = null
        var virtualDisplay: VirtualDisplay? = null
        var presentation: Presentation? = null
        var webView: WebView? = null
        var host = DETACHED_FALLBACK
        var result: HiddenBrowserResult
        try {
            val displayHost = runCatching {
                val reader = ImageReader.newInstance(1080, 1920, android.graphics.PixelFormat.RGBA_8888, 2)
                imageReader = reader
                val manager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                val density = context.resources.displayMetrics.densityDpi
                val display = manager.createVirtualDisplay(
                    "HiddenBrowser", 1080, 1920, density, reader.surface, 0)
                    ?: error("virtual display unavailable")
                virtualDisplay = display
                val shown = Presentation(context, display.display)
                presentation = shown
                val view = newWebView(context)
                webView = view
                shown.setContentView(view)
                shown.show()
                VIRTUAL_DISPLAY
            }.getOrElse {
                runCatching { presentation?.dismiss() }
                presentation = null
                runCatching { webView?.stopLoading() }
                runCatching { webView?.destroy() }
                webView = null
                runCatching { virtualDisplay?.release() }
                virtualDisplay = null
                runCatching { imageReader?.close() }
                imageReader = null
                DETACHED_FALLBACK
            }
            host = displayHost
            if (webView == null) webView = newWebView(context)
            val view = webView ?: error("WebView unavailable")

            result = suspendCancellableCoroutine { continuation ->
                val handler = Handler(Looper.getMainLooper())
                var completed = false
                var settle: Runnable? = null
                lateinit var complete: (HiddenBrowserResult) -> Unit
                val timeout = Runnable {
                    complete(HiddenBrowserResult(ok = false,
                        error = "timed out after 30s loading $url"))
                }
                // Keep completion on the main thread and make every callback race safe.
                complete = { result ->
                    if (!completed) {
                        completed = true
                        handler.removeCallbacks(timeout)
                        settle?.let { handler.removeCallbacks(it) }
                        if (continuation.isActive) continuation.resume(result)
                    }
                }
                val finish: (HiddenBrowserResult) -> Unit = { complete(it) }
                handler.postDelayed(timeout, TIMEOUT_MS)
                continuation.invokeOnCancellation {
                    handler.removeCallbacks(timeout)
                    settle?.let { handler.removeCallbacks(it) }
                }
                view.webViewClient = object : WebViewClient() {
                    private fun allowed(target: String, mainFrame: Boolean): Boolean {
                        val scheme = runCatching { URI(target).scheme?.lowercase() }.getOrNull()
                        if (scheme == "http" || scheme == "https") return false
                        if (mainFrame) finish(HiddenBrowserResult(ok = false,
                            error = "blocked URL: $target", host = host))
                        return true
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        allowed(request.url.toString(), request.isForMainFrame)

                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(view: WebView, target: String): Boolean =
                        allowed(target, true)

                    override fun onReceivedError(
                        view: WebView, request: WebResourceRequest, error: WebResourceError,
                    ) {
                        if (request.isForMainFrame) finish(HiddenBrowserResult(ok = false,
                            error = error.description?.toString() ?: "WebView load error", host = host))
                    }

                    override fun onReceivedHttpError(
                        view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse,
                    ) {
                        if (request.isForMainFrame) finish(HiddenBrowserResult(ok = false,
                            error = "HTTP ${errorResponse.statusCode} ${errorResponse.reasonPhrase}", host = host))
                    }

                    override fun onPageFinished(view: WebView, finishedUrl: String) {
                        val pending = Runnable {
                            if (!completed) view.evaluateJavascript(pageScript) { raw ->
                                try {
                                    val root = JSONObject(raw ?: "{}")
                                    finish(if (evaluating) HiddenBrowserResult(
                                        ok = root.optBoolean("ok", false),
                                        text = root.optString("value"),
                                        finalUrl = root.optString("url", finishedUrl),
                                        host = host,
                                        error = root.optString("error"),
                                    ) else HiddenBrowserResult(
                                        ok = true, title = root.optString("title"), text = root.optString("text"),
                                        finalUrl = root.optString("url", finishedUrl), host = host,
                                    ))
                                } catch (e: Exception) {
                                    finish(HiddenBrowserResult(ok = false,
                                        error = e.message?.takeIf { it.isNotBlank() }
                                            ?: "could not read page", host = host))
                                }
                            }
                        }
                        settle?.let { handler.removeCallbacks(it) }
                        settle = pending
                        handler.postDelayed(pending, SETTLE_MS)
                    }
                }
                view.loadUrl(url)
            }
        } catch (e: Exception) {
            result = HiddenBrowserResult(ok = false, host = host,
                error = e.message?.takeIf { it.isNotBlank() } ?: "hidden browser failed")
        } finally {
            runCatching { webView?.stopLoading() }
            runCatching { webView?.destroy() }
            runCatching { presentation?.dismiss() }
            runCatching { virtualDisplay?.release() }
            runCatching { imageReader?.close() }
        }
        return result
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(context: Context): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.saveFormData = false
        settings.setGeolocationEnabled(false)
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
    }

    private const val READ_SCRIPT = """(function(){
  var text=(document.body?document.body.innerText:'').replace(/\s+/g,' ').trim().slice(0,20000);
  return {url:location.href,title:document.title||'',text:text};
})()"""
}

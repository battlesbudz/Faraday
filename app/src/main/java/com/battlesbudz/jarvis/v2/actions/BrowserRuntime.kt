package com.battlesbudz.jarvis.v2.actions

import android.content.Context

/**
 * M4 browser tasks: production owner of the shared browser runtime path.
 *
 * Owns the single [BrowserSession] and the [WebViewBrowserBridge] behind the
 * browse tools; [decorate] installs the [AndroidBrowserExecutor] browse
 * dispatch over a delegate executor. The model-visible catalog
 * ([MobileToolCatalog.BrowserRuntimeGate]) opens exactly when this runtime is
 * installed in the production executor factories, so the model never sees
 * browse tools the runtime cannot execute — the gate and the wiring are one
 * decision, not two.
 *
 * Takeover: when the user touches the [BrowserActivity] WebView (login, 2FA,
 * CAPTCHA), the bridge reports it and the session pauses automation via
 * [BrowserSession.pauseForTakeover] until the live page is reconciled, so
 * nothing dispatches against a screen the model never saw.
 *
 * Android-only: the session itself is JVM-pure, but the bridge needs a
 * Context to hand URLs to the browser activity.
 */
class BrowserRuntime(
    private val appContext: Context,
    private val onDiagnostic: (String) -> Unit = {},
    private val onKeepPage: (BrowserPage, android.graphics.Bitmap?) -> Boolean = { _, _ -> false },
    private val onUserTakeover: (BrowserPage?) -> Unit = {},
    private val isHandedOver: () -> Boolean = { false },
) {
    val session = BrowserSession()
    private val bridge = WebViewBrowserBridge(appContext, onUserTakeover = {
        if (!session.isPausedForTakeover()) {
            session.pauseForTakeover()
            onUserTakeover(session.currentPage())
        }
    })

    fun closePage() { session.close(); bridge.closePage() }

    fun decorate(delegate: MobileActionExecutor): MobileActionExecutor =
        AndroidBrowserExecutor(appContext, delegate, session, bridge, onDiagnostic, onKeepPage, isHandedOver)

    fun captureKeptPreview(): android.graphics.Bitmap? = bridge.capturePreview()

    /** Capsule hand-back reconciles live URL and DOM before releasing its producer wait. */
    fun reconcileAfterTakeover(): Boolean {
        if (!session.isPausedForTakeover()) return true
        val snapshot = runCatching { bridge.refreshSnapshot() }.getOrNull() ?: return false
        val outcome = session.resumeTakeover(bridge.currentUrl(), snapshot.contentFingerprint)
        if (outcome == TakeoverResume.Changed) snapshot?.let {
            session.adoptSnapshot(it.url, it.title, it.textExcerpt, it.links, it.forms, it.contentFingerprint)
        }
        return true
    }
}

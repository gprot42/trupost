package io.github.gprot42.trupost

import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.NetworkRoute

/**
 * Remote images in messages load inside a WebView, which has its own networking: this sends it the same way as
 * the rest of the app. Until the WebView confirms, [NetworkRoute.webContentRouted] stays false and messages
 * keep remote content blocked, so nothing loads directly while Tor is on.
 */
internal object WebContentRoute {
    fun apply(via: NetworkRoute.Via?) {
        NetworkRoute.webContentRouted = false
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            MailLog.w(TAG, "this WebView can't use a proxy; remote content stays blocked while one is set")
            return
        }
        val controller = ProxyController.getInstance()
        if (via == null) {
            controller.clearProxyOverride(Runnable::run) { MailLog.d(TAG, "web content goes direct") }
        } else {
            // No bypass rules: even "localhost" in a message goes through the proxy.
            val config = ProxyConfig.Builder().addProxyRule("${via.host}:${via.port}").build()
            controller.setProxyOverride(config, Runnable::run) {
                if (NetworkRoute.current.value == via) NetworkRoute.webContentRouted = true
                MailLog.d(TAG, "web content goes through the proxy")
            }
        }
    }

    private const val TAG = "WebContentRoute"
}

package com.example.mail.feature.thread

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.example.mail.core.html.HtmlSanitizer
import com.example.mail.core.model.MessageBody
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders an email body in a locked-down WebView:
 * no JavaScript, no file/content access, network blocked unless the user taps "Load images",
 * and every link click leaves the app.
 */
@Composable
fun EmailBodyView(
    body: MessageBody,
    allowRemoteContent: Boolean,
    modifier: Modifier = Modifier,
    /** Called for every link tap; the screen decides whether to confirm first. */
    onLink: (Uri) -> Unit = {},
) {
    val linkHandler by rememberUpdatedState(onLink)
    val document by produceState<String?>(null, body, allowRemoteContent) {
        value = withContext(Dispatchers.Default) {
            body.html?.let { HtmlSanitizer.sanitizeHtml(it, allowRemoteContent) }
                ?: HtmlSanitizer.plainTextToHtml(body.plainText.orEmpty())
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> createLockedDownWebView(context) { uri -> linkHandler(uri) } },
        update = { webView ->
            val html = document ?: return@AndroidView
            webView.settings.blockNetworkLoads = !allowRemoteContent
            webView.settings.blockNetworkImage = !allowRemoteContent
            if (webView.tag != html) {
                webView.tag = html
                webView.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled") // We set it to false; lint flags any call.
private fun createLockedDownWebView(context: android.content.Context, onLink: (Uri) -> Unit) = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    setBackgroundColor(Color.WHITE) // Emails are designed for white; dark-mode recolouring comes later.
    isVerticalScrollBarEnabled = false
    isHorizontalScrollBarEnabled = false
    with(settings) {
        javaScriptEnabled = false
        javaScriptCanOpenWindowsAutomatically = false
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = true
        blockNetworkImage = true
        setSupportMultipleWindows(false)
        setGeolocationEnabled(false)
        safeBrowsingEnabled = true
        setSupportZoom(false)
    }
    setOnTouchListener(SidewaysScroll(ViewConfiguration.get(context).scaledTouchSlop))
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.scheme?.lowercase() in EXTERNAL_SCHEMES) onLink(request.url)
            return true
        }
    }
}

/**
 * Lets a wide email (a table, a long line) be dragged left and right. The message sits in a list that scrolls up
 * and down, and without this the list takes every drag that isn't perfectly level. While the finger is down on a
 * body that is wider than the screen, the list is asked to wait; once the direction is clear, a sideways drag stays
 * with the body and anything else is handed back to the list.
 */
private class SidewaysScroll(private val slop: Int) : View.OnTouchListener {
    private var startX = 0f
    private var startY = 0f
    private var decided = false

    @SuppressLint("ClickableViewAccessibility") // Only watches the drag; never consumes it, so taps still work.
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                decided = false
                val wide = view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)
                view.parent?.requestDisallowInterceptTouchEvent(wide)
            }
            MotionEvent.ACTION_MOVE -> if (!decided) {
                val dx = event.x - startX
                val dy = event.y - startY
                if (abs(dx) > slop || abs(dy) > slop) {
                    decided = true
                    val sideways = abs(dx) > abs(dy) && view.canScrollHorizontally(if (dx < 0) 1 else -1)
                    view.parent?.requestDisallowInterceptTouchEvent(sideways)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
        }
        return false
    }
}

private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto", "tel")

fun openExternally(context: android.content.Context, uri: Uri) {
    if (uri.scheme?.lowercase() !in EXTERNAL_SCHEMES) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Nothing can open it; ignore.
    }
}

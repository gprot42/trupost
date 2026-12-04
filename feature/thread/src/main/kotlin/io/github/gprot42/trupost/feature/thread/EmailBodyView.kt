package io.github.gprot42.trupost.feature.thread

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.data.MailSettings
import io.github.gprot42.trupost.core.model.MessageBody
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.gprot42.trupost.core.common.NetworkRoute
import androidx.compose.runtime.staticCompositionLocalOf

/** How message bodies are drawn: from the Appearance settings, provided once by the conversation screen. */
data class BodyStyle(
    /** Light text on [background] instead of the message's own colours on white. */
    val dark: Boolean = false,
    val background: Int = Color.WHITE,
    /** Text size in percent. */
    val textZoom: Int = 100,
    /** The user pinched a message to this size. */
    val onTextZoom: (Int) -> Unit = {},
)

val LocalBodyStyle = compositionLocalOf { BodyStyle() }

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
    /** Pictures sent inside the message, by Content-ID, as data the view can show. */
    inlineImages: Map<String, String> = emptyMap(),
) {
    // While connections go through Tor, the message view may only fetch once it is confirmed to go that way too.
    val remote = allowRemoteContent && NetworkRoute.webContentAllowed()
    val style = LocalBodyStyle.current
    val linkHandler by rememberUpdatedState(onLink)
    val linkMenu by rememberUpdatedState(LocalLinkMenu.current)
    val zoomHandler by rememberUpdatedState(style.onTextZoom)
    val document by produceState<String?>(null, body, remote, style.dark, inlineImages) {
        value = withContext(Dispatchers.Default) {
            body.html?.let { HtmlSanitizer.withInlineImages(HtmlSanitizer.sanitizeHtml(it, remote, style.dark), inlineImages) }
                ?: HtmlSanitizer.plainTextToHtml(body.plainText.orEmpty(), style.dark)
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> createLockedDownWebView(context, onLink = { linkHandler(it) }, onLinkMenu = { linkMenu(it) }, onZoom = { zoomHandler(it) }) },
        update = { webView ->
            val html = document ?: return@AndroidView
            webView.settings.blockNetworkLoads = !remote
            webView.settings.blockNetworkImage = !remote
            webView.setBackgroundColor(style.background)
            if (webView.settings.textZoom != style.textZoom) webView.settings.textZoom = style.textZoom
            if (webView.tag != html) {
                webView.tag = html
                webView.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled") // We set it to false; lint flags any call.
private fun createLockedDownWebView(
    context: android.content.Context,
    onLink: (Uri) -> Unit,
    onLinkMenu: (Uri) -> Unit,
    onZoom: (Int) -> Unit,
) = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    setBackgroundColor(Color.WHITE) // Until the first update says otherwise.
    isVerticalScrollBarEnabled = false
    isHorizontalScrollBarEnabled = false
    with(settings) {
        javaScriptEnabled = false
        javaScriptCanOpenWindowsAutomatically = false
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = true
        blockNetworkImage = true
        // Pictures already fetched come from the phone's copy, so opening a message again doesn't contact the sender again.
        cacheMode = android.webkit.WebSettings.LOAD_CACHE_ELSE_NETWORK
        setSupportMultipleWindows(false)
        setGeolocationEnabled(false)
        safeBrowsingEnabled = true
        setSupportZoom(false)
    }
    setOnTouchListener(BodyGestures(context, onZoom))
    // A long press on a link offers it unchanged (without tracking taken out) and to copy it.
    setOnLongClickListener { view ->
        val hit = (view as WebView).hitTestResult
        val url = hit.extra?.takeIf { hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE }?.let(Uri::parse)
        if (url != null && url.scheme?.lowercase() in EXTERNAL_SCHEMES) {
            onLinkMenu(url)
            true
        } else {
            false
        }
    }
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.scheme?.lowercase() in EXTERNAL_SCHEMES) onLink(request.url)
            return true
        }
    }
}

/**
 * The two gestures a message body needs that the surrounding list would otherwise swallow.
 *
 * Sideways: a wide email (a table, a long line) can be dragged left and right. The message sits in a list that
 * scrolls up and down, and without this the list takes every drag that isn't perfectly level. Once a drag is
 * clearly sideways on a body wider than the screen, the list is asked to leave it alone; any other drag is the
 * list's, untouched.
 *
 * Pinch: two fingers change the text size. While the fingers move, the body is stretched like a picture, which
 * follows them without a pause; when they lift, the text is laid out again at that size, so lines still fit the
 * screen and there is nothing to scroll sideways. The size is kept for every message.
 */
private class BodyGestures(context: android.content.Context, private val onZoom: (Int) -> Unit) : View.OnTouchListener {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var decided = false
    private var body: WebView? = null

    private val pinch = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var start = DEFAULT_ZOOM
            private var zoom = DEFAULT_ZOOM

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                val view = body ?: return false
                start = view.settings.textZoom.toFloat()
                zoom = start
                // The body grows and shrinks around the point between the fingers.
                view.pivotX = detector.focusX.coerceIn(0f, view.width.toFloat())
                view.pivotY = detector.focusY.coerceIn(0f, view.height.toFloat())
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val view = body ?: return true
                zoom = (zoom * detector.scaleFactor).coerceIn(MailSettings.MIN_TEXT_ZOOM.toFloat(), MailSettings.MAX_TEXT_ZOOM.toFloat())
                view.scaleX = zoom / start
                view.scaleY = zoom / start
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                val view = body ?: return
                val chosen = zoom.roundToInt()
                if (chosen == view.settings.textZoom) return unscale(view)
                view.settings.textZoom = chosen
                onZoom(chosen)
                // The stretched picture stays until the text is drawn at its new size, so there is no flash of
                // the old size in between; the delay is only a backstop in case the page never reports back.
                val done = Runnable { unscale(view) }
                view.postDelayed(done, UNSCALE_BACKSTOP_MS)
                view.postVisualStateCallback(
                    0,
                    object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            view.removeCallbacks(done)
                            unscale(view)
                        }
                    },
                )
            }

            private fun unscale(view: WebView) {
                view.scaleX = 1f
                view.scaleY = 1f
            }
        },
    )

    @SuppressLint("ClickableViewAccessibility") // Taps are never consumed, so links and accessibility clicks still work.
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        body = view as? WebView
        // While the body is stretched its own touch positions are stretched with it, which would feed the pinch
        // back into itself. The detector is given the positions as the screen sees them.
        val onScreen = MotionEvent.obtain(event).apply { transform(view.matrix) }
        pinch.onTouchEvent(onScreen)
        onScreen.recycle()
        if (event.pointerCount > 1) {
            view.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                decided = false
            }
            // The list is only asked to wait once the drag is clearly sideways. Asking it at touch-down, before
            // the direction is known, made it give up on the whole gesture, so a wide message could not be
            // scrolled up or down from its text. Sideways is settled at half the usual distance, so the body
            // claims a level drag before the list has seen enough movement to start scrolling.
            MotionEvent.ACTION_MOVE -> if (!decided) settle(view, event.x - startX, event.y - startY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
        }
        return false
    }

    /** Works out, once, whether this drag is the body's (sideways on a wide message) or the list's. */
    private fun settle(view: View, dx: Float, dy: Float) {
        when {
            abs(dy) > slop -> decided = true
            abs(dx) > slop / 2 && abs(dx) > abs(dy) -> {
                decided = true
                if (view.canScrollHorizontally(if (dx < 0) 1 else -1)) view.parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
    }

    private companion object {
        const val DEFAULT_ZOOM = 100f
        const val UNSCALE_BACKSTOP_MS = 400L
    }
}

private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto", "tel")

/** What a long press on a link in a message does: the screen shows the link and ways to open it. */
val LocalLinkMenu = staticCompositionLocalOf<(Uri) -> Unit> { {} }

fun openExternally(context: android.content.Context, uri: Uri) {
    if (uri.scheme?.lowercase() !in EXTERNAL_SCHEMES) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Nothing can open it; ignore.
    }
}

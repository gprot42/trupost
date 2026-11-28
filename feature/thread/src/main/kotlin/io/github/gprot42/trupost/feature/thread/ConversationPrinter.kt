package io.github.gprot42.trupost.feature.thread

import android.annotation.SuppressLint
import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.model.MessageDetail
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Prints a conversation, or saves it as a PDF (Android's print dialog offers "Save as PDF"). The page is built
 * from the same cleaned HTML as on screen, in a WebView with scripts and network access off, so printing never
 * loads remote images or tells the sender anything.
 */
object ConversationPrinter {
    /** Held until printing starts; a WebView that's garbage-collected mid-layout prints a blank page. */
    private var pending: WebView? = null

    @SuppressLint("SetJavaScriptEnabled") // false; lint flags any call
    fun print(context: Context, subject: String, messages: List<MessageDetail>, labels: HtmlSanitizer.PrintLabels) {
        val dates = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault())
        val document = HtmlSanitizer.printDocument(
            subject = subject,
            parts = messages.map { m ->
                val s = m.summary
                HtmlSanitizer.PrintPart(
                    from = s.from.name?.let { "$it <${s.from.address}>" } ?: s.from.address,
                    to = s.to,
                    cc = s.cc,
                    date = dates.format(s.receivedAt),
                    html = m.body?.html,
                    plainText = m.body?.plainText ?: s.snippet,
                )
            },
            labels = labels,
        )
        val webView = WebView(context).apply {
            with(settings) {
                javaScriptEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                blockNetworkImage = true
            }
        }
        pending = webView
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                val job = subject.ifBlank { "Email" }.take(MAX_JOB_NAME)
                val manager = context.getSystemService(PrintManager::class.java)
                manager?.print(job, view.createPrintDocumentAdapter(job), PrintAttributes.Builder().build())
                pending = null
            }
        }
        webView.loadDataWithBaseURL("about:blank", document, "text/html", "utf-8", null)
    }

    private const val MAX_JOB_NAME = 80
}

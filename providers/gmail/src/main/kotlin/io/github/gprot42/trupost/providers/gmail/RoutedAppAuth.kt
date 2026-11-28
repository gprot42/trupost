package io.github.gprot42.trupost.providers.gmail

import android.content.Context
import android.net.Uri
import io.github.gprot42.trupost.core.common.NetworkRoute
import net.openid.appauth.AppAuthConfiguration
import net.openid.appauth.AuthorizationService
import net.openid.appauth.connectivity.ConnectionBuilder
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * AppAuth with its token requests (sign-in completion and refreshes) going the way [NetworkRoute] says, like the
 * rest of the app's connections. The sign-in page itself opens in the browser, which the app can't route.
 */
internal fun routedAuthorizationService(context: Context): AuthorizationService =
    AuthorizationService(context, AppAuthConfiguration.Builder().setConnectionBuilder(RoutedConnections).build())

private object RoutedConnections : ConnectionBuilder {
    private val TIMEOUT_MS = TimeUnit.SECONDS.toMillis(15).toInt()

    override fun openConnection(uri: Uri): HttpURLConnection {
        require(uri.scheme == "https") { "only https is allowed" }
        return (URL(uri.toString()).openConnection(NetworkRoute.javaProxy()) as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = false
        }
    }
}

package io.github.gprot42.trupost.providers.gmail

import io.github.gprot42.trupost.core.sync.MailEngine
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import io.github.gprot42.trupost.core.common.NetworkRoute

@Module
@InstallIn(SingletonComponent::class)
object GmailNetworkModule {
    @Provides
    @Singleton
    fun provideGmailApi(): GmailApi = GmailApi.create(
        // Deliberately no HTTP logging interceptor: bodies contain mail and headers contain tokens.
        OkHttpClient.Builder()
            .addInterceptor(GmailPacing())
            .eventListenerFactory { TimingEvents() }
            .proxySelector(NetworkRoute.proxySelector)
            // A stalled connection (a flaky network, a VPN that reconnected) is given up quickly and the request
            // tried again on a fresh one, rather than hanging the check for a minute: 20 s with no data at all.
            // No limit on a whole request, so a large attachment on a slow line still arrives. Pings notice a dead
            // HTTP/2 connection before a request is sent down it.
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build(),
    )
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class GmailEngineModule {
    @Binds
    @IntoSet
    abstract fun bindEngine(engine: GmailEngine): MailEngine
}

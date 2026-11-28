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
            .proxySelector(NetworkRoute.proxySelector)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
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

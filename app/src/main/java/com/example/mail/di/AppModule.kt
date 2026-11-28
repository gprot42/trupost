package com.example.mail.di

import com.example.mail.core.data.AppInfo
import com.example.mail.BuildConfig
import com.example.mail.providers.gmail.GoogleOAuthConfig
import com.example.mail.providers.graph.MicrosoftOAuthConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    fun provideMicrosoftOAuthConfig(): MicrosoftOAuthConfig = MicrosoftOAuthConfig(
        clientId = BuildConfig.MICROSOFT_CLIENT_ID,
        redirectUri = "${BuildConfig.APPLICATION_ID}://oauth2redirect",
    )

    @Provides
    fun provideGoogleOAuthConfig(): GoogleOAuthConfig = GoogleOAuthConfig(BuildConfig.GOOGLE_CLIENT_ID)

    @Provides
    fun provideAppInfo(): AppInfo = AppInfo(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        privacyPolicyUrl = BuildConfig.PRIVACY_POLICY_URL,
    )
}

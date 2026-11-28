package io.github.gprot42.trupost.proprietary.google

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.github.gprot42.trupost.core.data.SmartReplySource
import io.github.gprot42.trupost.providers.gmail.PlayServicesSignIn

/** Fills the optional slots the open-source modules leave for these features. */
@Module
@InstallIn(SingletonComponent::class)
abstract class GoogleModule {
    @Binds
    abstract fun signIn(impl: PlayServicesGoogleSignIn): PlayServicesSignIn

    @Binds
    abstract fun smartReplies(impl: MlKitSmartReplies): SmartReplySource
}

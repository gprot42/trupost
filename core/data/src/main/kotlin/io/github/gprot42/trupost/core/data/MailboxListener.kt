package io.github.gprot42.trupost.core.data

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/** Told after each sync, e.g. to refresh the home-screen widget. The app contributes these with @IntoSet. */
fun interface MailboxListener {
    suspend fun onMailboxChanged()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class MailboxListenerModule {
    @Multibinds abstract fun listeners(): Set<MailboxListener>
}

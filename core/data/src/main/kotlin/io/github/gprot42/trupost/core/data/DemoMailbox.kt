package io.github.gprot42.trupost.core.data

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * A sample mailbox for design review and manual testing without a real account.
 * Only debug builds provide an implementation; release builds inject `Optional.empty()`.
 */
interface DemoMailbox {
    suspend fun load()
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class DemoMailboxModule {
    @BindsOptionalOf
    abstract fun optionalDemoMailbox(): DemoMailbox
}

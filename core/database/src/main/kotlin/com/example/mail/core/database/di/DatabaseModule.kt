package com.example.mail.core.database.di

import android.content.Context
import androidx.room.Room
import com.example.mail.core.database.MailDatabase
import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.database.dao.AccountRemovalDao
import com.example.mail.core.database.dao.FolderDao
import com.example.mail.core.database.dao.DraftDao
import com.example.mail.core.database.dao.AssistantDao
import com.example.mail.core.database.dao.FolderStateDao
import com.example.mail.core.database.dao.RulesDao
import com.example.mail.core.database.dao.MessageDao
import com.example.mail.core.database.dao.PendingOpDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): MailDatabase =
        Room.databaseBuilder(context, MailDatabase::class.java, "mail.db")
            // Pre-release: the local DB is a cache of the server, so wiping it on schema change is safe.
            // Replace with real migrations before the first public release.
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    fun provideAccountDao(db: MailDatabase): AccountDao = db.accountDao()

    @Provides
    fun provideFolderDao(db: MailDatabase): FolderDao = db.folderDao()

    @Provides
    fun provideAccountRemovalDao(db: MailDatabase): AccountRemovalDao = db.accountRemovalDao()

    @Provides
    fun provideMessageDao(db: MailDatabase): MessageDao = db.messageDao()

    @Provides
    fun providePendingOpDao(db: MailDatabase): PendingOpDao = db.pendingOpDao()

    @Provides
    fun provideDraftDao(db: MailDatabase): DraftDao = db.draftDao()

    @Provides
    fun provideFolderStateDao(db: MailDatabase): FolderStateDao = db.folderStateDao()

    @Provides
    fun provideRulesDao(db: MailDatabase): RulesDao = db.rulesDao()

    @Provides
    fun provideAssistantDao(db: MailDatabase): AssistantDao = db.assistantDao()
}

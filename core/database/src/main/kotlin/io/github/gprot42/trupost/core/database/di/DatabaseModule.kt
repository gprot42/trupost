package io.github.gprot42.trupost.core.database.di

import io.github.gprot42.trupost.core.database.dao.AddressBookDao
import io.github.gprot42.trupost.core.database.dao.MaskedDao
import io.github.gprot42.trupost.core.database.dao.FollowUpDao
import io.github.gprot42.trupost.core.database.dao.TranslationDao

import android.content.Context
import androidx.room.Room
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.StorageEncryption
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.AccountRemovalDao
import io.github.gprot42.trupost.core.database.dao.FolderDao
import io.github.gprot42.trupost.core.database.dao.DraftDao
import io.github.gprot42.trupost.core.database.dao.AssistantDao
import io.github.gprot42.trupost.core.database.dao.FolderStateDao
import io.github.gprot42.trupost.core.database.dao.RulesDao
import io.github.gprot42.trupost.core.database.dao.SortRuleDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
@Suppress("TooManyFunctions") // one provider per DAO
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): MailDatabase =
        Room.databaseBuilder(context, MailDatabase::class.java, StorageEncryption.DATABASE_NAME)
            // SQLCipher when you have switched on encryption of stored mail; the platform's SQLite otherwise.
            .apply { StorageEncryption.openHelperFactory(context)?.let(::openHelperFactory) }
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
    fun provideSortRuleDao(db: MailDatabase): SortRuleDao = db.sortRuleDao()

    @Provides
    fun provideAssistantDao(db: MailDatabase): AssistantDao = db.assistantDao()

    @Provides
    fun provideAddressBookDao(db: MailDatabase): AddressBookDao = db.addressBookDao()

    @Provides
    fun provideMaskedDao(db: MailDatabase): MaskedDao = db.maskedDao()

    @Provides
    fun provideFollowUpDao(db: MailDatabase): FollowUpDao = db.followUpDao()

    @Provides
    fun provideTranslationDao(db: MailDatabase): TranslationDao = db.translationDao()
}

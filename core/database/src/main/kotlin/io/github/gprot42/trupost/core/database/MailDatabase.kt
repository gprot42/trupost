package io.github.gprot42.trupost.core.database

import io.github.gprot42.trupost.core.database.dao.MaskedDao
import io.github.gprot42.trupost.core.database.dao.FollowUpDao
import io.github.gprot42.trupost.core.database.dao.TranslationDao

import io.github.gprot42.trupost.core.database.entity.MaskedAddressEntity
import io.github.gprot42.trupost.core.database.entity.FollowUpEntity
import io.github.gprot42.trupost.core.database.entity.TranslationEntity

import io.github.gprot42.trupost.core.database.entity.MaskedServiceEntity

import io.github.gprot42.trupost.core.database.dao.AddressBookDao

import io.github.gprot42.trupost.core.database.entity.AddressBookCardEntity

import io.github.gprot42.trupost.core.database.entity.AddressBookEntity

import androidx.room.AutoMigration
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Database
import io.github.gprot42.trupost.core.database.dao.FolderDao
import io.github.gprot42.trupost.core.database.entity.FolderEntity
import androidx.room.RoomDatabase
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.AccountRemovalDao
import io.github.gprot42.trupost.core.database.dao.DraftDao
import io.github.gprot42.trupost.core.database.dao.AssistantDao
import io.github.gprot42.trupost.core.database.dao.FolderStateDao
import io.github.gprot42.trupost.core.database.dao.RulesDao
import io.github.gprot42.trupost.core.database.dao.SortRuleDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.DraftAttachmentEntity
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import io.github.gprot42.trupost.core.database.entity.AssistantItemEntity
import io.github.gprot42.trupost.core.database.entity.AssistantProcessedEntity
import io.github.gprot42.trupost.core.database.entity.AssistantSuppressionEntity
import io.github.gprot42.trupost.core.database.entity.MessageFts
import io.github.gprot42.trupost.core.database.entity.MutedThreadEntity
import io.github.gprot42.trupost.core.database.entity.SenderEntity
import io.github.gprot42.trupost.core.database.entity.SnoozeEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpMessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleDoneEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleEntity

@Database(
    entities = [
        AccountEntity::class,
        MessageEntity::class,
        MessageLabelEntity::class,
        MessageBodyEntity::class,
        AttachmentEntity::class,
        PendingOpEntity::class,
        PendingOpMessageEntity::class,
        DraftEntity::class,
        DraftAttachmentEntity::class,
        FolderStateEntity::class,
        MessageFts::class,
        SnoozeEntity::class,
        SenderEntity::class,
        MutedThreadEntity::class,
        AssistantItemEntity::class,
        AssistantProcessedEntity::class,
        AssistantSuppressionEntity::class,
        FolderEntity::class,
        SortRuleEntity::class,
        SortRuleDoneEntity::class,
        AddressBookEntity::class,
        AddressBookCardEntity::class,
        MaskedServiceEntity::class,
        MaskedAddressEntity::class,
        FollowUpEntity::class,
        TranslationEntity::class,
    ],
    version = 19,
    exportSchema = true,
    // Keeps your mail when the app updates. (Older versions still start over: they were never released.)
    autoMigrations = [AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11),
        AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13),
        AutoMigration(from = 13, to = 14, spec = MailDatabase.RecheckTodayCards::class),
        AutoMigration(from = 14, to = 15),
        AutoMigration(from = 15, to = 16),
        AutoMigration(from = 16, to = 17),
        AutoMigration(from = 17, to = 18),
        AutoMigration(from = 18, to = 19),
    ],
)
abstract class MailDatabase : RoomDatabase() {
    /**
     * Today cards found before version 14 have only English text; forgetting them makes the next sync look at the
     * mail again and store them in a form that can be shown in any language.
     */
    class RecheckTodayCards : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("DELETE FROM assistant_items")
            db.execSQL("DELETE FROM assistant_processed")
        }
    }

    abstract fun accountDao(): AccountDao
    abstract fun accountRemovalDao(): AccountRemovalDao
    abstract fun folderDao(): FolderDao
    abstract fun messageDao(): MessageDao
    abstract fun pendingOpDao(): PendingOpDao
    abstract fun draftDao(): DraftDao
    abstract fun folderStateDao(): FolderStateDao
    abstract fun rulesDao(): RulesDao
    abstract fun sortRuleDao(): SortRuleDao
    abstract fun assistantDao(): AssistantDao
    abstract fun addressBookDao(): AddressBookDao
    abstract fun maskedDao(): MaskedDao
    abstract fun followUpDao(): FollowUpDao
    abstract fun translationDao(): TranslationDao
}

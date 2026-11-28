package com.example.mail.core.database

import androidx.room.AutoMigration
import androidx.room.Database
import com.example.mail.core.database.dao.FolderDao
import com.example.mail.core.database.entity.FolderEntity
import androidx.room.RoomDatabase
import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.database.dao.AccountRemovalDao
import com.example.mail.core.database.dao.DraftDao
import com.example.mail.core.database.dao.AssistantDao
import com.example.mail.core.database.dao.FolderStateDao
import com.example.mail.core.database.dao.RulesDao
import com.example.mail.core.database.dao.PendingOpDao
import com.example.mail.core.database.dao.MessageDao
import com.example.mail.core.database.entity.AccountEntity
import com.example.mail.core.database.entity.AttachmentEntity
import com.example.mail.core.database.entity.DraftAttachmentEntity
import com.example.mail.core.database.entity.DraftEntity
import com.example.mail.core.database.entity.FolderStateEntity
import com.example.mail.core.database.entity.AssistantItemEntity
import com.example.mail.core.database.entity.AssistantProcessedEntity
import com.example.mail.core.database.entity.AssistantSuppressionEntity
import com.example.mail.core.database.entity.MessageFts
import com.example.mail.core.database.entity.MutedThreadEntity
import com.example.mail.core.database.entity.SenderEntity
import com.example.mail.core.database.entity.SnoozeEntity
import com.example.mail.core.database.entity.PendingOpEntity
import com.example.mail.core.database.entity.PendingOpMessageEntity
import com.example.mail.core.database.entity.MessageBodyEntity
import com.example.mail.core.database.entity.MessageEntity
import com.example.mail.core.database.entity.MessageLabelEntity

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
    ],
    version = 12,
    exportSchema = true,
    // Keeps your mail when the app updates. (Older versions still start over: they were never released.)
    autoMigrations = [AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11),
        AutoMigration(from = 11, to = 12),
    ],
)
abstract class MailDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun accountRemovalDao(): AccountRemovalDao
    abstract fun folderDao(): FolderDao
    abstract fun messageDao(): MessageDao
    abstract fun pendingOpDao(): PendingOpDao
    abstract fun draftDao(): DraftDao
    abstract fun folderStateDao(): FolderStateDao
    abstract fun rulesDao(): RulesDao
    abstract fun assistantDao(): AssistantDao
}

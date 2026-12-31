package app.fwchat.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChatEntity::class, MessageEntity::class, SystemPromptEntity::class, CompactionEntity::class,
        EditBatchEntity::class, MessageEditEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun messageDao(): MessageDao
    abstract fun systemPromptDao(): SystemPromptDao
    abstract fun compactionDao(): CompactionDao
    abstract fun editDao(): EditDao

    companion object {
        const val FILE_NAME = "fwchat.db"
    }
}

/** Images jointes aux messages. */
internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN images TEXT NOT NULL DEFAULT ''")
    }
}

/** Résumés de conversation (compactage). */
internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `compactions` (`id` TEXT NOT NULL, `chatId` TEXT NOT NULL, " +
                "`anchorMessageId` TEXT NOT NULL, `kind` TEXT NOT NULL, `summary` TEXT NOT NULL, `model` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                "FOREIGN KEY(`chatId`) REFERENCES `chats`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_compactions_chatId` ON `compactions` (`chatId`)")
    }
}

/** Recherches web des réponses. */
internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN web TEXT NOT NULL DEFAULT ''")
    }
}

/** Modifications faites par `/btw`, pour pouvoir les annuler. */
internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `edit_batches` (`id` TEXT NOT NULL, `chatId` TEXT NOT NULL, `request` TEXT NOT NULL, " +
                "`partial` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                "FOREIGN KEY(`chatId`) REFERENCES `chats`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_edit_batches_chatId` ON `edit_batches` (`chatId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `message_edits` (`id` TEXT NOT NULL, `batchId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                "`targetId` TEXT NOT NULL, `summary` INTEGER NOT NULL, `before` TEXT NOT NULL, `after` TEXT NOT NULL, " +
                "`editedBefore` INTEGER NOT NULL, `updatedAtBefore` INTEGER NOT NULL, `reverted` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                "FOREIGN KEY(`batchId`) REFERENCES `edit_batches`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_edits_batchId` ON `message_edits` (`batchId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_edits_targetId` ON `message_edits` (`targetId`)")
    }
}

internal val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

/** Base de production (fichier). */
fun AppDatabase.Companion.build(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, AppDatabase.FILE_NAME)
        .addMigrations(*MIGRATIONS).build()

/** Base en mémoire (tests). */
fun AppDatabase.Companion.inMemory(context: Context): AppDatabase =
    Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java).build()

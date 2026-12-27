package app.fwchat.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ChatEntity::class, MessageEntity::class, SystemPromptEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun messageDao(): MessageDao
    abstract fun systemPromptDao(): SystemPromptDao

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

/** Base de production (fichier). */
fun AppDatabase.Companion.build(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, AppDatabase.FILE_NAME)
        .addMigrations(MIGRATION_1_2).build()

/** Base en mémoire (tests). */
fun AppDatabase.Companion.inMemory(context: Context): AppDatabase =
    Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java).build()

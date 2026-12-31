package app.fwchat.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.repo.ChatRepositoryImpl
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.PlannedEdit
import app.fwchat.domain.Role
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Une vraie base de la version 1 (creee depuis son schema exporte) s'ouvre avec la version actuelle, sans rien perdre. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun create(version: Int, name: String): SQLiteDatabase {
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        val schema = Json.parseToJsonElement(File("schemas/app.fwchat.data.db.AppDatabase/$version.json").readText())
            .jsonObject.getValue("database").jsonObject
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        for (e in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = e.getValue("tableName").jsonPrimitive.content
            db.execSQL(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            e["indices"]?.jsonArray?.forEach {
                db.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
        db.version = version
        return db
    }

    /** Ligne avec une valeur pour chaque colonne obligatoire, completee par [values]. */
    private fun SQLiteDatabase.insert(table: String, values: Map<String, Any?>) {
        val columns = LinkedHashMap<String, Any?>()
        rawQuery("PRAGMA table_info($table)", null).use {
            while (it.moveToNext()) {
                val name = it.getString(1)
                val required = it.getInt(3) == 1
                if (name in values) columns[name] = values[name]
                else if (required) columns[name] = if (it.getString(2) == "TEXT") "" else 0
            }
        }
        execSQL(
            "INSERT INTO $table (${columns.keys.joinToString { "`$it`" }}) VALUES (${columns.keys.joinToString { "?" }})",
            columns.values.toTypedArray(),
        )
    }

    @Test
    fun chatsAndMessagesOfVersion1Survive() = runBlocking {
        val v1 = create(1, "migration.db")
        v1.insert("chats", mapOf("id" to "c", "title" to "Mon chat", "modelId" to "m", "selectedRootId" to "u"))
        v1.insert("messages", mapOf("id" to "u", "chatId" to "c", "role" to "USER", "content" to "Été, « ça » ?", "status" to "COMPLETE", "selectedChildId" to "a"))
        v1.insert("messages", mapOf("id" to "a", "chatId" to "c", "parentId" to "u", "role" to "ASSISTANT", "content" to "Réponse", "reasoning" to "hum", "status" to "COMPLETE", "promptTokens" to 7))
        v1.close()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, "migration.db").addMigrations(*MIGRATIONS).build()
        try {
            val repo = ChatRepositoryImpl(db)
            assertEquals("Mon chat", repo.getChat("c")!!.title)
            val path = repo.getActivePath("c")
            assertEquals(listOf("Été, « ça » ?", "Réponse"), path.map { it.content })
            assertEquals("hum", path[1].reasoning)
            assertEquals(7, path[1].promptTokens)
            assertTrue(path.all { it.images.isEmpty() })
            val image = "00000000-0000-0000-0000-000000000001.jpg"
            val added = repo.addUserMessage("c", "a", "", listOf(image))
            assertEquals(Role.USER, added.role)
            assertEquals(listOf(image), repo.getMessage(added.id)!!.images)
        } finally {
            db.close()
        }
    }

    @Test
    fun version2GainsCompactionsAndKeepsImages() = runBlocking {
        val image = "00000000-0000-0000-0000-000000000001.jpg"
        val v2 = create(2, "migration2.db")
        v2.insert("chats", mapOf("id" to "c", "title" to "BD", "modelId" to "m", "selectedRootId" to "u"))
        v2.insert("messages", mapOf("id" to "u", "chatId" to "c", "role" to "USER", "content" to "regarde", "status" to "COMPLETE", "selectedChildId" to "a", "images" to image))
        v2.insert("messages", mapOf("id" to "a", "chatId" to "c", "parentId" to "u", "role" to "ASSISTANT", "content" to "vu", "status" to "COMPLETE"))
        v2.close()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, "migration2.db").addMigrations(*MIGRATIONS).build()
        try {
            val repo = ChatRepositoryImpl(db)
            assertEquals(listOf(image), repo.getActivePath("c")[0].images)
            assertTrue(repo.getCompactions("c").isEmpty())
            val saved = repo.saveCompaction("a", CompactionKind.STORY, "resume", "m")
            assertEquals(listOf(saved), repo.getCompactions("c"))
            repo.deleteChat("c")
            assertTrue(repo.getCompactions("c").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun version3KeepsSummariesAndGainsWebSources() = runBlocking {
        val v3 = create(3, "migration3.db")
        v3.insert("chats", mapOf("id" to "c", "title" to "T", "modelId" to "m", "selectedRootId" to "u"))
        v3.insert("messages", mapOf("id" to "u", "chatId" to "c", "role" to "USER", "content" to "q", "status" to "COMPLETE"))
        v3.insert("compactions", mapOf("id" to "k", "chatId" to "c", "anchorMessageId" to "u", "kind" to "STORY", "summary" to "S"))
        v3.close()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, "migration3.db").addMigrations(*MIGRATIONS).build()
        try {
            val repo = ChatRepositoryImpl(db)
            assertEquals("S", repo.getCompactions("c").single().summary)
            assertEquals(null, repo.getMessage("u")!!.web)
            val web = app.fwchat.domain.WebTrace(listOf("q"), listOf(app.fwchat.domain.WebSource("Titre, « a »", "https://a.fr")))
            repo.setWeb("u", web)
            assertEquals(web, repo.getMessage("u")!!.web)
            assertEquals("suit les forks", web, repo.getActivePath(repo.fork("c", "u")).single().web)
            val json = repo.exportAll()
            repo.importAll(json, replace = true)
            assertEquals(web, repo.getMessage("u")!!.web)
        } finally {
            db.close()
        }
    }

    @Test
    fun everyVersionGainsUndoableEdits() = runBlocking {
        for (version in 1..4) {
            val name = "edits$version.db"
            val old = create(version, name)
            old.insert("chats", mapOf("id" to "c", "title" to "T", "modelId" to "m", "selectedRootId" to "u"))
            old.insert("messages", mapOf("id" to "u", "chatId" to "c", "role" to "USER", "content" to "Elle fume, « là ».", "status" to "COMPLETE", "updatedAt" to 5))
            if (version >= 3) old.insert("compactions", mapOf("id" to "k", "chatId" to "c", "anchorMessageId" to "u", "kind" to "STORY", "summary" to "S"))
            old.close()
            val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(*MIGRATIONS).build()
            try {
                val repo = ChatRepositoryImpl(db)
                assertTrue(repo.observeEditBatches("c").first().isEmpty())
                if (version >= 3) assertEquals("S", repo.getCompactions("c").single().summary)
                val before = repo.getMessage("u")
                val batch = repo.applyEdits("c", "r", false, listOf(PlannedEdit("u", false, "Elle fume, « là ».", "Elle lit."))).batch!!
                assertEquals("Elle lit.", repo.getMessage("u")!!.content)
                repo.undoEdits(batch.edits.map { it.id })
                assertEquals("version $version", before, repo.getMessage("u"))
            } finally {
                db.close()
            }
        }
    }
}

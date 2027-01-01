package com.metrolist.music.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DatabaseMigrationSafetyTest {

    private val createdDbNames = mutableListOf<String>()

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        createdDbNames.forEach { dbName ->
            context.deleteDatabase(dbName)
        }
        createdDbNames.clear()
    }

    private fun seedDatabaseFromSchemaJson(
        dbName: String,
        version: Int,
        seedData: (SQLiteDatabase) -> Unit,
    ): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        createdDbNames.add(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val schemaFile = File("schemas/com.metrolist.music.db.InternalDatabase/$version.json")
        assertTrue("Schema file must exist: ${schemaFile.path}", schemaFile.isFile)
        val schemaJson = JSONObject(schemaFile.readText())
        val databaseObj = schemaJson.getJSONObject("database")
        val entities = databaseObj.getJSONArray("entities")
        val views = databaseObj.optJSONArray("views")
        val setupQueries = databaseObj.getJSONArray("setupQueries")

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val tableName = entity.getString("tableName")
                val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
                db.execSQL(createSql)
                val indices = entity.optJSONArray("indices")
                if (indices != null) {
                    for (j in 0 until indices.length()) {
                        val indexSql = indices.getJSONObject(j)
                            .getString("createSql")
                            .replace("\${TABLE_NAME}", tableName)
                        db.execSQL(indexSql)
                    }
                }
            }
            if (views != null) {
                for (i in 0 until views.length()) {
                    val view = views.getJSONObject(i)
                    val viewName = view.getString("viewName")
                    val viewSql = view.getString("createSql").replace("\${VIEW_NAME}", viewName)
                    db.execSQL(viewSql)
                }
            }
            for (i in 0 until setupQueries.length()) {
                db.execSQL(setupQueries.getString(i))
            }
            seedData(db)
            db.version = version
        }
        return dbFile
    }

    private fun readSongTitle(dbFile: File, songId: String): String? =
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT title FROM song WHERE id = ?", arrayOf(songId)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }

    private fun readUserVersion(dbFile: File): Int =
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.version
        }

    @Test
    fun `supported v37 to v38 migration preserves existing data and adds cachedPageJson`() {
        val dbName = "migration_v37_to_v38.db"
        seedDatabaseFromSchemaJson(dbName, version = 37) { db ->
            db.execSQL(
                "INSERT INTO song (id, title, duration, explicit, liked, totalPlayTime, isLocal, lyricsOffset, romanizeLyrics, isDownloaded, isUploaded, isVideo, isEpisode, isCached) " +
                    "VALUES ('song_v37', 'Song From V37', 180, 0, 1, 5000, 0, 0, 1, 0, 0, 0, 0, 0)",
            )
            db.execSQL(
                "INSERT INTO artist (id, name, lastUpdateTime, isLocal, isPodcastChannel) " +
                    "VALUES ('artist_v37', 'Artist From V37', 1000, 0, 0)",
            )
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = InternalDatabase.build(context, dbName)
        try {
            val writable = roomDb.openHelper.writableDatabase
            assertEquals(38, writable.version)

            writable.query("SELECT title FROM song WHERE id = 'song_v37'").use { cursor ->
                assertTrue("Existing song row must survive v37->v38 migration", cursor.moveToFirst())
                assertEquals("Song From V37", cursor.getString(0))
            }
            writable.query("SELECT name, cachedPageJson FROM artist WHERE id = 'artist_v37'").use { cursor ->
                assertTrue("Existing artist row must survive v37->v38 migration", cursor.moveToFirst())
                assertEquals("Artist From V37", cursor.getString(0))
                assertTrue("New cachedPageJson column must default to NULL", cursor.isNull(1))
            }
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun `supported v36 to v38 chained auto-migration preserves speed dial and song data`() {
        val dbName = "migration_v36_to_v38.db"
        seedDatabaseFromSchemaJson(dbName, version = 36) { db ->
            db.execSQL(
                "INSERT INTO song (id, title, duration, explicit, liked, totalPlayTime, isLocal, lyricsOffset, romanizeLyrics, isDownloaded, isUploaded, isVideo, isEpisode, isCached) " +
                    "VALUES ('song_v36', 'Song From V36', 210, 0, 0, 1000, 0, 0, 1, 0, 0, 0, 0, 0)",
            )
            db.execSQL(
                "INSERT INTO speed_dial_item (id, title, type, explicit, createDate) " +
                    "VALUES ('sd_v36', 'Pinned Song', 'SONG', 0, 12345)",
            )
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = InternalDatabase.build(context, dbName)
        try {
            val writable = roomDb.openHelper.writableDatabase
            assertEquals(38, writable.version)

            writable.query("SELECT title FROM song WHERE id = 'song_v36'").use { cursor ->
                assertTrue("Existing song row must survive v36->v38 migration", cursor.moveToFirst())
                assertEquals("Song From V36", cursor.getString(0))
            }
            writable.query("SELECT title, subtitleIds, albumId, albumName FROM speed_dial_item WHERE id = 'sd_v36'").use { cursor ->
                assertTrue("Existing speed_dial_item row must survive v36->v38 migration", cursor.moveToFirst())
                assertEquals("Pinned Song", cursor.getString(0))
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
            }
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun `v39 downgrade fails with IllegalStateException and does not wipe existing database`() {
        val dbName = "downgrade_v39_to_v38.db"
        val dbFile = seedDatabaseFromSchemaJson(dbName, version = 39) { db ->
            db.execSQL(
                "INSERT INTO song (id, title, duration, explicit, liked, totalPlayTime, isLocal, lyricsOffset, romanizeLyrics, isDownloaded, isUploaded, isVideo, isEpisode, isCached) " +
                    "VALUES ('song_v39_keep', 'Protected V39 Song', 200, 0, 1, 9000, 0, 0, 1, 0, 0, 0, 0, 0)",
            )
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = InternalDatabase.build(context, dbName)
        var thrown: Throwable? = null
        try {
            roomDb.openHelper.writableDatabase
        } catch (e: IllegalStateException) {
            thrown = e
        } finally {
            runCatching { roomDb.close() }
        }

        assertNotNull("Downgrade v39->v38 must fail explicitly instead of silently wiping data", thrown)
        assertEquals("Database version must remain untouched after failed downgrade", 39, readUserVersion(dbFile))
        assertEquals(
            "Existing song row must remain intact after failed downgrade",
            "Protected V39 Song",
            readSongTitle(dbFile, "song_v39_keep"),
        )
    }

    @Test
    fun `unsupported future version fails explicitly without destructive wipe`() {
        val dbName = "unsupported_v99_to_v38.db"
        val dbFile = seedDatabaseFromSchemaJson(dbName, version = 38) { db ->
            db.execSQL(
                "INSERT INTO song (id, title, duration, explicit, liked, totalPlayTime, isLocal, lyricsOffset, romanizeLyrics, isDownloaded, isUploaded, isVideo, isEpisode, isCached) " +
                    "VALUES ('song_v99_keep', 'Protected Future Song', 240, 0, 1, 4000, 0, 0, 1, 0, 0, 0, 0, 0)",
            )
        }
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.version = 99
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = InternalDatabase.build(context, dbName)
        var thrown: Throwable? = null
        try {
            roomDb.openHelper.writableDatabase
        } catch (e: IllegalStateException) {
            thrown = e
        } finally {
            runCatching { roomDb.close() }
        }

        assertNotNull("Unsupported version downgrade must fail explicitly", thrown)
        assertEquals(99, readUserVersion(dbFile))
        assertEquals("Protected Future Song", readSongTitle(dbFile, "song_v99_keep"))
    }
}

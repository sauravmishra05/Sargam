/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.db

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DatabasePragmaSafetyTest {

    @Test
    fun `applyPragmaSettings executes without SQLiteException and applies query PRAGMAs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            applyPragmaSettings(writable)

            writable.query("PRAGMA busy_timeout").use { cursor ->
                assertEquals(true, cursor.moveToFirst())
                assertEquals(60000, cursor.getInt(0))
            }
            writable.query("PRAGMA wal_autocheckpoint").use { cursor ->
                assertEquals(true, cursor.moveToFirst())
                assertEquals(1000, cursor.getInt(0))
            }
            writable.query("PRAGMA cache_size").use { cursor ->
                assertEquals(true, cursor.moveToFirst())
                assertEquals(-16000, cursor.getInt(0))
            }
        } finally {
            db.close()
        }
    }
}

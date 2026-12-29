package com.hippo.ehviewer

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.QuickSearch
import com.hippo.ehviewer.dao.historyProgressMigration
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseBackupTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    // Frozen v4 entities, including the pre-progress HISTORY table. Do not derive from v5.
    private fun fixture(test: (String, EhDatabase) -> Unit) {
        val name = "v4-${UUID.randomUUID()}.db"
        val target = Room.inMemoryDatabaseBuilder(ctx, EhDatabase::class.java).build()
        try {
            SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name), null).use { sql ->
                val gallery = "GID INTEGER NOT NULL PRIMARY KEY, TOKEN TEXT, TITLE TEXT, TITLE_JPN TEXT, " +
                    "THUMB TEXT, CATEGORY INTEGER NOT NULL, POSTED TEXT, UPLOADER TEXT, RATING REAL NOT NULL, SIMPLE_LANGUAGE TEXT"
                sql.execSQL("CREATE TABLE HISTORY (TIME INTEGER NOT NULL, MODE INTEGER NOT NULL, $gallery)")
                sql.execSQL("CREATE TABLE LOCAL_FAVORITES (TIME INTEGER NOT NULL, $gallery)")
                sql.execSQL("CREATE TABLE BOOKMARKS (PAGE INTEGER NOT NULL, TIME INTEGER NOT NULL, $gallery)")
                sql.execSQL("CREATE TABLE DOWNLOADS (STATE INTEGER NOT NULL, LEGACY INTEGER NOT NULL, TIME INTEGER NOT NULL, LABEL TEXT, $gallery)")
                sql.execSQL("CREATE TABLE DOWNLOAD_LABELS (_id INTEGER PRIMARY KEY, LABEL TEXT, TIME INTEGER NOT NULL)")
                sql.execSQL("CREATE TABLE DOWNLOAD_DIRNAME (GID INTEGER NOT NULL PRIMARY KEY, DIRNAME TEXT)")
                sql.execSQL("CREATE TABLE FILTER (MODE INTEGER NOT NULL, TEXT TEXT, ENABLE INTEGER, _id INTEGER PRIMARY KEY)")
                sql.execSQL("CREATE TABLE QUICK_SEARCH (_id INTEGER PRIMARY KEY, NAME TEXT, MODE INTEGER NOT NULL, CATEGORY INTEGER NOT NULL, " +
                    "KEYWORD TEXT, ADVANCE_SEARCH INTEGER NOT NULL, MIN_RATING INTEGER NOT NULL, PAGE_FROM INTEGER NOT NULL, PAGE_TO INTEGER NOT NULL, TIME INTEGER NOT NULL)")
                val row = "'test', 'history', 'original', 'cover', 2, 'date', 'author', 4.5, 'en'"
                sql.execSQL("INSERT INTO HISTORY VALUES(111, 5, 31, $row)")
                sql.execSQL("INSERT INTO LOCAL_FAVORITES VALUES(222, 32, $row)")
                sql.execSQL("INSERT INTO BOOKMARKS VALUES(19, 333, 31, $row)")
                sql.execSQL("INSERT INTO DOWNLOADS VALUES(3, 0, 555, 'label', 34, $row), (4, 2, 444, 'label', 33, $row)")
                sql.execSQL("INSERT INTO DOWNLOAD_LABELS VALUES(1, 'label', 444)")
                sql.execSQL("INSERT INTO DOWNLOAD_DIRNAME VALUES(33, 'dir33')")
                sql.execSQL("INSERT INTO FILTER VALUES(1, 'ignore', 1, 1)")
                sql.execSQL("INSERT INTO QUICK_SEARCH VALUES(1, 'fixture', 1, 2, 'sample', 8, 4, 5, 55, 666)")
                sql.version = 4
            }
            test(name, target)
        } finally {
            target.close()
            ctx.deleteDatabase(name)
            File(ctx.cacheDir, "$name.lck").delete()
        }
    }

    private fun verify(db: EhDatabase, stage: String, page: Int = 0, total: Int = 0) {
        assertEquals(5, db.openHelper.readableDatabase.version)
        val history = db.historyDao().list().single()
        assertEquals(31L, history.gid)
        assertEquals(111L, history.time)
        assertEquals(3, history.favoriteSlot)
        assertEquals("original", history.titleJpn)
        assertEquals(page, history.readPage)
        assertEquals(total, history.readTotal)
        assertEquals(19, db.bookmarksBao().list().single().page)
        Log.i("Reliability", "$stage: history, favorite slot, bookmark, progress $page/$total OK")
        assertEquals(2, db.downloadsDao().list().size)
        assertEquals(DownloadInfo.STATE_FINISH, db.downloadsDao().load(34)!!.state)
        val download = db.downloadsDao().load(33)!!
        assertEquals(DownloadInfo.STATE_FAILED, download.state)
        assertEquals(2, download.legacy)
        assertEquals(444L, download.time)
        assertEquals("label", download.label)
        assertEquals("label", db.downloadLabelDao().list().single().label)
        assertEquals("dir33", db.downloadDirnameDao().load(33)!!.dirname)
        Log.i("Reliability", "$stage: downloads, states, label, directory OK")
        assertEquals(222L, db.localFavoritesDao().load(32)!!.time)
        assertEquals("ignore", db.filterDao().list().single().text)
        assertEquals(QuickSearch(null, "fixture", 1, 2, "sample", 8, 4, 5, 55, 666),
            db.quickSearchDao().list().single { it.name == "fixture" }.copy(id = null))
        Log.i("Reliability", "$stage: local favorites, filter, quick search fields OK")
    }

    @Test fun migrateAndRoundTrip() = fixture { name, target ->
        val file = File.createTempFile("backup", ".db", ctx.cacheDir)
        val source = Room.databaseBuilder(ctx, EhDatabase::class.java, name).addMigrations(historyProgressMigration).build()
        try {
            verify(source, "v4->v5")
            source.historyDao().update(source.historyDao().load(31)!!.apply { readPage = 23; readTotal = 60 })
            verify(source, "before export", 23, 60)
            DatabaseBackup(source).exportDB(ctx, Uri.fromFile(file))
            target.downloadsDao().insert(source.downloadsDao().load(34)!!)
            target.quickSearchDao().insert(QuickSearch(1, "existing"))
            val backup = DatabaseBackup(target)
            val delta = backup.importDB(ctx, Uri.fromFile(file))
            assertEquals(33L, delta.downloads.single().gid)
            assertTrue(backup.importDB(ctx, Uri.fromFile(file)).downloads.isEmpty())
            assertEquals(2, target.quickSearchDao().list().size)
            assertEquals(1L, target.quickSearchDao().list().single { it.name == "existing" }.id)
            verify(target, "export->import twice", 23, 60)
        } finally {
            source.close()
            file.delete()
        }
    }

    @Test fun importOldDatabaseAndRejectInvalidBackup() = fixture { name, target ->
        val original = ctx.getDatabasePath(name)
        val backup = DatabaseBackup(target)
        backup.importDB(ctx, Uri.fromFile(original))
        verify(target, "v4 import")
        SQLiteDatabase.openDatabase(original.path, null, SQLiteDatabase.OPEN_READONLY).use { assertEquals(4, it.version) }
        val bad = File.createTempFile("invalid", ".db", ctx.cacheDir)
        try {
            bad.writeText("invalid database")
            assertTrue(runCatching { backup.importDB(ctx, Uri.fromFile(bad)) }.isFailure)
            verify(target, "after invalid import")
        } finally {
            bad.delete()
        }
    }
}

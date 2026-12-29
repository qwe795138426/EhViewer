package com.hippo.ehviewer.ui.scene

import android.view.View
import android.widget.TextView
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.HistoryWrites
import com.hippo.ehviewer.dao.ReadingMark
import com.hippo.ehviewer.dao.historyProgressMigration
import com.hippo.ehviewer.gallery.VisibleReading
import com.hippo.ehviewer.spider.ProgressFiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingMarkTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun oldHistorySurvivesMigration() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(inst.targetContext)
            .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE HISTORY(GID INTEGER PRIMARY KEY, TITLE TEXT)")
                    db.execSQL("INSERT INTO HISTORY VALUES (45, 'sample')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        try {
            val db = helper.writableDatabase
            historyProgressMigration.migrate(db)
            db.query("SELECT TITLE,READ_PAGE,READ_TOTAL FROM HISTORY WHERE GID=45").use {
                assertTrue(it.moveToFirst())
                assertEquals("sample", it.getString(0))
                assertEquals(0, it.getInt(1))
                assertEquals(0, it.getInt(2))
            }
        } finally {
            helper.close()
        }
    }

    @Test fun viewportRequiresSuccessfulDisplay() {
        val session = VisibleReading(12)
        session.viewport(0, 0)
        session.shown(1)
        assertEquals(0, session.page)
        session.shown(0)
        assertEquals(1, session.page)
        session.viewport(1, 1)
        assertEquals(2, session.page)
        session.viewport(10, 11)
        assertEquals(2, session.page)
        session.shown(11)
        session.shown(10)
        assertEquals(12, session.page)
        session.unbind(1)
        session.viewport(1, 1)
        assertEquals(12, session.page)
        session.shown(1)
        assertEquals(2, session.page)
        assertEquals(2, session.takePage())
        assertNull(session.takePage())
        session.viewport(0, 0)
        assertEquals(1, session.takePage())
    }

    @Test fun resumeFileWritesAreOrderedPerBook() = runBlocking {
        val gid = -System.nanoTime()
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val page = AtomicInteger(-1)
        try {
            ProgressFiles.write(gid) {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                page.set(10)
            }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            ProgressFiles.write(gid) { page.set(0) }
            ProgressFiles.write(gid - 1) { page.compareAndSet(-1, -2) }
            withTimeout(3000) { ProgressFiles.await(gid - 1) }
            assertEquals(-2, page.get())
        } finally {
            release.countDown()
        }
        withTimeout(3000) { ProgressFiles.await(gid) }
        assertEquals(0, page.get())
    }

    @Test fun delayedReaderCannotUndoHistoryActions() {
        val db = Room.inMemoryDatabaseBuilder(inst.targetContext, EhDatabase::class.java).build()
        try {
            val dao = db.historyDao()
            val workers = ArrayDeque<Runnable>()
            val writes = HistoryWrites(dao, Any()) { workers.addLast(it) }
            val book = BaseGalleryInfo(gid = 1, title = "A")
            // Hold the older IO callback until the subsequent operation has completed.
            fun runNewestFirst() {
                assertTrue(workers.size >= 2)
                while (workers.isNotEmpty()) workers.removeLast().run()
            }
            writes.save(book, 9, 10)
            book.gid = 2
            book.title = "B"
            writes.save(book, 4, 12)
            runNewestFirst()
            assertEquals("A", dao.load(1)?.title)
            assertEquals(9, dao.load(1)?.readPage)
            assertEquals(4, dao.load(2)?.readPage)
            writes.save(book, 12, 12)
            writes.save(book, 2, 12)
            runNewestFirst()
            assertEquals(2, dao.load(2)?.readPage)
            writes.save(book, 11, 12)
            writes.reset(listOf(2L))
            runNewestFirst()
            assertEquals(0, dao.load(2)?.readPage)
            assertEquals(0, dao.load(2)?.readTotal)
            writes.save(book, 7, 12)
            val beforeDelete = writes.beginDetail(book.gid)
            writes.delete(2)
            beforeDelete(book)
            runNewestFirst()
            assertNull(dao.load(2))
            assertEquals(9, dao.load(1)?.readPage)
            writes.save(book, 8, 12)
            val beforeClear = writes.beginDetail(book.gid)
            writes.clear()
            beforeClear(book)
            runNewestFirst()
            assertTrue(dao.list().isEmpty())
            writes.beginDetail(book.gid)(book)
            writes.save(book, 1, 12)
            writes.reset(listOf(2L))
            writes.save(book, 3, 12)
            runNewestFirst()
            assertEquals(3, dao.list().single().readPage)
        } finally {
            db.close()
        }
    }

    @Test fun progressSurvivesDetailRevisitAndCanBeCleared() = runBlocking {
        val info = BaseGalleryInfo(gid = -System.nanoTime(), title = "sample")
        val dao = EhApplication.ehDatabase.historyDao()
        suspend fun state(): ReadingMark? {
            EhDB.history.drain()
            return dao.marks(listOf(info.gid)).first().singleOrNull()
        }
        try {
            EhDB.history.save(info)
            assertEquals(ReadingMark(info.gid, 0, 0), state())
            EhDB.history.save(info, 6, 42)
            EhDB.history.save(info)
            assertEquals(ReadingMark(info.gid, 6, 42), state())
            EhDB.history.reset(listOf(info.gid))
            assertEquals(0, state()?.page)
        } finally {
            EhDB.history.delete(info.gid)
        }
        assertNull(state())
    }

    @Test fun badgeResetsOnReuse() = inst.runOnMainSync {
        val view = TextView(inst.targetContext)
        view.bindReadingMark(ReadingMark(2, 0, 0))
        assertEquals(view.context.getString(R.string.reading_visited), view.text.toString())
        view.bindReadingMark(ReadingMark(3, 7, 20))
        assertEquals(view.context.getString(R.string.reading_at_page, 7), view.text.toString())
        view.bindReadingMark(ReadingMark(4, 20, 20))
        assertEquals(view.context.getString(R.string.reading_finished), view.text.toString())
        view.bindReadingMark(null)
        assertEquals(View.GONE, view.visibility)
    }
}

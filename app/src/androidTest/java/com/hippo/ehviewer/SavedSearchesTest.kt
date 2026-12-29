package com.hippo.ehviewer

import android.os.Looper
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.QuickSearch
import com.hippo.ehviewer.dao.SavedSearches
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedSearchesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun orderSurvivesEqualTimesAndRapidReopen() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(inst.targetContext, EhDatabase::class.java).build()
        try {
            val store = SavedSearches {
                check(Looper.myLooper() != Looper.getMainLooper())
                db
            }
            val dao = db.quickSearchDao()
            for (n in 1L..4L) dao.insert(QuickSearch(n, "query $n", time = 7, minRating = n.toInt()))
            val initial = store.load().await()
            inst.runOnMainSync {
                store.reorder(listOf(4L, 1L, 2L, 3L))
                store.remove(initial[1])
                store.add(QuickSearch(name = "ocean", keyword = "tag:sea", pageFrom = 60))
            }
            val rows = store.load().await()
            assertEquals(listOf("query 4", "query 1", "query 3", "ocean"), rows.map { it.name })
            assertEquals(4, rows.first().minRating)
            assertEquals(60, rows.last().pageFrom)
            assertEquals("tag:sea", rows.last().keyword)
            assertEquals(rows, dao.list())
        } finally {
            db.close()
        }
    }

    @Test fun staleEditsCannotOverwriteNewRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(inst.targetContext, EhDatabase::class.java).build()
        try {
            val store = SavedSearches { db }
            val original = store.add(QuickSearch(name = "first")).await().single()
            val row = original.copy(name = "replacement")
            db.quickSearchDao().update(row)
            assertEquals(listOf(row), store.remove(original).await())
            val current = store.add(QuickSearch(name = "second")).await()
            assertTrue(runCatching { store.reorder(listOf(original.id!!)).await() }.isFailure)
            assertTrue(runCatching { store.add(QuickSearch(name = "second")).await() }.isFailure)
            assertEquals(current, store.load().await())
            Unit
        } finally {
            db.close()
        }
    }
}

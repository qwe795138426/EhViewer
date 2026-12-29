package com.hippo.ehviewer.widget

import android.database.SQLException
import com.hippo.ehviewer.EhApplication.Companion.searchDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** Non-suspending SQLite operations share a FIFO lane independent of the search view's lifetime. */
internal val SearchHistory = HistoryQueue { searchDatabase }

internal class HistoryQueue(private val database: () -> SearchDatabase) {
    private val lane = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + lane)

    private fun write(block: SearchDatabase.() -> Unit) = scope.async {
        try {
            database().block()
            true
        } catch (_: SQLException) {
            false // Never log private queries or block navigation when storage fails.
        }
    }

    fun add(query: String) = write { addQuery(query) }
    fun delete(query: String) = write { deleteQuery(query) }
    fun clear() = write { clearQuery() }
    suspend fun suggestions(prefix: String, limit: Int) = withContext(lane) {
        try {
            database().getSuggestions(prefix, limit)
        } catch (_: SQLException) {
            emptyArray<String>()
        }
    }
}

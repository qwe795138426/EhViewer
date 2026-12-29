package com.hippo.ehviewer.dao

import com.hippo.ehviewer.EhApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** A confirmed drawer edit survives view recreation. Never retain a view in this queue. */
internal class SavedSearches(private val database: () -> EhDatabase) {
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private fun submit(edit: (QuickSearchDao, List<QuickSearch>) -> Unit) = writer.async {
        val db = database()
        val dao = db.quickSearchDao()
        db.runInTransaction<List<QuickSearch>> {
            edit(dao, dao.list())
            dao.list()
        }
    }

    fun load() = writer.async { database().quickSearchDao().list() }

    fun add(row: QuickSearch) = submit { dao, current ->
        require(!row.name.isNullOrBlank() && current.none { it.name == row.name })
        val last = current.lastOrNull()?.time ?: 0L
        dao.insert(row.copy(id = null, time = maxOf(System.currentTimeMillis(), last)))
    }

    fun remove(row: QuickSearch) = submit { dao, current ->
        // A stale confirmation must never delete a replacement that reused the row ID.
        current.singleOrNull { it.id == row.id && it.copy(time = row.time) == row }?.let(dao::delete)
    }

    fun reorder(ids: List<Long>) = submit { dao, current ->
        val rows = current.associateBy { it.id }
        require(ids.size == rows.size && ids.toSet() == rows.keys)
        // Preserve the timestamp range when possible; disambiguate same-millisecond imports.
        var previous = Long.MIN_VALUE
        val changed = ids.mapIndexedNotNull { index, id ->
            val old = rows.getValue(id)
            val stamp = maxOf(current[index].time, previous + 1)
            check(stamp > previous)
            previous = stamp
            if (old.time == stamp) null else old.copy(time = stamp)
        }
        if (changed.isNotEmpty()) dao.update(changed)
    }

    companion object {
        val shared = SavedSearches { EhApplication.ehDatabase }
    }
}

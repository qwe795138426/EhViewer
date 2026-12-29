package com.hippo.ehviewer.dao

import com.hippo.ehviewer.client.data.GalleryInfo
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.Executors

// A pause checkpoint must not wait for unrelated blocking transfers in Dispatchers.IO.
private val historyWriter = Executors.newSingleThreadExecutor { Thread(it, "HistoryWrites") }

/** Capture user actions before dispatch. Any IO worker can drain earlier work, never overtake it. */
internal class HistoryWrites(
    private val dao: HistoryDao,
    private val lock: Any,
    private val executor: Executor = historyWriter,
) {
    private val pending = ConcurrentLinkedQueue<() -> Unit>()
    private val details = mutableMapOf<Long, Any>()

    private fun submit(action: () -> Unit) {
        pending.add(action)
        executor.execute(::drain)
    }

    fun drain() = synchronized(lock) {
        while (true) (pending.poll() ?: break).invoke()
    }

    // Keep only in-flight visits. A late response is not a new visit after a deletion.
    @Synchronized
    fun beginDetail(gid: Long): (GalleryInfo?) -> Unit {
        val token = Any()
        details[gid] = token
        return { result ->
            synchronized(this) {
                if (details[gid] === token) {
                    details.remove(gid)
                    if (result != null && result.gid == gid) save(result)
                }
            }
        }
    }

    @Synchronized
    fun save(gallery: GalleryInfo, page: Int = 0, total: Int = 0) {
        details.remove(gallery.gid)
        val info = HistoryInfo(gallery).apply { time = System.currentTimeMillis() }
        val localCopy = gallery is LocalFavoriteInfo
        submit {
            val old = dao.load(info.gid)
            // Local rows always say -1. They cannot establish that a cloud copy was removed.
            if (localCopy && old != null && old.favoriteSlot >= 0) info.favoriteSlot = old.favoriteSlot
            if (page in 1..total) {
                info.readPage = page
                info.readTotal = total
            } else if (old != null) {
                info.readPage = old.readPage
                info.readTotal = old.readTotal
            }
            if (old == null) dao.insert(info) else dao.update(info)
        }
    }

    fun favorite(gid: Long, slot: Int) = submit {
        dao.load(gid)?.let {
            it.favoriteSlot = slot
            dao.update(it)
        }
    }

    @Synchronized
    fun delete(gid: Long) {
        details.remove(gid)
        submit { dao.deleteByGid(gid) }
    }

    @Synchronized
    fun clear() {
        details.clear()
        submit { dao.deleteAll() }
    }

    fun reset(gids: List<Long>) {
        val snapshot = gids.toList()
        submit { snapshot.chunked(900).forEach(dao::resetMarks) }
    }
}

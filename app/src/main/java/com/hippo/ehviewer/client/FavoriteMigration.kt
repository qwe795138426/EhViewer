package com.hippo.ehviewer.client

import com.hippo.ehviewer.dao.LocalFavoriteInfo
import com.hippo.ehviewer.dao.LocalFavoritesDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Each verified item commits independently. An interrupted batch leaves the rest untouched. */
internal object FavoriteMigration {
    private val lock = Mutex()

    suspend fun move(
        selection: List<LocalFavoriteInfo>,
        slot: Int,
        dao: LocalFavoritesDao,
        confirm: suspend (Long, String, Int) -> Boolean,
        moved: (Long, Int) -> Unit,
    ): Int = lock.withLock {
        require(slot in 0..9)
        val items = selection.distinctBy { it.gid }
        var remaining = items.size
        for (item in items) {
            currentCoroutineContext().ensureActive()
            val token = item.token?.takeIf { it.isNotBlank() } ?: continue
            val current = dao.load(item.gid)
            if (current == null) {
                remaining--
                continue
            }
            if (current.token != token || current.time != item.time) continue
            val verified = try {
                confirm(item.gid, token, slot)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Avoid sending more writes after transport, authentication or quota failure.
                break
            }
            currentCoroutineContext().ensureActive()
            if (verified && dao.deleteIfUnchanged(item.gid, item.time, token) == 1) {
                moved(item.gid, slot)
                remaining--
            }
        }
        remaining
    }
}

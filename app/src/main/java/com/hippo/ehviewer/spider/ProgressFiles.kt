package com.hippo.ehviewer.spider

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** A reader may reopen while the previous queen is still writing its local resume page. */
internal object ProgressFiles {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(4))
    private val pending = mutableMapOf<Long, Job>()

    fun write(gid: Long, action: () -> Unit) {
        synchronized(pending) {
            val previous = pending[gid]
            val next = scope.launch {
                previous?.join()
                runCatching(action).onFailure { Log.e("ProgressFiles", "Cannot write SpiderInfo", it) }
            }
            pending[gid] = next
            next.invokeOnCompletion {
                synchronized(pending) { if (pending[gid] === next) pending.remove(gid) }
            }
        }
    }

    suspend fun await(gid: Long) {
        synchronized(pending) { pending[gid] }?.join()
    }
}

package com.hippo.ehviewer

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.room.Room
import androidx.room.RoomDatabase
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.HistoryWrites
import com.hippo.ehviewer.gallery.VisibleReading
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers

/** Bound only by an instrumentation test in the same UID, with its own disposable DB. */
class HistoryProbe : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun getType(uri: Uri) = null

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        check(Looper.myLooper() != Looper.getMainLooper())
        val name = "probe-${UUID.fromString(arg)}.db"
        val threads = ConcurrentLinkedQueue<String>()
        val db = Room.databaseBuilder(requireNotNull(context), EhDatabase::class.java, name)
            .setQueryCallback(RoomDatabase.QueryCallback { sql, _ ->
                if (sql.contains("HISTORY", true)) threads.add(Thread.currentThread().name)
            }, Executor { it.run() }).build()
        val dao = db.historyDao()
        val info = BaseGalleryInfo().apply { gid = -73L }
        val busy = method == "busy"
        if (busy) {
            // Occupy only this disposable process's IO pool. If the controller fails to kill
            // the process the workers still time out. No real file transfers or network.
            val count = maxOf(64, Runtime.getRuntime().availableProcessors())
            val started = CountDownLatch(count)
            val release = CountDownLatch(1)
            repeat(count) {
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
            check(started.await(5, TimeUnit.SECONDS))
        }
        if (method == "pause" || method == "display" || busy) {
            val writes = HistoryWrites(dao, Any())
            val queued = CountDownLatch(1)
            val ui = Handler(Looper.getMainLooper())
            ui.post {
                lateinit var reading: VisibleReading
                fun consume() {
                    reading.takePage()?.let { writes.save(info, it, 20) }
                    writes.favorite(info.gid, 2)
                    queued.countDown()
                }
                reading = VisibleReading(20) { if (method == "display") ui.post { consume() } }
                val index = if (method == "pause") 5 else if (busy) 17 else 13
                reading.viewport(index, index)
                reading.shown(index)
                if (method == "pause" || busy) consume()
            }
            check(queued.await(5, TimeUnit.SECONDS))
            // Observe the normal asynchronous commit without invoking drain on the test thread.
            val deadline = android.os.SystemClock.uptimeMillis() + 5000
            // Simulate a short background grace period, independent of commit acknowledgement.
            if (busy) Thread.sleep(750)
            while (!busy && dao.load(info.gid)?.let { it.readPage == (if (method == "pause") 6 else 14) && it.favoriteSlot == 2 } != true) {
                check(android.os.SystemClock.uptimeMillis() < deadline)
                Thread.sleep(10)
            }
        }
        val row = checkNotNull(dao.load(info.gid))
        val result = Bundle().apply {
            putInt("pid", Process.myPid())
            putInt("page", row.readPage)
            putInt("total", row.readTotal)
            putInt("slot", row.favoriteSlot)
            putStringArrayList("threads", ArrayList(threads.distinct()))
        }
        if (method != "display" && !busy) db.close()
        return result
    }
}

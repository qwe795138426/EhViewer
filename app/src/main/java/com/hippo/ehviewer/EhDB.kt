/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import androidx.paging.PagingSource
import androidx.room.Room.databaseBuilder
import com.hippo.ehviewer.EhApplication.Companion.ehDatabase
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.BasicDao
import com.hippo.ehviewer.dao.DownloadDirname
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.DownloadLabel
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.Filter
import com.hippo.ehviewer.dao.HistoryInfo
import com.hippo.ehviewer.dao.HistoryWrites
import com.hippo.ehviewer.dao.LocalFavoriteInfo
import com.hippo.ehviewer.dao.historyProgressMigration
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.unifile.publishDocument

object EhDB {
    private val TAG = EhDB::class.java.simpleName
    private val db = ehDatabase

    // Fix state
    @get:Synchronized
    val allDownloadInfo: List<DownloadInfo>
        get() = db.downloadsDao().list().onEach {
            if (it.state == DownloadInfo.STATE_WAIT || it.state == DownloadInfo.STATE_DOWNLOAD) {
                it.state = DownloadInfo.STATE_NONE
            }
        }

    // UI objects change in place. Freeze each command before dispatch, including reorder
    // timestamps. The single writer also orders an immediate rename/delete after an insert.
    private val downloadWriter = java.util.concurrent.Executors.newSingleThreadExecutor()

    internal fun awaitDownloadWrites() {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        downloadWriter.submit {}.get()
    }

    private fun DownloadInfo.snapshot() = DownloadInfo(this).also {
        it.state = state
        it.time = time
        it.legacy = legacy
        it.label = label
    }

    fun updateDownloadInfo(downloadInfos: List<DownloadInfo>) {
        val rows = downloadInfos.map { it.snapshot() }
        downloadWriter.execute { db.downloadsDao().update(rows) }
    }

    fun putDownloadInfo(downloadInfo: DownloadInfo) {
        val row = downloadInfo.snapshot()
        downloadWriter.execute {
            db.downloadsDao().run {
                if (load(row.gid) != null) update(row) else insert(row)
            }
        }
    }

    fun removeDownloadInfo(downloadInfo: DownloadInfo) {
        val row = downloadInfo.snapshot()
        downloadWriter.execute { db.downloadsDao().delete(row) }
    }

    @get:Synchronized
    val allDownloadDirname: List<DownloadDirname>
        get() = db.downloadDirnameDao().list()

    @Synchronized
    fun getDownloadDirname(gid: Long): String? {
        val dao = db.downloadDirnameDao()
        val raw = dao.load(gid)
        return raw?.dirname
    }

    fun putDownloadDirname(gid: Long, dirname: String?) = downloadWriter.execute {
        val dao = db.downloadDirnameDao()
        var raw = dao.load(gid)
        if (raw != null) {
            raw.dirname = dirname
            dao.update(raw)
        } else {
            raw = DownloadDirname(gid, dirname)
            dao.insert(raw)
        }
    }

    fun removeDownloadDirname(gid: Long) = downloadWriter.execute {
        val dao = db.downloadDirnameDao()
        dao.deleteByKey(gid)
    }

    @get:Synchronized
    val allDownloadLabelList: List<DownloadLabel>
        get() = db.downloadLabelDao().list()

    fun addDownloadLabel(label: String): DownloadLabel {
        val raw = DownloadLabel(label = label, time = System.currentTimeMillis())
        val snapshot = raw.copy()
        downloadWriter.execute { raw.id = db.downloadLabelDao().insert(snapshot) }
        return raw
    }

    fun updateDownloadLabel(raw: DownloadLabel) {
        val label = raw.label
        downloadWriter.execute {
            db.downloadLabelDao().update(raw.copy(label = label))
        }
    }

    fun moveDownloadLabel(fromPosition: Int, toPosition: Int) = downloadWriter.execute {
        if (fromPosition == toPosition) {
            return@execute
        }
        val reverse = fromPosition > toPosition
        val offset = if (reverse) toPosition else fromPosition
        val limit = if (reverse) fromPosition - toPosition + 1 else toPosition - fromPosition + 1
        val dao = db.downloadLabelDao()
        val list = dao.list(offset, limit)
        val step = if (reverse) 1 else -1
        val start = if (reverse) limit - 1 else 0
        val end = if (reverse) 0 else limit - 1
        val toTime = list[end].time
        var i = end
        while (if (reverse) i < start else i > 0) {
            val aTime = list[i].time
            val bTime = list[i + step].time
            list[i].time = if (aTime == bTime) bTime + step else bTime
            i += step
        }
        list[start].time = toTime
        dao.update(list)
    }

    fun removeDownloadLabel(raw: DownloadLabel) = downloadWriter.execute {
        db.downloadLabelDao().delete(raw)
    }

    @get:Synchronized
    val allLocalFavorites: List<GalleryInfo>
        get() {
            val dao = db.localFavoritesDao()
            val list = dao.list()
            return ArrayList<GalleryInfo>(list)
        }

    @Synchronized
    fun searchLocalFavorites(query: String): List<GalleryInfo> {
        val dao = db.localFavoritesDao()
        val list = dao.list(query)
        return ArrayList<GalleryInfo>(list)
    }

    @Synchronized
    fun removeLocalFavorites(gid: Long) {
        db.localFavoritesDao().deleteByKey(gid)
    }

    @Synchronized
    fun removeLocalFavorites(gidArray: LongArray) {
        val dao = db.localFavoritesDao()
        for (gid in gidArray) {
            dao.deleteByKey(gid)
        }
    }

    @Synchronized
    fun containLocalFavorites(gid: Long): Boolean {
        val dao = db.localFavoritesDao()
        return dao.contains(gid)
    }

    @Synchronized
    internal fun localFavoriteIds(gids: Set<Long>): Set<Long> {
        val dao = db.localFavoritesDao()
        return gids.chunked(900).flatMapTo(hashSetOf(), dao::existingIds)
    }

    @Synchronized
    fun putLocalFavorites(galleryInfo: GalleryInfo) {
        val dao = db.localFavoritesDao()
        if (null == dao.load(galleryInfo.gid)) {
            val info: LocalFavoriteInfo
            if (galleryInfo is LocalFavoriteInfo) {
                info = galleryInfo
            } else {
                info = LocalFavoriteInfo(galleryInfo)
                info.time = System.currentTimeMillis()
            }
            dao.insert(info)
        }
    }

    @Synchronized
    fun putLocalFavorites(galleryInfoList: List<GalleryInfo>) {
        // One page per transaction. Keep existing metadata and timestamps on retries.
        val dao = db.localFavoritesDao()
        db.runInTransaction {
            galleryInfoList.distinctBy { it.gid }.chunked(900).forEach { batch ->
                val existing = dao.existingIds(batch.map { it.gid }).toHashSet()
                for (row in batch) {
                    if (row.gid in existing) continue
                    dao.insert(row as? LocalFavoriteInfo ?: LocalFavoriteInfo(row).apply { time = System.currentTimeMillis() })
                }
            }
        }
    }

    @Synchronized
    internal fun applyCloudFavorites(confirmed: Set<Long>, target: Int): Map<Long, Int> {
        history.drain()
        val slots = mutableMapOf<Long, Int>()
        db.runInTransaction {
            for (gid in confirmed) {
                val slot = if (target >= 0) target else if (db.localFavoritesDao().contains(gid)) -1 else -2
                slots[gid] = slot
                db.historyDao().load(gid)?.let { previous ->
                    previous.favoriteSlot = slot
                    db.historyDao().update(previous)
                }
            }
        }
        return slots
    }

    // Flush earlier reading events before the transaction. Failure rolls back the whole batch,
    // including history badges. A local copy never supersedes an existing cloud favorite.
    @Synchronized
    internal fun editLocalFavorites(rows: List<LocalFavoriteInfo>, add: Boolean, cloudSlot: Int? = null) {
        history.drain()
        db.runInTransaction {
            val slot = cloudSlot ?: if (add) -1 else -2
            rows.chunked(900).forEach { batch ->
                val gids = batch.map { it.gid }
                if (add) {
                    for (row in batch) putLocalFavorites(row)
                } else {
                    db.localFavoritesDao().deleteByGids(gids)
                }
                db.historyDao().setLocalFavoriteSlot(gids, slot, preserveCloud = cloudSlot == null)
            }
        }
    }

    fun historyLazyList(status: Int, term: String): PagingSource<Int, HistoryInfo> =
        db.historyDao().listLazy(status, term)

    internal val history = HistoryWrites(db.historyDao(), this)

    fun updateHistoryFavSlot(gid: Long, slot: Int) {
        history.favorite(gid, slot)
    }

    @get:Synchronized
    val allFilter: List<Filter>
        get() = db.filterDao().list()

    @Synchronized
    fun addFilter(filter: Filter): Boolean {
        val existFilter = db.filterDao().load(filter.text!!, filter.mode)
        return if (existFilter == null) {
            filter.id = null
            filter.id = db.filterDao().insert(filter)
            true
        } else {
            false
        }
    }

    @Synchronized
    fun deleteFilter(filter: Filter) {
        check(db.filterDao().delete(filter) == 1)
    }

    @Synchronized
    fun triggerFilter(filter: Filter) {
        val enabled = filter.enable != true
        check(db.filterDao().setEnabled(requireNotNull(filter.id), enabled) == 1)
        filter.enable = enabled
    }

    fun exportDB(context: Context, uri: Uri): Boolean = runCatching {
        awaitDownloadWrites()
        history.drain()
        DatabaseBackup(db).exportDB(context, uri)
        true
    }.getOrElse {
        Log.e(TAG, "Export failed: ${it.javaClass.simpleName}")
        false
    }

    fun importDB(context: Context, uri: Uri): String? = runCatching {
        awaitDownloadWrites()
        history.drain()
        val imported = DatabaseBackup(db).importDB(context, uri)
        DownloadManager.onImported(imported)
        null
    }.getOrElse {
        Log.e(TAG, "Import failed: ${it.javaClass.simpleName}")
        context.getString(R.string.settings_advanced_import_data_cant_read)
    }
}

internal class DatabaseBackup(private val db: EhDatabase) {
    class Imported(
        val labels: List<DownloadLabel>,
        val downloads: List<DownloadInfo>,
        val directories: List<DownloadDirname>,
    )

    private fun <T> copyDao(from: BasicDao<T>, to: BasicDao<T>) {
        val list = from.list()
        for (item in list) to.insert(item)
    }

    private inline fun <T> EhDatabase.useDatabase(block: (EhDatabase) -> T): T =
        try { block(this) } finally { close() }

    fun exportDB(context: Context, uri: Uri) {
        val name = "export-${java.util.UUID.randomUUID()}.db"
        try {
            databaseBuilder(context, EhDatabase::class.java, name).build().useDatabase { out ->
                db.runInTransaction {
                    out.runInTransaction {
                        copyDao(db.bookmarksBao(), out.bookmarksBao())
                        copyDao(db.downloadsDao(), out.downloadsDao())
                        copyDao(db.downloadLabelDao(), out.downloadLabelDao())
                        copyDao(db.downloadDirnameDao(), out.downloadDirnameDao())
                        copyDao(db.historyDao(), out.historyDao())
                        copyDao(db.quickSearchDao(), out.quickSearchDao())
                        copyDao(db.localFavoritesDao(), out.localFavoritesDao())
                        copyDao(db.filterDao(), out.filterDao())
                    }
                }
            }
            publishDocument(context, uri, context.getDatabasePath(name))
        } finally {
            context.deleteDatabase(name)
            // Room leaves this separate lock behind for every unique snapshot name.
            java.io.File(context.cacheDir, "$name.lck").delete()
        }
    }

    fun importDB(context: Context, uri: Uri): Imported {
        val name = "import-${java.util.UUID.randomUUID()}.db"
        try {
            // Android may delete and recreate a corrupt file on writable open. Check the private
            // copy read-only first, so a bad backup cannot be reported as an empty success.
            val file = context.getDatabasePath(name)
            requireNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")).use { asset ->
                val expected = asset.length
                val copied = asset.createInputStream().use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                check(copied > 0 && (expected < 0 || copied == expected))
            }
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { sql ->
                check(sql.version > 0)
                sql.rawQuery("PRAGMA quick_check", null).use {
                    check(it.moveToFirst() && it.getString(0) == "ok")
                }
            }
            return databaseBuilder(context, EhDatabase::class.java, name)
                .addMigrations(historyProgressMigration)
                .build().useDatabase { source ->
                    // Force opening and schema validation before touching the destination.
                    val labels = source.downloadLabelDao().list()
                    synchronized(EhDB) {
                        db.runInTransaction(java.util.concurrent.Callable { merge(source, labels) })
                    }
                }
        } finally {
            context.deleteDatabase(name)
            java.io.File(context.cacheDir, "$name.lck").delete()
        }
    }

    private fun merge(source: EhDatabase, labels: List<DownloadLabel>): Imported {
        val existing = db.downloadLabelDao().list().mapTo(hashSetOf()) { it.label }
        val newLabels = labels.filter { existing.add(it.label) }.onEach {
            it.id = null
            it.id = db.downloadLabelDao().insert(it)
        }
        val downloads = source.downloadsDao().list().filter { db.downloadsDao().load(it.gid) == null }.onEach {
            if (it.state == DownloadInfo.STATE_WAIT || it.state == DownloadInfo.STATE_DOWNLOAD) {
                it.state = DownloadInfo.STATE_NONE
            }
            db.downloadsDao().insert(it)
        }
        val dirs = source.downloadDirnameDao().list().filter { db.downloadDirnameDao().load(it.gid) == null }
        dirs.forEach { db.downloadDirnameDao().insert(it) }
        source.historyDao().list().forEach {
            if (db.historyDao().load(it.gid) == null) db.historyDao().insert(it)
        }
        // Backup-local row IDs may already belong to unrelated searches in this database.
        val names = db.quickSearchDao().list().mapTo(hashSetOf()) { it.name }
        source.quickSearchDao().list().forEach {
            if (names.add(it.name)) db.quickSearchDao().insert(it.copy(id = null))
        }
        source.localFavoritesDao().list().forEach {
            if (!db.localFavoritesDao().contains(it.gid)) db.localFavoritesDao().insert(it)
        }
        val bookmarks = db.bookmarksBao().list().mapTo(hashSetOf()) { it.gid }
        source.bookmarksBao().list().forEach {
            if (bookmarks.add(it.gid)) db.bookmarksBao().insert(it)
        }
        val filters = db.filterDao().list().mapTo(hashSetOf()) { it.mode to it.text }
        source.filterDao().list().forEach {
            if (filters.add(it.mode to it.text)) db.filterDao().insert(it.copy(id = null))
        }
        return Imported(newLabels, downloads, dirs)
    }
}

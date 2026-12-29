/*
 * Copyright 2022 Moedog
 *
 * This file is part of EhViewer
 *
 * EhViewer is free software: you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * EhViewer is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with EhViewer.
 * If not, see <https://www.gnu.org/licenses/>.
 */
package com.hippo.ehviewer.dao

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val historyProgressMigration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE HISTORY ADD COLUMN READ_PAGE INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE HISTORY ADD COLUMN READ_TOTAL INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(
    entities = [BookmarkInfo::class, DownloadInfo::class, DownloadLabel::class, DownloadDirname::class, Filter::class, HistoryInfo::class, LocalFavoriteInfo::class, QuickSearch::class],
    version = 5,
    exportSchema = false,
)
abstract class EhDatabase : RoomDatabase() {
    abstract fun bookmarksBao(): BookmarksDao
    abstract fun downloadDirnameDao(): DownloadDirnameDao
    abstract fun downloadLabelDao(): DownloadLabelDao
    abstract fun downloadsDao(): DownloadsDao
    abstract fun filterDao(): FilterDao
    abstract fun historyDao(): HistoryDao
    abstract fun localFavoritesDao(): LocalFavoritesDao
    abstract fun quickSearchDao(): QuickSearchDao
}

fun buildMainDB(context: Context): EhDatabase {
    // TODO: Remove allowMainThreadQueries
    return Room.databaseBuilder(context, EhDatabase::class.java, "eh.db").allowMainThreadQueries()
        .addMigrations(historyProgressMigration)
        .apply {
            // Opt-in debug tracing only. Never log SQL text, arguments or identifiers.
            if (com.hippo.ehviewer.BuildConfig.DEBUG && android.util.Log.isLoggable("RoomThreads", android.util.Log.DEBUG)) {
                val tables = listOf("DOWNLOAD_LABELS", "DOWNLOAD_DIRNAME", "DOWNLOADS", "LOCAL_FAVORITES", "HISTORY", "FILTER", "QUICK_SEARCH")
                // Distinguish repeated operations so logcat doesn't collapse consecutive taps.
                val sequence = java.util.concurrent.atomic.AtomicLong()
                setQueryCallback(RoomDatabase.QueryCallback { sql, args ->
                    val table = tables.firstOrNull { sql.contains(it, true) } ?: return@QueryCallback
                    val op = sql.substringBefore(' ').uppercase()
                    if (op in listOf("SELECT", "INSERT", "UPDATE", "DELETE")) {
                        val batch = if (sql.startsWith("SELECT GID FROM HISTORY WHERE GID IN")) " finishedBatch=${args.size}" else ""
                        android.util.Log.i("RoomThreads", "${Thread.currentThread().name} $op $table$batch #${sequence.incrementAndGet()}")
                    }
                }, java.util.concurrent.Executor { it.run() })
            }
        }
        .build()
}

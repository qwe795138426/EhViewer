package com.hippo.ehviewer.widget

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper

internal suspend fun isolatedHistory(context: Context, test: suspend (HistoryQueue) -> Unit) {
    SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
        SearchDatabase.DatabaseHelper(context).use { it.onCreate(db) }
        val store = SearchDatabase(db)
        test(HistoryQueue {
            check(Looper.myLooper() != Looper.getMainLooper())
            store
        })
    }
}

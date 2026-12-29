/*
 * Copyright (C) 2015 Hippo Seven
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

package com.hippo.ehviewer.widget;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.TextUtils;


import java.util.LinkedList;
import java.util.List;

public final class SearchDatabase {
    public static final String COLUMN_QUERY = "query";
    public static final String COLUMN_DATE = "date";
    private static final String DATABASE_NAME = "search_database.db";
    private static final String TABLE_SUGGESTIONS = "suggestions";

    private static final int MAX_HISTORY = 100;
    private static SearchDatabase sInstance;
    private final SQLiteDatabase mDatabase;

    @SuppressWarnings("resource")
    private SearchDatabase(Context context) {
        this(new DatabaseHelper(context).getWritableDatabase());
    }

    SearchDatabase(SQLiteDatabase database) {
        mDatabase = database;
    }

    public static SearchDatabase getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new SearchDatabase(context.getApplicationContext());
        }
        return sInstance;
    }

    public String[] getSuggestions(String prefix, int limit) {
        List<String> queryList = new LinkedList<>();
        limit = Math.max(0, limit);

        String filter = null;
        String[] args = null;
        if (!TextUtils.isEmpty(prefix)) {
            // Search syntax often includes literal underscores, percent signs and quotes.
            String escaped = prefix.replace("!", "!!").replace("%", "!%").replace("_", "!_");
            filter = "query LIKE ? ESCAPE '!' AND query <> ?";
            args = new String[]{escaped + "%", prefix};
        }
        try (Cursor cursor = mDatabase.query(TABLE_SUGGESTIONS, new String[]{COLUMN_QUERY},
                filter, args, null, null, "date DESC, _id DESC", Integer.toString(limit))) {
            while (cursor.moveToNext()) queryList.add(cursor.getString(0));
        }
        return queryList.toArray(new String[0]);
    }

    public void addQuery(final String query) {
        if (TextUtils.isEmpty(query)) return;
        mDatabase.beginTransaction();
        try {
            deleteQuery(query);
            ContentValues values = new ContentValues();
            values.put(COLUMN_QUERY, query);
            values.put(COLUMN_DATE, System.currentTimeMillis());
            mDatabase.insertOrThrow(TABLE_SUGGESTIONS, null, values);
            mDatabase.delete(TABLE_SUGGESTIONS, "_id IN (SELECT _id FROM suggestions " +
                    "ORDER BY date DESC, _id DESC LIMIT -1 OFFSET " + MAX_HISTORY + ")", null);
            mDatabase.setTransactionSuccessful();
        } finally {
            mDatabase.endTransaction();
        }
    }

    public void deleteQuery(final String query) {
        mDatabase.delete(TABLE_SUGGESTIONS, COLUMN_QUERY + "=?", new String[]{query});
    }

    public void clearQuery() {
        mDatabase.delete(TABLE_SUGGESTIONS, null, null);
    }

    /**
     * Builds the database.  This version has extra support for using the version field
     * as a mode flags field, and configures the database columns depending on the mode bits
     * (features) requested by the extending class.
     */
    static class DatabaseHelper extends SQLiteOpenHelper {
        public DatabaseHelper(Context context) {
            super(context, DATABASE_NAME, null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE " + TABLE_SUGGESTIONS + " (" +
                    "_id INTEGER PRIMARY KEY" +
                    ", `" + COLUMN_QUERY + "` TEXT" +
                    "," + COLUMN_DATE + " LONG" +
                    ");");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            db.execSQL("DROP TABLE IF EXISTS " + TABLE_SUGGESTIONS);
            onCreate(db);
        }
    }
}

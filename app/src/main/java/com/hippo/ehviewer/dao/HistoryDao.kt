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

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

data class ReadingMark(
    val gid: Long,
    val page: Int,
    val total: Int,
)

@Dao
interface HistoryDao : BasicDao<HistoryInfo> {
    @Query("SELECT * FROM HISTORY WHERE GID = :gid")
    fun load(gid: Long): HistoryInfo?

    @Query("SELECT GID AS gid, READ_PAGE AS page, READ_TOTAL AS total FROM HISTORY WHERE GID IN (:ids)")
    fun marks(ids: List<Long>): kotlinx.coroutines.flow.Flow<List<ReadingMark>>

    @Query("SELECT GID FROM HISTORY WHERE GID IN (:ids) AND READ_TOTAL > 0 AND READ_PAGE >= READ_TOTAL")
    fun finishedIds(ids: List<Long>): kotlinx.coroutines.flow.Flow<List<Long>>

    @Query("UPDATE HISTORY SET READ_PAGE = 0, READ_TOTAL = 0 WHERE GID IN (:gids)")
    fun resetMarks(gids: List<Long>)

    // HistoryInfo stores favoriteSlot + 2: 0 = none, 1 = local, 2+ = cloud.
    @Query("""
        UPDATE HISTORY SET MODE = :slot + 2
        WHERE GID IN (:gids) AND MODE != :slot + 2 AND (:preserveCloud = 0 OR MODE < 2)
    """)
    fun setLocalFavoriteSlot(gids: List<Long>, slot: Int, preserveCloud: Boolean)

    @Query("DELETE FROM HISTORY WHERE GID = :gid")
    fun deleteByGid(gid: Long)

    @Query("SELECT * FROM HISTORY ORDER BY TIME DESC")
    override fun list(): List<HistoryInfo>

    @Query("SELECT * FROM HISTORY ORDER BY TIME DESC LIMIT :limit OFFSET :offset")
    fun list(offset: Int, limit: Int): List<HistoryInfo>

    @Query("""
        SELECT * FROM HISTORY WHERE
            (:status = 0 OR (:status = 1 AND READ_PAGE = 0)
             OR (:status = 2 AND READ_PAGE > 0 AND READ_PAGE < READ_TOTAL)
             OR (:status = 3 AND READ_TOTAL > 0 AND READ_PAGE >= READ_TOTAL))
            AND (:term = '' OR instr(lower(TITLE), lower(:term)) > 0
                OR instr(lower(TITLE_JPN), lower(:term)) > 0
                OR instr(lower(UPLOADER), lower(:term)) > 0)
        ORDER BY TIME DESC, GID DESC
    """)
    fun listLazy(status: Int, term: String): PagingSource<Int, HistoryInfo>

    @Update
    fun update(historyInfo: HistoryInfo)

    @Insert
    override fun insert(t: HistoryInfo): Long

    @Delete
    fun delete(historyInfo: HistoryInfo)

    @Delete
    fun delete(historyInfo: List<HistoryInfo>)

    @Query("DELETE FROM HISTORY")
    fun deleteAll()
}

package com.hippo.ehviewer.ui.scene

import android.net.ConnectivityManager
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.CommentSubmission
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.FavoriteMigration
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.parser.ArchiveParser
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.LocalFavoriteInfo
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationSafetyTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val tag = "OperationSafety"
    private val token = "ab12"
    private val url = "https://fixture.invalid/"

    private class Service {
        val methods = ConcurrentLinkedQueue<String>()
        val replies = ConcurrentLinkedQueue<Pair<Int, String>>()
        fun reply(body: String, code: Int = 200) { replies.add(code to body) }
        val fake = Interceptor { chain ->
            methods.add(chain.request().method)
            val (code, body) = replies.poll() ?: throw IOException("unexpected request")
            Response.Builder().request(chain.request()).code(code).message("fixture")
                .protocol(Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        }
    }

    private fun offline(block: suspend Service.() -> Unit) {
        check(ctx.packageName == "org.moedog.ehviewer.debug")
        check(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        check(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val client = EhApplication.okHttpClient
        val field = client.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
        val previous = client.interceptors
        val service = Service()
        try {
            field.set(client, listOf(service.fake))
            runBlocking { service.block() }
            assertTrue(service.replies.isEmpty())
        } finally { field.set(client, previous) }
    }

    private fun detail(id: Int, slot: Int) = """
        <script>var gid = $id; var token = "$token"; var apiuid = 7; var apikey = "ab";</script>
        <div id="gdf">${if (slot < 0) "Add to Favorites" else "<span style='background:url(/fav.png); background-position:0px -${2 + slot * 19}px'>test</span>"}</div>
    """.trimIndent()

    @Test fun verifiedMigrationPartialRetryAndDuplicates() = offline {
        val db = Room.inMemoryDatabaseBuilder(ctx, EhDatabase::class.java).build()
        try {
            val dao = db.localFavoritesDao()
            val rows = (1..3).map { i -> LocalFavoriteInfo().apply {
                gid = i.toLong(); time = 100L + i; token = this@OperationSafetyTest.token; title = "row$i"
            }.also { dao.insert(it) } }
            val moved = mutableListOf<Long>()
            suspend fun move() = FavoriteMigration.move(rows + rows, 3, dao, EhEngine::moveFavorite) { id, slot ->
                assertEquals(3, slot); moved.add(id)
            }
            fun remaining(vararg ids: Long) {
                assertEquals(ids.toList(), dao.list().map { it.gid }.sorted())
                dao.list().forEach { assertEquals(100L + it.gid, it.time); assertEquals("row${it.gid}", it.title) }
            }
            reply(detail(1, -1)); reply("rejected", 503)
            assertEquals(3, move()); remaining(1, 2, 3)
            reply(detail(1, -1)); reply("accepted"); reply(detail(1, 3))
            reply(detail(2, -1)); reply("accepted"); reply(detail(999, 3))
            assertEquals(2, move()); remaining(2, 3)
            assertEquals(listOf(1L), moved)
            Log.i(tag, "migration HTTP 503 retained [1,2,3], partial + mismatched readback left [2,3]")
            methods.clear()
            reply(detail(2, 3)); reply(detail(3, -1)); reply("accepted"); reply(detail(3, 3))
            assertEquals(0, move()); remaining()
            assertEquals(listOf("GET", "GET", "POST", "GET"), methods.toList())
            assertEquals(listOf(1L, 2L, 3L), moved)
            assertEquals(0, move()); assertEquals(4, methods.size)
            Log.i(tag, "retry skipped confirmed slot, only 1 simulated POST, duplicate selection committed once per row")
        } finally { db.close() }
    }

    @Test fun cancellationAndConcurrentReAdd() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ctx, EhDatabase::class.java).build()
        try {
            val dao = db.localFavoritesDao()
            val rows = (1L..3L).map { LocalFavoriteInfo().apply { gid = it; token = "ab"; time = it }.also(dao::insert) }
            val moved = mutableListOf<Long>()
            val failure = runCatching {
                FavoriteMigration.move(rows, 2, dao, { gid, _, _ ->
                    if (gid == 2L) throw CancellationException()
                    true
                }) { gid, _ -> moved.add(gid) }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(listOf(3L, 2L), dao.list().map { it.gid })
            assertEquals(2, FavoriteMigration.move(rows, 2, dao, { gid, _, _ ->
                if (gid == 3L) false else {
                    dao.deleteByKey(gid)
                    dao.insert(LocalFavoriteInfo().apply { this.gid = gid; token = "ab"; time = 90 })
                    true
                }
            }) { gid, _ -> moved.add(gid) })
            assertEquals(90L, dao.load(2)!!.time)
            assertEquals(listOf(1L), moved)
            Log.i(tag, "cancel after 1 left [2,3], re-added 2 and unknown 3 retained, history only updated for 1")
            Unit
        } finally { db.close() }
    }

    @Test fun scopesAndStatusChanges() {
        val rows = listOf(0, 1, 2, 3, 4, 0).mapIndexed { i, state -> DownloadInfo().apply { gid = i.toLong(); this.state = state } }
        val visible = listOf(rows[0], rows[1], rows[3], rows[4])
        fun targets(action: Int) = downloadTargets(action, rows, visible).map { it.gid }
        assertEquals(listOf(0L, 4L, 5L), targets(R.id.action_start_all))
        assertEquals(listOf(4L, 0L), targets(R.id.action_start_all_reversed))
        assertEquals(listOf(1L, 2L), targets(R.id.action_stop_all))
        assertEquals((0L..5L).toList(), targets(R.id.action_reset_reading_progress))
        rows[4].state = DownloadInfo.STATE_FINISH
        assertEquals(listOf(0L), targets(R.id.action_start_all_reversed))
        Log.i(tag, "visible [0,1,3,4], global start [0,4,5], reverse [4,0], stop [1,2], reset [0..5], finish changed reverse to [0]")
    }

    @Test fun detailRatingCommentsAndFavoriteRecovery() = offline {
        assertNull(detailLink(1, null)); assertNull(detailLink(1, " "))
        assertTrue(detailLink(1, token)!!.contains("/g/1/$token/"))
        assertFalse(GalleryDetail(apiUid = 1).hasApiCredentials())
        assertTrue(runCatching { EhEngine.rateGallery(7, null, 1, token, 4f) }.isFailure)
        assertTrue(runCatching { EhEngine.addFavorites(1, null, 1, null) }.isFailure)
        assertTrue(methods.isEmpty())
        reply(""); assertTrue(runCatching { EhEngine.getGalleryDetail(url) }.isFailure)
        reply("""{"rating_avg":8,"rating_cnt":2}"""); assertTrue(runCatching { EhEngine.rateGallery(7, "ab", 1, token, 4f) }.isFailure)
        reply("""{"rating_avg":4.5,"rating_cnt":2}"""); assertEquals(4.5f, EhEngine.rateGallery(7, "ab", 1, token, 4f).rating)
        reply("<html>login</html>"); assertTrue(runCatching { EhEngine.commentGallery(url, CommentSubmission("draft", null, null)) }.isFailure)
        reply("""<div id="cdiv"><div id="chd"></div><a name="c17"></a><div class="c1"><div class="c3">Posted on 01 January 2024, 10:00</div><div class="c4"><a>Edit</a></div><div class="c6">draft</div></div></div>""")
        assertEquals(17L, EhEngine.commentGallery(url, CommentSubmission("draft", null, null)).comments!!.single().id)
        reply(""); assertTrue(runCatching { EhEngine.addFavorites(1, token, -1, null) }.isFailure)
        reply("ok"); reply(detail(1, -1)); EhEngine.addFavorites(1, token, -1, null)
        Log.i(tag, "empty detail, missing credentials, share link, invalid rating, invalid comment, empty favorite rejected, simulated retries OK")
    }

    @Test fun torrentArchiveFailureAndRetry() = offline {
        reply(""); assertTrue(runCatching { EhEngine.getTorrentList(url, 1, token) }.isFailure)
        reply("""<form><div><table><tr><td>2024-01-01 00:00</td><td>1 MiB</td><td>1</td><td>2</td><td>3</td><td><b>User</b> abc</td></tr><tr><td><a onclick="document.location='https://fixture.invalid/file'">sample</a></td></tr></table></div></form>""")
        assertEquals("sample", EhEngine.getTorrentList(url, 1, token).single().name)
        reply("error", 403); assertTrue(runCatching { EhEngine.getArchiveList(url, 1, token) }.isFailure)
        reply("""<div id="db"><div><div><form><input value="org"><div><input value="Original"></div></form><p><strong>1 MB</strong></p><div><strong>Free!</strong></div></div></div></div><p>100 GP [x] &nbsp; 2 Credits [x]</p>""")
        assertEquals("org", EhEngine.getArchiveList(url, 1, token).archiveList.single().res)
        assertTrue(runCatching { ArchiveParser.parseArchiveUrl("<div id=continue><a href='bad'>x</a></div>") }.isFailure)
        assertEquals("https://fixture.invalid/file?a=1&start=1", ArchiveParser.parseArchiveUrl("<div id=continue><a href='https://fixture.invalid/file?a=1'>x</a></div>"))
        Log.i(tag, "torrent empty and archive 403 rejected, valid list retries parsed, archive query preserved, no system downloads")
    }
}

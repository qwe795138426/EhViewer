package com.hippo.ehviewer.ui.scene

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.SettingsActivity
import com.hippo.ehviewer.ui.fragment.FilterFragment
import com.hippo.scene.Announcer
import com.hippo.widget.ContentLayout
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomActionsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val db get() = EhApplication.ehDatabase
    private val gid = -System.nanoTime()
    private val cloud = -gid
    private val sample = BaseGalleryInfo(gid = gid, token = "abcd123456", title = "Local sample", pages = 20)
    private val requests = CopyOnWriteArrayList<String>()

    @Before fun offline() {
        check(ctx.packageName == "org.moedog.ehviewer.debug")
        check(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        check(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
    }

    // Connection-local, limited to this test's synthetic row, never persisted in the DB schema.
    private fun reject(operation: String, condition: String, block: () -> Unit) {
        val sql = db.openHelper.writableDatabase
        mark("inject $operation")
        sql.execSQL("CREATE TEMP TRIGGER reject_action BEFORE $operation WHEN $condition BEGIN SELECT RAISE(ABORT,'test'); END")
        try {
            block()
        } finally {
            sql.execSQL("DROP TRIGGER temp.reject_action")
            mark("end injection")
        }
    }

    private fun mark(text: String) { Log.i("RoomActions", text) }
    private fun ui(action: () -> Unit) {
        var error: Throwable? = null
        inst.runOnMainSync { runCatching(action).onFailure { error = it } }
        error?.let { throw it }
    }
    private fun step(action: () -> Unit) {
        ui(action)
        inst.waitForIdleSync()
        Thread.sleep(450)
        inst.waitForIdleSync()
    }
    private fun window() = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() } as ViewGroup
    private fun find(id: Int) = checkNotNull(window().findViewById<View>(id))
    private fun click(id: Int) = step { check(find(id).performClick()) }
    private fun content() = (find(R.id.content_layout) as ContentLayout).recyclerView
    private fun RecyclerView.row(index: Int) = checkNotNull(findViewHolderForAdapterPosition(index)).itemView
    private fun card(index: Int) = content().row(index).findViewById<View>(R.id.card)
    private fun local() = step {
        val list = window().descendants.filterIsInstance<ListView>().first()
        assertEquals(list.context.getString(R.string.local_favorites), list.getItemAtPosition(0))
        check(list.performItemClick(list.getChildAt(0), 0, list.getItemIdAtPosition(0)))
    }
    private fun shot(name: String) {
        val bitmap = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "room-actions-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private enum class Reply { SUCCESS, OLD, PARTIAL, UNKNOWN, HTTP_FAILURE, BLOCK }
    @Volatile private var reply = Reply.SUCCESS
    @Volatile private var addWhileRemoving = false
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val posts = CopyOnWriteArrayList<Pair<String, List<Int>>>()
    private val remote = intArrayOf(2, 2, 2)
    private var batchSize = 1
    private var duplicate = false
    private var requireCopies = true

    private fun listing(): String {
        val groups = (0..10).joinToString("") { "<div class='fp'><span>${remote.take(batchSize).count { slot -> slot == it }}</span><i></i><span>Sample $it</span></div>" }
        val indices = (0 until batchSize).filter { remote[it] >= 0 } + if (duplicate && remote[0] >= 0) listOf(0) else emptyList()
        val rows = indices.joinToString("") {
            val id = cloud + it
            val rgb = if (remote[it] == 1) "240,0,0" else "240,160,0"
            """<div><div class='glname'><a href='https://e-hentai.org/g/$id/abcd123456/'>Cloud sample $it</a></div>
               <div id='posted_$id' style='background-color:rgba($rgb,1)'>2026</div>
               <div class='glhide'><div>fixture</div><div>20 pages</div></div></div>"""
        }
        return "<div class='ido'>$groups</div>" + if (rows.isEmpty()) "<p>No hits found</p>" else "<div class='itg'>$rows</div>"
    }

    private val fake = Interceptor { chain ->
        val request = chain.request()
        requests.add(request.method)
        var code = 200
        val body = when {
            request.url.encodedPath.startsWith("/g/") -> {
                val id = request.url.pathSegments[1].toLong()
                val i = (id - cloud).toInt()
                check(request.method == "GET" && i in 0 until batchSize && request.url.pathSegments[2] == "abcd123456")
                check(request.header("Cache-Control") == "no-cache")
                val slot = remote[i]
                val unknown = posts.isNotEmpty() && reply == Reply.UNKNOWN
                mark("detail $i slot=$slot identityMatches=${!unknown}")
                """<script>var gid = ${if (unknown) id + 10 else id}; var token = "abcd123456"; var apiuid = 7; var apikey = "ab";</script>
                    <div id="gdf">${if (slot < 0) "Add to Favorites" else "<span style='background:url(/fav.png); background-position:0px -${2 + slot * 19}px'>Sample $slot</span>"}</div>"""
            }
            request.url.encodedPath == "/gallerypopups.php" -> {
                val form = request.body as FormBody
                check(request.method == "POST" && request.url.queryParameter("gid") == cloud.toString())
                check(request.url.queryParameter("t") == "abcd123456" && form.name(0) == "favcat" && form.value(0) == "favdel")
                posts.add("favdel" to listOf(0))
                mark("mock single POST reply=$reply")
                if (addWhileRemoving) EhDB.putLocalFavorites(siteRow)
                when (reply) {
                    Reply.HTTP_FAILURE -> code = 503
                    Reply.SUCCESS, Reply.UNKNOWN -> remote[0] = -1
                    else -> Unit
                }
                listing()
            }
            request.url.encodedPath != "/favorites.php" -> throw IOException("unexpected request")
            request.method == "GET" -> listing()
            else -> {
                val form = request.body as FormBody
                val action = form.value(0)
                check(form.name(0) == "ddact" && action in listOf("delete", "fav1"))
                check(form.name(form.size - 1) == "apply")
                val ids = (1 until form.size - 1).map {
                    check(form.name(it) == "modifygids[]")
                    val id = form.value(it).toLong()
                    if (requireCopies) check(EhDB.containLocalFavorites(id))
                    (id - cloud).toInt().also { index -> check(index in 0 until batchSize) }
                }
                check(ids.distinct() == ids && ids.isNotEmpty())
                posts.add(action to ids)
                mark("mock POST $action ids=$ids afterLocalCommit=$requireCopies reply=$reply")
                if (reply == Reply.BLOCK) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    mark("cancelled=${chain.call().isCanceled()}")
                }
                if (reply == Reply.HTTP_FAILURE) code = 503
                val changed = when (reply) {
                    Reply.SUCCESS, Reply.UNKNOWN -> ids
                    Reply.PARTIAL -> ids.take(1)
                    else -> emptyList()
                }
                changed.forEach { remote[it] = if (action == "delete") -1 else 1 }
                if (reply == Reply.UNKNOWN) listing().substringBefore("<p>") + "<p>No hits found</p><a href='?next=123'>Next</a>" else listing()
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(body.toResponseBody()).build()
    }

    private fun cloudRow() = BaseGalleryInfo(gid = cloud, token = "abcd123456", title = "Cloud sample 0", pages = 20, favoriteSlot = 2, favoriteName = "Sample 2")
    private var siteRow = sample

    private fun galleries(block: (MainActivity) -> Unit) {
        val ids = longArrayOf(gid, gid - 1, cloud, cloud + 1, cloud + 2)
        check(ids.none { EhDB.containLocalFavorites(it) || db.historyDao().load(it) != null })
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val keys = listOf("need_sign_in", "select_site", "recent_fav_cat", "default_favorite_2", "fav_local", "fav_cloud", Settings.KEY_LIST_MODE) +
            (0..9).flatMap { listOf("fav_cat_$it", "fav_count_$it") }
        val old = keys.associateWith { prefs.all[it] }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val listener = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && stage == Stage.PRE_ON_CREATE) {
                activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
                        if (f is GalleryListScene) f.requestPage = { _, id ->
                            activity.window.decorView.post {
                                if (f.view != null) f.onGetGalleryListSuccess(GalleryListParser.Result().apply {
                                    galleryInfoList.add(siteRow)
                                }, id)
                            }
                        }
                    }
                }, false)
            }
        }
        val client = EhApplication.okHttpClient
        val field = client.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
        val previous = client.interceptors
        try {
            field.set(client, listOf(fake))
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            if (siteRow !== sample) Settings.listMode = GalleryAdapter.TYPE_LIST
            Settings.putDefaultFavSlot(-1)
            Settings.putRecentFavCat(FavListUrlBuilder.FAV_CAT_LOCAL)
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var main: MainActivity
                scenario.onActivity { main = it }
                step {}
                block(main)
            }
        } finally {
            mark("cleanup")
            monitor.removeLifecycleCallback(listener)
            field.set(client, previous)
            release.countDown()
            ids.forEach { EhApplication.galleryDetailCache.remove(it) }
            ids.forEach(EhDB.history::delete)
            EhDB.history.drain()
            EhDB.removeLocalFavorites(ids)
            val restore = prefs.edit()
            old.forEach { (key, value) -> when (value) {
                null -> restore.remove(key)
                is Boolean -> restore.putBoolean(key, value)
                is Int -> restore.putInt(key, value)
                is String -> restore.putString(key, value)
            } }
            check(restore.commit())
        }
    }

    @Test fun detailFavorites() = galleries {
        val detail = GalleryDetail(sample)
        EhApplication.galleryDetailCache.put(gid, detail)
        EhDB.history.save(sample, 8, 20)
        step { check(card(0).performClick()) }
        fun verify(local: Boolean, slot: Int) {
            EhDB.history.drain()
            val history = checkNotNull(db.historyDao().load(gid))
            val present = EhDB.containLocalFavorites(gid)
            mark("detail local=$present cloud=${detail.isFavorited} slot=${detail.favoriteSlot} history=${history.favoriteSlot} page=${history.readPage} requests=${requests.size}")
            assertEquals(local, present)
            assertTrue(requests.isEmpty())
            assertEquals(8, history.readPage)
            assertEquals(slot, history.favoriteSlot)
            assertEquals(slot, detail.favoriteSlot)
            assertEquals(slot >= 0, detail.isFavorited)
            assertEquals(if (slot >= 0) "Cloud slot" else null, detail.favoriteName)
            ui {
                val heart = find(R.id.heart) as TextView
                assertEquals(slot != -2, heart.isShown)
                assertEquals(slot == -2, find(R.id.heart_outline).isShown)
                if (slot >= 0) assertEquals("Cloud slot", heart.text.toString())
                if (slot == -1) assertEquals(heart.context.getString(R.string.local_favorites), heart.text.toString())
            }
        }
        EhDB.history.drain()
        reject("UPDATE ON HISTORY", "OLD.GID = $gid") {
            click(R.id.heart_group)
            verify(false, -2)
        }
        mark("detail add local")
        step { repeat(2) { check(find(R.id.heart_group).performClick()) } }
        verify(true, -1)
        reject("DELETE ON LOCAL_FAVORITES", "OLD.GID = $gid") {
            click(R.id.heart_group)
            verify(true, -1)
        }
        mark("detail remove local")
        click(R.id.heart_group)
        verify(false, -2)
    }

    @Test fun removeOnlyLocalFromDual() = galleries {
        val detail = GalleryDetail(sample, isFavorited = true).apply { favoriteName = "Cloud slot"; favoriteSlot = 2 }
        EhApplication.galleryDetailCache.put(gid, detail)
        EhDB.putLocalFavorites(sample)
        EhDB.history.save(sample, 8, 20)
        step { check(card(0).performClick()) }
        fun cloud(local: Boolean) {
            EhDB.history.drain()
            val history = checkNotNull(db.historyDao().load(gid))
            assertEquals(local, EhDB.containLocalFavorites(gid))
            mark("dual local=$local cloud=${detail.isFavorited} slot=${detail.favoriteSlot} history=${history.favoriteSlot} page=${history.readPage} requests=${requests.size}")
            assertTrue(requests.isEmpty())
            assertEquals(8, history.readPage)
            assertEquals(2, history.favoriteSlot)
            assertTrue(detail.isFavorited)
            assertEquals("Cloud slot", detail.favoriteName)
            assertEquals(2, detail.favoriteSlot)
            ui {
                val heart = find(R.id.heart) as TextView
                assertTrue(heart.isShown)
                assertFalse(find(R.id.heart_outline).isShown)
                assertEquals("Cloud slot", heart.text.toString())
            }
        }
        cloud(true)
        mark("dual long press remove local")
        step { check(find(R.id.heart_group).performLongClick()) }
        shot("cloud")
        cloud(false)
        mark("cloud-only long press add local")
        step { check(find(R.id.heart_group).performLongClick()) }
        local()
        cloud(true)
    }

    @Test fun detailUsesLocalCopyAddedDuringCloudRequest() {
        siteRow = cloudRow()
        galleries {
            addWhileRemoving = true
            EhDB.history.save(siteRow, 8, 20)
            EhApplication.galleryDetailCache.put(cloud, GalleryDetail(cloudRow(), isFavorited = true))
            step { check(card(0).performClick()) }
            click(R.id.heart_group)
            verify(0, -1, true)
            ui {
                val tip = find(com.google.android.material.R.id.snackbar_text) as TextView
                assertEquals(tip.context.getString(R.string.cloud_removed_local_kept), tip.text.toString())
                val heart = find(R.id.heart) as TextView
                assertTrue(heart.isShown)
                assertEquals(heart.context.getString(R.string.local_favorites), heart.text.toString())
            }
            assertEquals(listOf("GET", "POST", "GET"), requests.toList())
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            step {
                assertEquals(-1, siteRow.favoriteSlot)
                assertNull(siteRow.favoriteName)
            }
            ui { assertTrue(content().row(0).findViewById<View>(R.id.favourited).isShown) }
            mark("detail: local added during deletion, return badge=true")
        }
    }

    @Test fun historyDual() = singleRemoval(history = true, dual = true)
    @Test fun listDual() = singleRemoval(history = false, dual = true)
    @Test fun historyCloudOnly() = singleRemoval(history = true, dual = false)
    @Test fun listCloudOnly() = singleRemoval(history = false, dual = false)
    @Test fun listAlreadyRemovedAfterUnknown() = singleRemoval(history = false, dual = true, unknown = true)
    @Test fun historySyncRetry() = singleRemoval(history = true, dual = false, syncFailure = true)

    private fun singleRemoval(history: Boolean, dual: Boolean, unknown: Boolean = false, syncFailure: Boolean = false) {
        siteRow = cloudRow()
        galleries { main ->
            val source = if (history) "history" else "list"
            val name = when {
                syncFailure -> "sync"
                unknown -> "unknown"
                else -> "$source-${if (dual) "dual" else "only"}"
            }
            mark("start $name")
            if (dual) EhDB.putLocalFavorites(siteRow)
            val time = db.localFavoritesDao().load(cloud)?.time
            EhDB.history.save(siteRow, 8, 20)
            EhDB.history.drain()
            EhApplication.galleryDetailCache.put(cloud, GalleryDetail(cloudRow(), isFavorited = true))
            if (history) step { main.startScene(Announcer(HistoryScene::class.java)) }
            fun row() = (if (history) find(R.id.recycler_view) as RecyclerView else content()).row(0)
            fun open() = step { check(row().findViewById<View>(R.id.card).performClick()) }
            fun checkState(slot: Int) {
                val detail = checkNotNull(EhApplication.galleryDetailCache[cloud])
                ui {
                    val badge = row().findViewById<View>(R.id.favourited)
                    mark("$name badge=${badge.isShown} site=${siteRow.favoriteSlot}/${siteRow.favoriteName} cache=${detail.favoriteSlot}/${detail.isFavorited}/${detail.favoriteName} requests=$requests")
                }
                shot("$name-$reply-$slot")
                verify(0, slot, dual)
                assertEquals(time, db.localFavoritesDao().load(cloud)?.time)
                ui {
                    assertEquals(slot != -2, row().findViewById<View>(R.id.favourited).isShown)
                    assertEquals(slot, siteRow.favoriteSlot)
                    assertEquals(if (slot >= 0) "Sample 2" else null, siteRow.favoriteName)
                }
                open()
                ui {
                    val heart = find(R.id.heart) as TextView
                    assertEquals(slot != -2, heart.isShown)
                    assertEquals(slot == -2, find(R.id.heart_outline).isShown)
                    if (slot != -2) assertEquals(if (slot < 0) heart.context.getString(R.string.local_favorites) else "Sample 2", heart.text.toString())
                    mark("$name reopened filled=${heart.isShown} label=${if (heart.isShown) heart.text else null}")
                }
                verify(0, slot, dual)
                shot("$name-$reply-$slot-detail")
                if (slot == 2) {
                    inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    step {}
                }
            }
            val expected = mutableListOf<String>()
            fun remove(response: Reply, message: Int, slot: Int) {
                reply = response
                step { check(row().findViewById<View>(R.id.card).performLongClick()) }
                step {
                    val list = window().descendants.filterIsInstance<ListView>().first()
                    val item = list.getChildAt(2) as TextView
                    assertEquals(item.context.getString(R.string.remove_from_favourites), item.text.toString())
                    check(list.performItemClick(item, 2, list.getItemIdAtPosition(2)))
                }
                ui {
                    val tip = find(com.google.android.material.R.id.snackbar_text) as TextView
                    mark("$name feedback=${tip.text}")
                    assertEquals(tip.context.getString(message), tip.text.toString())
                }
                expected.add("GET")
                if (slot == 2 || !(unknown || syncFailure)) {
                    expected.add("POST")
                    if (response != Reply.HTTP_FAILURE) expected.add("GET")
                }
                checkState(slot)
                assertEquals(expected, requests.toList())
            }
            when {
                syncFailure -> reject("UPDATE ON HISTORY", "OLD.GID = $cloud AND NEW.MODE != OLD.MODE") {
                    remove(Reply.SUCCESS, R.string.cloud_batch_sync_error, 2)
                }
                unknown -> remove(Reply.UNKNOWN, R.string.cloud_remove_unconfirmed, 2)
                else -> {
                    remove(Reply.HTTP_FAILURE, R.string.cloud_remove_unconfirmed, 2)
                    remove(Reply.OLD, R.string.remove_from_favorite_failure, 2)
                }
            }
            if (dual) remove(Reply.SUCCESS, R.string.cloud_removed_local_kept, -1)
            else remove(Reply.SUCCESS, R.string.remove_from_favorite_success, -2)
            assertEquals(if (unknown || syncFailure) 1 else 3, posts.size)
        }
    }

    private fun openCloud(main: MainActivity, size: Int = 1) {
        batchSize = size
        for (i in 0 until size) {
            val row = BaseGalleryInfo(gid = cloud + i, token = "abcd123456", title = "Cloud sample $i", favoriteSlot = 2, favoriteName = "Sample 2")
            EhDB.history.save(row, 8 + i, 20)
            EhApplication.galleryDetailCache.put(row.gid, GalleryDetail(row, isFavorited = true))
        }
        step { main.startScene(Announcer(FavoritesScene::class.java)) }
        collection(main, 1)
    }

    private fun collection(main: MainActivity, index: Int) {
        step { main.openDrawer(Gravity.END) }
        step { check((find(R.id.recycler_view_drawer) as RecyclerView).row(index).performClick()) }
    }

    private fun submit(move: Int? = null) {
        step { check(card(0).performLongClick()) }
        click(R.id.bulk_all)
        click(if (move == null) R.id.bulk_remove else R.id.bulk_move)
        if (move == null) click(android.R.id.button1) else step {
            val list = window().descendants.filterIsInstance<ListView>().first()
            check(list.performItemClick(list.getChildAt(move), move, list.getItemIdAtPosition(move)))
        }
    }

    private fun verify(i: Int, slot: Int, local: Boolean) {
        EhDB.history.drain()
        val id = cloud + i
        val saved = checkNotNull(db.historyDao().load(id))
        val detail = checkNotNull(EhApplication.galleryDetailCache[id])
        mark("row $i local=${EhDB.containLocalFavorites(id)} history=${saved.favoriteSlot} page=${saved.readPage}/${saved.readTotal} detail=${detail.favoriteSlot} name=${detail.favoriteName}")
        assertEquals(local, EhDB.containLocalFavorites(id))
        assertEquals(slot, saved.favoriteSlot)
        assertEquals(8 + i, saved.readPage)
        assertEquals(20, saved.readTotal)
        assertEquals(slot, detail.favoriteSlot)
        assertEquals(slot >= 0, detail.isFavorited)
        assertEquals(if (slot >= 0) "Sample $slot" else null, detail.favoriteName)
    }

    private fun feedback(done: Int, failed: Int = 0, unknown: Int = 0, copied: Boolean = false) {
        // Room commits and snackbar transitions can both outlive the click animation.
        val deadline = android.os.SystemClock.uptimeMillis() + 3500
        var actual: String? = null
        var expected: String? = null
        do {
            ui {
                val tip = window().findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                val c = tip?.context ?: window().context
                val message = if (failed + unknown == 0) c.getString(R.string.cloud_batch_done, done)
                    else c.getString(R.string.cloud_batch_incomplete, done, failed, unknown)
                expected = if (copied) c.getString(R.string.cloud_batch_copied, message) else message
                actual = tip?.takeIf { it.isShown }?.text?.toString()
            }
            if (actual == expected) break
            Thread.sleep(40)
        } while (android.os.SystemClock.uptimeMillis() < deadline)
        mark("feedback=$actual")
        assertEquals(expected, actual)
    }

    private fun visible(vararg expected: Int) = ui {
        val adapter = content().adapter as GalleryAdapter
        assertEquals(expected.toList(), List(adapter.itemCount) { (adapter.getDataAt(it)!!.gid - cloud).toInt() })
    }

    @Test fun oldCloudListDoesNotConfirmDelete() = galleries { main ->
        requireCopies = false
        reply = Reply.OLD
        openCloud(main)
        submit()
        feedback(0, 1)
        visible(0)
        assertEquals(listOf("delete" to listOf(0)), posts.toList())
        verify(0, 2, false)
        shot("unchanged")
    }

    private fun withSiteRow(block: (MainActivity) -> Unit) {
        siteRow = cloudRow()
        galleries(block)
    }

    @Test fun partialDeleteRetainsDualAndRetriesOnlyRemaining() = withSiteRow { main ->
        requireCopies = false
        duplicate = true
        reply = Reply.PARTIAL
        EhDB.putLocalFavorites(BaseGalleryInfo(gid = cloud, token = "abcd123456", title = "Existing"))
        openCloud(main, 2)
        visible(0, 1, 0)
        submit()
        feedback(1, 1)
        visible(1)
        verify(0, -1, true)
        verify(1, 2, false)
        shot("partial-delete")
        assertEquals(-1, siteRow.favoriteSlot)
        assertNull(siteRow.favoriteName)
        reply = Reply.SUCCESS
        submit()
        feedback(1)
        visible()
        assertEquals(listOf("delete" to listOf(0, 1), "delete" to listOf(1)), posts.toList())
        verify(1, -2, false)
        collection(main, 0)
        visible(0)
        step { check(card(0).performClick()) }
        ui {
            val heart = find(R.id.heart) as TextView
            assertTrue(heart.isShown)
            assertEquals(heart.context.getString(R.string.local_favorites), heart.text.toString())
        }
        verify(0, -1, true)
        shot("dual-local")
    }

    @Test fun moveRequiresTargetAndSkipsAlreadyMoved() = withSiteRow { main ->
        requireCopies = false
        reply = Reply.PARTIAL
        openCloud(main, 2)
        submit(2)
        feedback(1, 1)
        visible(0, 1)
        verify(0, 1, false)
        assertEquals(1, siteRow.favoriteSlot)
        assertEquals("Sample 1", siteRow.favoriteName)
        verify(1, 2, false)
        reply = Reply.SUCCESS
        submit(2)
        feedback(2)
        assertEquals(listOf("fav1" to listOf(0, 1), "fav1" to listOf(1)), posts.toList())
        verify(1, 1, false)
        collection(main, 0)
        collection(main, 1)
        visible(0, 1)
        step { check(card(1).performClick()) }
        ui {
            val heart = find(R.id.heart) as TextView
            assertTrue(heart.isShown)
            assertEquals("Sample 1", heart.text.toString())
        }
        shot("moved")
        verify(1, 1, false)
    }

    @Test fun absentFromPageAndWrongIdentityNeedRecheck() = galleries { main ->
        reply = Reply.UNKNOWN
        openCloud(main)
        submit(0)
        feedback(0, unknown = 1, copied = true)
        visible(0)
        verify(0, 2, true)
        shot("unknown")
        reply = Reply.SUCCESS
        submit(0)
        feedback(1, copied = true)
        assertEquals(listOf("delete" to listOf(0)), posts.toList())
        visible()
        verify(0, -1, true)
        collection(main, 0)
        visible(0)
    }

    @Test fun localReopenAfterFailedCloudDeletePreservesCloudSlot() = galleries { main ->
        reply = Reply.OLD
        openCloud(main)
        submit(0)
        feedback(0, failed = 1, copied = true)
        collection(main, 0)
        visible(0)
        step { check(card(0).performClick()) }
        ui {
            val heart = find(R.id.heart) as TextView
            assertTrue(heart.isShown)
            assertEquals("Sample 2", heart.text.toString())
        }
        verify(0, 2, true)
    }

    @Test fun historyFailureAfterRemoteSuccessRechecksWithoutPosting() = galleries { main ->
        requireCopies = false
        openCloud(main)
        reject("UPDATE ON HISTORY", "OLD.GID = $cloud") {
            submit()
            ui {
                val tip = find(com.google.android.material.R.id.snackbar_text) as TextView
                assertEquals(tip.context.getString(R.string.cloud_batch_sync_error), tip.text.toString())
                mark("history failure feedback=${tip.text}")
            }
            visible(0)
            verify(0, 2, false)
        }
        submit()
        feedback(1)
        assertEquals(listOf("delete" to listOf(0)), posts.toList())
        visible()
        verify(0, -2, false)
    }

    @Test fun cloudCopySurvivesFailureAndCancellation() = galleries { main ->
        reply = Reply.HTTP_FAILURE
        openCloud(main, 2)
        submit(0)
        feedback(0, unknown = 2, copied = true)
        val time = db.localFavoritesDao().load(cloud)!!.time
        verify(0, 2, true)
        verify(1, 2, true)
        reply = Reply.BLOCK
        submit(0)
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        collection(main, 0)
        release.countDown()
        step {}
        verify(0, 2, true)
        verify(1, 2, true)
        collection(main, 1)
        reply = Reply.PARTIAL
        submit(0)
        feedback(1, 1, copied = true)
        visible(1)
        verify(0, -1, true)
        verify(1, 2, true)
        reply = Reply.SUCCESS
        submit(0)
        feedback(1, copied = true)
        verify(1, -1, true)
        assertEquals(time, db.localFavoritesDao().load(cloud)!!.time)
        assertEquals(List(3) { "delete" to listOf(0, 1) } + ("delete" to listOf(1)), posts.toList())
    }

    @Test fun batchAndCloudMove() = galleries { main ->
        val other = BaseGalleryInfo(gid = gid - 1, title = "Batch sample")
        EhDB.putLocalFavorites(listOf(sample, other))
        step { main.startScene(Announcer(FavoritesScene::class.java)) }
        fun shown() = (content().adapter as GalleryAdapter).run { List(itemCount) { getDataAt(it)!!.gid } }
        fun collection(position: Int) {
            step { main.openDrawer(Gravity.END) }
            step { check((find(R.id.recycler_view_drawer) as RecyclerView).row(position).performClick()) }
        }
        fun selectBoth() {
            step {
                assertEquals(setOf(gid, other.gid), shown().take(2).toSet())
                check(card(0).performLongClick())
            }
            step { check(card(1).performClick()) }
            click(R.id.bulk_remove)
        }
        selectBoth()
        reject("DELETE ON LOCAL_FAVORITES", "OLD.GID IN ($gid, ${other.gid}) AND " +
            "(SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE GID IN ($gid, ${other.gid})) = 1") {
            click(android.R.id.button1)
            assertTrue(EhDB.containLocalFavorites(gid) && EhDB.containLocalFavorites(other.gid))
            mark("second delete rejected, both rows retained")
        }
        selectBoth()
        mark("confirm batch delete")
        click(android.R.id.button1)
        ui { assertFalse(shown().any { it == gid || it == other.gid }) }
        assertFalse(EhDB.containLocalFavorites(gid) || EhDB.containLocalFavorites(other.gid))
        mark("batch removed two, opening mock cloud")
        collection(1)
        fun selectCloud() {
            step {
                assertEquals(listOf(cloud), shown())
                check(card(0).performLongClick())
            }
            click(R.id.bulk_move)
        }
        selectCloud()
        reject("INSERT ON LOCAL_FAVORITES", "NEW.GID = $cloud") {
            local()
            assertFalse(EhDB.containLocalFavorites(cloud))
            assertEquals(listOf("GET"), requests.toList())
            mark("copy rejected, no cloud delete")
        }
        selectCloud()
        mark("confirm cloud to local")
        local()
        assertEquals(listOf("GET", "GET", "POST", "GET"), requests.toList())
        assertTrue(EhDB.containLocalFavorites(cloud))
        collection(0)
        ui { assertEquals(1, shown().count { it == cloud }) }
        mark("reopened list, one copy")
    }

    @Test fun filterActions() {
        val text = "room-rule-$gid"
        val dao = db.filterDao()
        fun rule() = dao.load(text, 0)
        check(rule() == null)
        try {
            mark("open filter")
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                fun open() {
                    scenario.onActivity { it.supportFragmentManager.beginTransaction().replace(R.id.fragment, FilterFragment()).commitNow() }
                    step {}
                }
                fun row() = (find(R.id.recycler_view) as RecyclerView).row(1)
                fun verify(enabled: Boolean) {
                    assertEquals(enabled, rule()?.enable)
                    ui {
                        val box = row().findViewById<CheckBox>(R.id.checkbox)
                        assertEquals(text, box.text.toString())
                        assertEquals(enabled, box.isChecked)
                    }
                    mark("filter persisted enabled=$enabled matches UI")
                }
                open()
                click(R.id.fab)
                ui { window().descendants.filterIsInstance<EditText>().first().setText(text) }
                reject("INSERT ON FILTER", "NEW.TEXT = '$text'") {
                    click(android.R.id.button1)
                    assertNull(rule())
                    ui {
                        assertEquals(text, window().descendants.filterIsInstance<EditText>().first().text.toString())
                        assertTrue(find(android.R.id.button1).isEnabled)
                    }
                    shot("filter-retry")
                }
                mark("confirm filter add")
                click(android.R.id.button1)
                verify(true)
                reject("UPDATE ON FILTER", "OLD.TEXT = '$text'") {
                    step { check(row().performClick()) }
                    open()
                    verify(true)
                }
                mark("rapid toggles x3")
                step { repeat(3) { check(row().performClick()) } }
                open()
                verify(false)
                shot("filter")
                reject("DELETE ON FILTER", "OLD.TEXT = '$text'") {
                    step { check(row().findViewById<View>(R.id.delete).performClick()) }
                    click(android.R.id.button1)
                    open()
                    verify(false)
                }
                step { check(row().findViewById<View>(R.id.delete).performClick()) }
                mark("confirm filter delete")
                click(android.R.id.button1)
                open()
                assertNull(rule())
                ui { assertTrue(window().descendants.filterIsInstance<CheckBox>().none { it.text == text }) }
                mark("filter deleted after reopen")
            }
        } finally { rule()?.let(dao::delete) }
    }
}

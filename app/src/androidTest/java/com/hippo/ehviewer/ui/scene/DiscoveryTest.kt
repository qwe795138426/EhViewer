package com.hippo.ehviewer.ui.scene

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ListView
import com.hippo.ehviewer.widget.ReaderOption
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import com.hippo.ehviewer.setTestLocales
import com.hippo.ehviewer.testLocales
import androidx.core.os.LocaleListCompat
import androidx.core.view.children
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
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.data.GalleryComment
import com.hippo.ehviewer.client.data.GalleryCommentList
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.LocalFavoriteInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.scene.Announcer
import com.hippo.widget.ContentLayout
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoveryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val first = -System.nanoTime()
    private val group = "书架 ${-first % 100000}"
    private val rows = List(60) { i ->
        BaseGalleryInfo(gid = first - i, token = "offline", title = "海边列车 $i", category = EhUtils.MANGA,
            uploader = "Cloud A", thumbWidth = 600, thumbHeight = 960)
    }.apply {
        get(12).simpleTags = arrayOf("artist: ", "artist: 蓝 海 ", "artist:other")
        get(13).simpleTags = arrayOf("group:蓝海", "artist: ")
        get(14).apply { uploader = "(Disowned)"; title = "[蓝海] 新书" }
        get(0).titleJpn = "青空%_"
        get(2).uploader = "Sunny"
        get(3).title = "山间列车"
    }
    private val downloads = listOf(0, 1, 2, 3, 12).map { i ->
        DownloadInfo(rows[i]).apply {
            time = System.currentTimeMillis() + i
            label = if (i == 12) null else group
            state = if (i == 1) DownloadInfo.STATE_FAILED else DownloadInfo.STATE_FINISH
        }
    }
    private val requests = mutableListOf<String>()
    private val http = CopyOnWriteArrayList<String>()
    private lateinit var main: MainActivity
    private lateinit var prefix: String
    private val listener = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && stage == Stage.PRE_ON_CREATE) {
            activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
                    if (f is GalleryListScene) f.requestPage = { url, id ->
                        requests.add(url)
                        activity.window.decorView.post {
                            if (f.view != null) f.onGetGalleryListSuccess(GalleryListParser.Result().apply {
                                galleryInfoList.addAll(rows)
                            }, id)
                        }
                    }
                }
            }, false)
        }
    }

    @Test fun chineseDark() = exercise("zh-CN", true)
    @Test fun englishLight() = exercise("en", false)
    @Test fun chineseLight() = exercise("zh-CN", false)
    @Test fun englishDark() = exercise("en", true)

    private fun exercise(lang: String, dark: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        prefix = "$lang-${if (dark) "dark" else "light"}"
        val oldMode = AppCompatDelegate.getDefaultNightMode()
        val locales = ctx.testLocales()
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val saved = listOf(Settings.KEY_THEME, Settings.KEY_LIST_MODE, Settings.KEY_THUMB_SHOW_TITLE,
            "need_sign_in", "select_site", "recent_fav_cat", "recent_download_label", "default_sorting_method", "fav_local")
            .associateWith { prefs.all[it] }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val client = EhApplication.okHttpClient
        val interceptors = client.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
        val original = client.interceptors
        val mode = if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        check(!DownloadManager.containLabel(group))
        val previous = EhDB.allLocalFavorites.map { it.gid }
        check(downloads.none { it.gid in previous || DownloadManager.getDownloadInfo(it.gid) != null })
        try {
            // Intercept before DNS, including the one explicit switch to the cloud collection.
            interceptors.set(client, listOf(Interceptor { chain ->
                val req = chain.request()
                if (req.method == "GET" && req.url.encodedPath.startsWith("/g/")) {
                    migrationChecks++
                    throw IOException("offline migration")
                }
                http.add("${req.method} ${req.url.encodedPath} ${req.url.queryParameterNames}")
                throw IOException("offline fixture")
            }))
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            Settings.putTheme(mode)
            Settings.listMode = if (dark) GalleryAdapter.TYPE_GRID else GalleryAdapter.TYPE_LIST
            prefs.edit().putBoolean(Settings.KEY_THUMB_SHOW_TITLE, true).apply()
            Settings.putRecentFavCat(FavListUrlBuilder.FAV_CAT_LOCAL)
            Settings.putRecentDownloadLabel(null)
            Settings.putDefaultSortingMethod(1)
            inst.runOnMainSync {
                ctx.setTestLocales(LocaleListCompat.forLanguageTags(lang))
                AppCompatDelegate.setDefaultNightMode(mode)
                DownloadManager.addLabel(group)
                DownloadManager.addDownload(downloads)
            }
            EhDB.putLocalFavorites(downloads.take(4).map { LocalFavoriteInfo(it).apply { time = it.time } })
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { main = it }
                settle()
                ui {
                    val config = main.resources.configuration
                    assertEquals(dark, config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
                    assertEquals(lang.substringBefore('-'), config.locales[0].language)
                }
                discovery()
                favorites()
                manage(scenario)
                assertEquals(listOf("GET /favorites.php [favcat]"), http.toList())
                log("HTTP intercepted before DNS: one cloud collection GET, $migrationChecks migration checks, no writes")
                if (prefix == "zh-CN-dark") {
                    commentRetry { fake -> interceptors.set(client, listOf(fake)) }
                }
            }
        } finally {
            monitor.removeLifecycleCallback(listener)
            interceptors.set(client, original)
            EhDB.removeLocalFavorites(downloads.take(4).map { it.gid }.toLongArray())
            inst.runOnMainSync {
                downloads.forEach { DownloadManager.deleteDownload(it.gid) }
                DownloadManager.deleteLabel(group)
                if (DownloadManager.containLabel("$group-alt")) DownloadManager.deleteLabel("$group-alt")
                if (DownloadManager.containLabel("$group-alt-new")) DownloadManager.deleteLabel("$group-alt-new")
                ctx.setTestLocales(locales)
                AppCompatDelegate.setDefaultNightMode(oldMode)
            }
            EhDB.awaitDownloadWrites()
            val restore = prefs.edit()
            saved.forEach { (key, value) ->
                when (value) {
                    null -> restore.remove(key)
                    is Boolean -> restore.putBoolean(key, value)
                    is String -> restore.putString(key, value)
                    is Int -> restore.putInt(key, value)
                }
            }
            restore.apply()
            assertEquals(previous, EhDB.allLocalFavorites.map { it.gid })
        }
    }

    private fun log(message: String) = Log.i("Discovery", "$prefix $message")
    private fun settle() { inst.waitForIdleSync(); Thread.sleep(430); inst.waitForIdleSync() }
    private fun ui(block: () -> Unit) { inst.runOnMainSync(block) }
    private fun step(block: () -> Unit) { ui(block); settle() }
    private fun back() { inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); settle() }
    private fun window() = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() } as ViewGroup
    private fun <T : View> find(id: Int): T = checkNotNull(window().findViewById(id)) { main.resources.getResourceEntryName(id) }
    private fun click(id: Int) = step { check(find<View>(id).performClick()) }
    private fun content() = find<ContentLayout>(R.id.content_layout).recyclerView
    private fun RecyclerView.row(index: Int) = checkNotNull(findViewHolderForAdapterPosition(index)) { "missing row $index" }.itemView
    private fun galleryIds() = (content().adapter as GalleryAdapter).run { List(itemCount) { getDataAt(it)!!.gid } }
    private fun ids(vararg indices: Int) = indices.map { rows[it].gid }
    private fun target(view: View) {
        val min = (48 * view.resources.displayMetrics.density).toInt()
        check(view.isShown && view.height >= min && view.width >= min) { "${view.width} x ${view.height} expected >= $min" }
    }
    private fun shot(name: String) {
        val bitmap = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "discovery-$prefix-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun choose(text: String) = step {
        val list = window().descendants.filterIsInstance<ListView>().first()
        val index = (0 until list.count).first { list.getItemAtPosition(it).toString() == text }
        val child = list.getChildAt(index - list.firstVisiblePosition)
        target(child)
        check(list.performItemClick(child, index, list.getItemIdAtPosition(index)))
    }

    private fun discovery() {
        fun anchor(): Pair<Long, Int> {
            val rv = content()
            val row = rv.children.first { it.bottom > 0 }
            return galleryIds()[rv.getChildAdapterPosition(row)] to row.top
        }
        step { content().scrollToPosition(12) }
        step { content().scrollBy(0, content().row(12).top - content().height / 4) }
        var saved = 0L to 0
        ui { saved = anchor(); assertTrue(saved.first != first); requests.clear() }
        fun menu(index: Int, vararg extra: String) {
            step { check(content().row(index).findViewById<View>(R.id.card).performLongClick()) }
            ui {
                val list = window().descendants.filterIsInstance<ListView>().first()
                val expected = mutableListOf(R.string.read, if (index == 12) R.string.delete_downloads else R.string.download,
                    R.string.add_to_favourites)
                if (index == 12) expected.add(R.string.download_move_dialog_title)
                assertEquals(expected.map { main.getString(it) } + extra, List(list.count) { list.getItemAtPosition(it) })
                list.children.forEach(::target)
                assertTrue(window().descendants.filterIsInstance<TextView>().any { it.text == rows[index].title && it.isShown })
            }
        }
        val artist = main.getString(R.string.search_card_artist, "蓝 海")
        val uploader = main.getString(R.string.search_card_uploader, "Cloud A")
        menu(12, artist, uploader)
        shot("artist")
        assertTrue(requests.isEmpty())
        choose(artist)
        assertEquals(ListUrlBuilder(mode = ListUrlBuilder.MODE_TAG, mKeyword = "artist:蓝 海").build(), requests.single())
        back()
        ui { assertEquals(saved, anchor()); assertEquals(1, requests.size) }
        menu(13, uploader)
        shot("uploader")
        choose(uploader)
        assertEquals(ListUrlBuilder(mode = ListUrlBuilder.MODE_UPLOADER, mKeyword = "Cloud A").build(), requests.last())
        back()
        ui { assertEquals(saved, anchor()); assertEquals(2, requests.size) }
        step { content().scrollToPosition(14) }
        menu(14)
        shot("no-credit")
        back()
        assertTrue(http.isEmpty())
        log("menus=artist+uploader/uploader/none old actions OK; list requests=2 original anchor=$saved both returns exact")
    }

    private fun collection(position: Int) {
        step { main.openDrawer(Gravity.END) }
        step { check(find<RecyclerView>(R.id.recycler_view_drawer).row(position).performClick()) }
    }
    private fun selectionBar(downloads: Boolean) = ui {
        val list = if (downloads) find<EasyRecyclerView>(R.id.recycler_view) else content()
        val count = find<TextView>(R.id.bulk_count)
        assertEquals(main.getString(R.string.bulk_selected, list.checkedItemCount), count.text.toString())
        val buttons = if (downloads) listOf(R.id.bulk_start, R.id.bulk_pause, R.id.bulk_pin)
            else listOf(R.id.bulk_download)
        for (id in buttons + listOf(R.id.bulk_cancel, R.id.bulk_all, R.id.bulk_move, R.id.bulk_remove)) {
            val button = find<View>(id)
            check(button.isShown && button.isEnabled && button.isClickable && button.isFocusable)
            target(button)
        }
        val box = android.graphics.Rect()
        val dock = android.graphics.Rect()
        check(list.getGlobalVisibleRect(box) && count.getGlobalVisibleRect(dock) && box.bottom <= dock.top) {
            "List overlaps selected count: list=$box count=$dock"
        }
        val bar = find<View>(R.id.bulk_bar)
        val bounds = android.graphics.Rect()
        check(bar.getGlobalVisibleRect(bounds) && box.bottom <= bounds.top)
        check(bar.translationY == 0f)
    }
    @Volatile private var migrationChecks = 0

    private fun favorites() {
        step { main.startScene(Announcer(FavoritesScene::class.java)) }
        fun search(term: String, vararg results: Int) {
            click(R.id.search_title)
            ui {
                val input = find<EditText>(R.id.search_edit_text)
                assertEquals(main.getString(R.string.history_search_hint), input.hint.toString())
                input.setText(term)
            }
            click(R.id.search_action)
            ui { assertEquals(ids(*results), galleryIds()); target(find(R.id.search_action)) }
        }
        click(R.id.tools_toggle)
        ui {
            target(find(R.id.tool_drawer))
            target(find(R.id.tool_refresh))
            assertFalse(find<View>(R.id.tool_date).isShown)
            assertFalse(find<View>(R.id.tool_last).isShown)
        }
        shot("favorites-tools")
        click(R.id.tools_scrim)
        search("%_", 0)
        search("海边列车 1", 1)
        search("not-a-match")
        shot("favorites-empty")
        click(R.id.search_action)
        ui {
            assertEquals(ids(3, 2, 1, 0), galleryIds().filter { it in ids(0, 1, 2, 3) })
            assertEquals(main.getString(R.string.local_favorites), find<TextView>(R.id.search_title).text)
        }
        search(" cLoUd A ", 3, 1, 0)
        shot("favorites")
        step { check(content().row(0).findViewById<View>(R.id.card).performLongClick()) }
        click(R.id.bulk_all)
        ui { assertEquals(3, content().checkedItemCount) }
        selectionBar(false)
        click(R.id.bulk_cancel)
        ui {
            assertFalse(find<View>(R.id.bulk_bar).isShown)
            assertEquals(0, content().checkedItemCount)
            assertEquals(ids(3, 1, 0), galleryIds())
        }
        step { check(content().row(0).findViewById<View>(R.id.card).performLongClick()) }
        step { check(content().row(1).findViewById<View>(R.id.card).performClick()) }
        click(R.id.search_action)
        ui { assertEquals(2, content().checkedItemCount); assertEquals(ids(3, 1, 0), galleryIds()) }
        selectionBar(false)
        shot("favorites-selected")
        click(R.id.bulk_remove)
        ui {
            val scene = main.supportFragmentManager.fragments.filterIsInstance<FavoritesScene>().single()
            val targets = FavoritesScene::class.java.getDeclaredField("mModifyGiList").apply { isAccessible = true }.get(scene) as List<*>
            assertEquals(ids(3, 1), targets.map { (it as GalleryInfo).gid })
        }
        back()
        back()
        assertTrue(http.isEmpty())
        if (prefix == "zh-CN-dark") {
            step { check(content().row(0).findViewById<View>(R.id.card).performLongClick()) }
            click(R.id.bulk_move)
            choose(Settings.favCat[0])
            settle()
            assertEquals(1, migrationChecks)
            assertTrue(EhDB.containLocalFavorites(rows[3].gid))
            ui { assertEquals(ids(3, 1, 0), galleryIds()) }
            shot("migration-failure")
            log("migration via menu: interrupted preflight, original selection retained, no POST")
        }
        collection(1)
        collection(0)
        ui { assertEquals(ids(3, 2, 1, 0), galleryIds().filter { it in ids(0, 1, 2, 3) }) }
        log("favorites title / Japanese literal %_ / empty / clear / uploader OK; delete targets=[3,1], cancelled; cloud and back OK")
    }

    private fun commentRetry(install: (Interceptor) -> Unit) {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        install(Interceptor { chain ->
            val req = chain.request()
            if (req.method != "POST") throw IOException("offline")
            val response = if (attempts.incrementAndGet() == 1) "" else
                """<div id="cdiv"><div id="chd"></div><a name="c17"></a><div class="c1"><div class="c3">Posted on 01 January 2024, 10:00</div><div class="c4"><a>Edit</a></div><div class="c6">draft</div></div></div>"""
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("offline").body(response.toResponseBody()).build()
        })
        val detail = GalleryDetail(BaseGalleryInfo(gid = 1, token = "ab12"), comments =
            GalleryCommentList(arrayOf(GalleryComment(id = 5, comment = "original")), false))
        step {
            main.startScene(Announcer(GalleryCommentsScene::class.java).setArgs(android.os.Bundle().apply {
                putParcelable(GalleryCommentsScene.KEY_GALLERY_DETAIL, detail)
            }))
        }
        click(R.id.fab)
        settle()
        step {
            find<EditText>(R.id.edit_text).setText("draft")
            check(find<View>(R.id.send).performClick())
            check(!find<View>(R.id.send).isEnabled)
        }
        ui {
            assertEquals(1, attempts.get())
            assertEquals("draft", find<EditText>(R.id.edit_text).text.toString())
            check(find<View>(R.id.send).isEnabled && find<View>(R.id.edit_panel).isShown)
            assertEquals(5L, detail.comments!!.comments!!.single().id)
        }
        shot("draft-retained")
        click(R.id.send)
        settle()
        ui {
            assertEquals(2, attempts.get())
            assertEquals("", find<EditText>(R.id.edit_text).text.toString())
            assertEquals(17L, detail.comments!!.comments!!.single().id)
            check(!find<View>(R.id.edit_panel).isShown)
        }
        shot("draft-retried")
        log("offline comment: empty reply preserved draft and row 5, retry installed 17 and cleared draft")
    }

    private fun manage(scenario: ActivityScenario<MainActivity>) {
        step { main.startScene(Announcer(DownloadsScene::class.java)) }
        fun list() = find<EasyRecyclerView>(R.id.recycler_view)
        fun visible(vararg expected: Int) = ui {
            val adapter = list().adapter!!
            assertEquals(ids(*expected), List(adapter.itemCount) { adapter.getItemId(it) })
        }
        collection(DownloadManager.labelList.indexOfFirst { it.label == group } + 2)
        visible(0, 1, 2, 3)
        click(R.id.action_filter)
        ui {
            target(find(R.id.download_status)); target(find(R.id.download_query))
            find<EditText>(R.id.download_query).setText("青空")
        }
        click(android.R.id.button1)
        visible(0)
        click(R.id.filter_summary)
        ui { find<EditText>(R.id.download_query).setText("Cloud A") }
        click(R.id.download_status)
        choose(main.getString(R.string.download_state_finish))
        shot("filter")
        click(android.R.id.button1)
        visible(0, 3)
        shot("downloads")
        if (prefix == "zh-CN-dark") {
            val items = listOf(
                Triple(R.id.action_start_all, R.string.download_global_start, 1),
                Triple(R.id.action_stop_all, R.string.download_global_stop, 0),
                Triple(R.id.action_reset_reading_progress, R.string.download_global_reset, 5),
                Triple(R.id.action_start_all_reversed, R.string.download_reverse_results, 0),
            )
            for ((action, message, count) in items) {
                step {
                    val scene = main.supportFragmentManager.fragments.filterIsInstance<DownloadsScene>().single()
                    val menu = find<androidx.appcompat.widget.Toolbar>(R.id.toolbar).menu
                    check(scene.onMenuItemClick(menu.findItem(action)))
                }
                ui {
                    assertEquals(main.getString(message, count), find<TextView>(android.R.id.message).text.toString())
                    assertEquals(count > 0, find<View>(android.R.id.button1).isEnabled)
                }
                shot("scope-$count-$action")
                click(android.R.id.button2)
                visible(0, 3)
                assertEquals(DownloadInfo.STATE_FAILED, downloads[1].state)
            }
            ui {
                val finished = com.hippo.yorozuya.collect.LongList().apply { add(downloads[0].gid) }
                DownloadManager.startRangeDownload(finished, skipFinished = true)
                assertEquals(DownloadInfo.STATE_FINISH, downloads[0].state)
            }
            log("scope: visible [0,3], global start 1 outside filter, stop 0, reset 5, reverse 0, all cancelled")
        }
        click(R.id.filter_summary)
        ui {
            assertEquals("Cloud A", find<EditText>(R.id.download_query).text.toString())
            assertEquals(DownloadInfo.STATE_FINISH + 1, find<ReaderOption>(R.id.download_status).selection)
            find<EditText>(R.id.download_query).setText("discard")
        }
        click(android.R.id.button2)
        visible(0, 3)
        click(R.id.filter_summary)
        ui { find<EditText>(R.id.download_query).setText("列车 1") }
        click(android.R.id.button1)
        visible()
        shot("downloads-empty")
        click(R.id.clear_filters)
        visible(0, 1, 2, 3)
        click(R.id.action_filter)
        ui { find<EditText>(R.id.download_query).setText("cloud a") }
        click(R.id.download_status)
        choose(main.getString(R.string.download_state_finish))
        click(android.R.id.button1)
        collection(1)
        visible(12)
        collection(DownloadManager.labelList.indexOfFirst { it.label == group } + 2)
        visible(0, 3)
        step { check(list().row(0).performLongClick()) }
        step { check(list().row(1).performClick()) }
        fun update(index: Int, state: Int) = ui {
            val scene = main.supportFragmentManager.fragments.filterIsInstance<DownloadsScene>().single()
            downloads[index].state = state
            scene.onUpdate(downloads[index], DownloadManager.getLabelDownloadInfoList(group)!!)
        }
        if (prefix == "zh-CN-dark") {
            for (id in listOf(R.id.thumb, R.id.start, R.id.stop)) {
                ui {
                    val button = list().row(0).findViewById<View>(id)
                    check(button.performClick())
                    assertEquals(1, list().checkedItemCount)
                    check(button.performClick())
                    assertEquals(2, list().checkedItemCount)
                }
            }
            click(R.id.bulk_remove)
            back()
            assertTrue(downloads.all { DownloadManager.getDownloadInfo(it.gid) === it })
            log("choice: thumb/start/stop only toggle, cancelled delete retained 5 entries")
            step { DownloadManager.addLabel("$group-alt") }
            click(R.id.bulk_move)
            ui { DownloadManager.renameLabel("$group-alt", "$group-alt-new") }
            choose("$group-alt")
            ui {
                assertEquals(2, list().checkedItemCount)
                assertTrue(downloads.take(4).all { it.label == group })
                DownloadManager.renameLabel("$group-alt-new", "$group-alt")
                DownloadManager.deleteLabel("$group-alt")
            }
            settle()
            visible(0, 3)
            log("stale destination rejected after label rename, deleting unrelated group preserved current filter")
            scenario.recreate()
            scenario.onActivity { main = it }
            settle()
            visible(0, 3)
            ui { assertEquals(2, list().checkedItemCount) }
            click(R.id.bulk_move)
            update(3, DownloadInfo.STATE_FAILED)
            choose(main.getString(R.string.default_download_label_name))
            visible(0)
            ui {
                assertEquals(1, list().checkedItemCount)
                assertTrue(downloads.take(4).all { it.label == group })
            }
            update(3, DownloadInfo.STATE_FINISH)
            settle()
            visible(0, 3)
            ui { assertEquals(1, list().checkedItemCount) }
            step { check(list().row(1).performClick()) }
            log("recreated with selected [0,3], removed [3] from results, stale move blocked; [3] returned unchecked")
        }
        ui { assertTrue(!find<View>(R.id.clear_filters).isEnabled) }
        update(1, DownloadInfo.STATE_FINISH)
        settle()
        visible(0, 1, 3)
        ui {
            val selected = list().checkedItemPositions!!
            assertEquals(ids(0, 3), (0..2).filter { selected[it] }.map { list().adapter!!.getItemId(it) })
        }
        selectionBar(true)
        shot("selected")
        if (prefix == "zh-CN-light") {
            step { main.showTip(main.getString(R.string.download_selection_changed), BaseScene.LENGTH_LONG) }
            selectionBar(true)
            ui {
                val text = find<TextView>(com.google.android.material.R.id.snackbar_text)
                val bar = android.graphics.Rect()
                val tip = android.graphics.Rect()
                check(find<View>(R.id.bulk_bar).getGlobalVisibleRect(bar))
                check(text.getGlobalVisibleRect(tip) && bar.bottom <= tip.top) { "bar=$bar tip=$tip" }
            }
            shot("selection-feedback")
        }
        click(R.id.bulk_move)
        choose(main.getString(R.string.default_download_label_name))
        visible(1)
        ui {
            assertEquals(listOf(null, group, group, null, null), downloads.map { it.label })
            assertTrue(downloads.all { DownloadManager.getDownloadInfo(it.gid) != null })
            target(find(R.id.clear_filters)); target(find(R.id.filter_summary))
        }
        click(R.id.clear_filters)
        visible(1, 2)
        log("downloads date ASC, group, keyword AND state, empty / clear OK; insert matched [1] while selected [0,3], moved only [0,3]")
    }
}

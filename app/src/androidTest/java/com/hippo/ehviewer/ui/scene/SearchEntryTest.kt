package com.hippo.ehviewer.ui.scene

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import com.hippo.ehviewer.setTestLocales
import com.hippo.ehviewer.testLocales
import androidx.core.os.LocaleListCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUrlOpener
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.client.parser.GalleryListUrlParser
import com.hippo.ehviewer.dao.HistoryInfo
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.widget.QuickFilters
import com.hippo.scene.Announcer
import com.hippo.widget.ContentLayout
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchEntryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
    private val root = "https://e-hentai.org/"
    private val terms = "f_search=sample%2B%26+%E4%B9%A6&advsearch=1&f_sp=on&f_spf=8&f_spt=&f_sr=on&f_srdd=4&f_sto=on&f_cats=1019"
    private val requests = mutableListOf<Pair<Uri, Int>>()
    private lateinit var scene: GalleryListScene
    private val list get() = scene.requireView().findViewById<ContentLayout>(R.id.content_layout).recyclerView
    private val adapter get() = list.adapter as GalleryAdapter
    private fun button(id: Int) = scene.requireView().findViewById<View>(id)
    private val first = -System.nanoTime()
    private fun row(n: Int) = BaseGalleryInfo(gid = first - n, token = "offline", title = "Sample $n",
        category = EhUtils.MANGA, thumbWidth = 600, thumbHeight = 960)

    @Test fun knownUrlsAndBadInputs() {
        for (path in listOf("?$terms&prev=900-2", "watched?$terms&next=200&seek=2024-02-29", "tag/artist%3Atwo+words?next=192-2",
            "uploader/a%2Bb?prev=300", "tag/test?seek=2023-05-12", "toplist.php?tl=11&p=4", "popular", "4?next=780", "?f_manga=1&f_search=hello", "?f_search=test")) {
            val parsed = requireNotNull(GalleryListUrlParser.parse(root + path))
            assertEquals(parsed, GalleryListUrlParser.parse(parsed.build()))
        }
        assertEquals(EhUtils.NONE, GalleryListUrlParser.parse(root + "?f_search=a")!!.category)
        assertEquals("sample+& 书", GalleryListUrlParser.parse(root + "?$terms")!!.keyword)
        assertEquals(ListUrlBuilder.MODE_SUBSCRIPTION, GalleryListUrlParser.parse("http://exhentai.org/watched")!!.mode)
        val bad = listOf("ftp://e-hentai.org/", "https://e-hentai.org.invalid/", "https://user@e-hentai.org/", "https://invalid/?u=${root}g/1/1234567890") +
            listOf("tag/%zz", "tag/", "uploader/a/b", "toplist.php?tl=abc", "toplist.php?tl=11&p=-2", "?prev=1&next=2", "?next=2%26x", "?seek=2023-02-29", "?f_cats=-3", "?advsearch=1&f_sr=on&f_srdd=10").map { root + it }
        bad.forEach { assertNull(EhUrlOpener.parseUrl(it)) }
        assertNotNull(EhUrlOpener.parseUrl(root + "g/1/1234567890/"))
        assertNotNull(EhUrlOpener.parseUrl(root + "s/1234567890/1-2"))
        Log.i("SearchEntry", "10 round trips, ${bad.size} invalid inputs rejected, detail and page retained")
    }

    @Test fun oneWayPagingAndEmptyResults() {
        val next = GalleryListParser.parse("""<a id="unext" href="/watched?f_search=test&amp;next=802-2">Next</a><div class="itg"></div>""")
        assertNull(next.prev)
        assertEquals("802-2", next.next)
        val prev = GalleryListParser.parse("""<a id="uprev" href="/?prev=749">Back</a><p>No hits found</p>""")
        assertEquals("749", prev.prev)
        assertNull(prev.next)
        val bad = GalleryListParser.parse("""<a id="unext" href="/?notnext=789&amp;next=52oops">Next</a><div class="itg"></div>""")
        assertNull(bad.next)
        assertTrue(GalleryListParser.parse("<p>You do not have any watched tags</p>").noWatchedTags)
        Log.i("SearchEntry", "one-way HTML: next=802-2, prev=749, invalid cursor ignored, no watched tags retained")
    }

    private fun intent(path: String) = Intent(Intent.ACTION_VIEW, Uri.parse(root + path), ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun offline(path: String, setup: Boolean = false, autoReply: Boolean = false, test: (ActivityScenario<MainActivity>) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val keys = listOf("hide_finished", "show_reading_marks", "dim_finished_covers", Settings.KEY_THUMB_SHOW_TITLE,
            Settings.KEY_GALLERY_SITE, Settings.KEY_LIST_MODE, "need_sign_in", "select_site")
        val saved = prefs.all.filterKeys { it in keys }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val listener = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && stage == Stage.PRE_ON_CREATE) {
                activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
                        if (f is GalleryListScene) {
                            scene = f
                            f.requestPage = { url, id ->
                                requests.add(Uri.parse(url) to id)
                                // Don't wait for an idle rendering queue to stop our own loading spinner.
                                if (setup || autoReply) activity.window.decorView.post {
                                    if (f.view != null) f.onGetGalleryListSuccess(GalleryListParser.Result().apply {
                                        galleryInfoList.add(row(1))
                                    }, id)
                                }
                            }
                        }
                    }
                }, false)
            }
        }
        val oldLocales = ctx.testLocales()
        val language = InstrumentationRegistry.getArguments().getString("uiLanguage")
        try {
            if (language != null) inst.runOnMainSync {
                ctx.setTestLocales(LocaleListCompat.forLanguageTags(language))
            }
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(setup)
            Settings.listMode = GalleryAdapter.TYPE_GRID
            prefs.edit().remove("hide_finished").putBoolean("show_reading_marks", true).putBoolean("dim_finished_covers", true)
                .putBoolean(Settings.KEY_THUMB_SHOW_TITLE, true).apply()
            assertFalse(Settings.hideFinished)
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch<MainActivity>(intent(path)).use(test)
        } finally {
            monitor.removeLifecycleCallback(listener)
            if (language != null) inst.runOnMainSync { ctx.setTestLocales(oldLocales) }
            val edit = prefs.edit()
            keys.forEach { k -> when (val value = saved[k]) {
                null -> edit.remove(k)
                is String -> edit.putString(k, value)
                is Boolean -> edit.putBoolean(k, value)
                is Int -> edit.putInt(k, value)
            } }
            assertTrue(edit.commit())
        }
    }

    private fun await(label: String, condition: () -> Boolean) {
        repeat(120) {
            inst.waitForIdleSync()
            var done = false
            inst.runOnMainSync { done = condition() }
            if (done) return
            Thread.sleep(30)
        }
        fail(label)
    }

    private fun respond(ids: List<Int>, next: String? = null, prev: String? = null) {
        val result = GalleryListParser.Result().apply {
            this.next = next
            this.prev = prev
            ids.forEach { galleryInfoList.add(row(it)) }
        }
        scene.onGetGalleryListSuccess(result, requests.last().second)
    }

    private fun verifyAction(view: View, label: String) {
        val node = view.createAccessibilityNodeInfo()
        val size = 48 * view.resources.displayMetrics.density
        val rect = android.graphics.Rect()
        check(view.getGlobalVisibleRect(rect) && minOf(rect.width(), rect.height()) >= size)
        check(!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())
        if (view.id == R.id.results_prev || view.id == R.id.results_next) {
            check(view is android.widget.TextView && view.lineCount == 1 && view.layout.getEllipsisCount(0) == 0) { label }
            check(!node.contentDescription.isNullOrBlank())
        }
        check(node.isEnabled && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        Log.i("Surface", "$label named=true click=true visible=${rect.width()}x${rect.height()} checked=${node.isChecked}")
    }

    @Test fun browseShortcutsDispatchOnlyOnSourceChanges() = offline("", autoReply = true) { main ->
        await("home ready") { requests.size == 1 && button(R.id.source_latest).isSelected }
        main.onActivity {
            assertTrue(button(R.id.source_latest).performClick())
            assertEquals(1, requests.size)
        }
        val destinations = listOf(
            R.id.source_follow to "/watched", R.id.source_popular to "/popular",
            R.id.source_rank to "/toplist.php", R.id.source_latest to "/",
        )
        for ((index, entry) in destinations.withIndex()) {
            val (id, path) = entry
            main.onActivity { assertTrue(button(id).performClick()) }
            await("source $path") { requests.size >= index + 2 && scene.isResumed && button(id).isSelected }
            main.onActivity {
                assertEquals(path, requests.last().first.path)
                assertEquals(index + 2, requests.size)
                assertTrue(button(id).performClick())
                assertEquals(index + 2, requests.size)
            }
        }
        main.onActivity { assertTrue(button(R.id.open_saved).performClick()) }
        await("saved searches") { scene.mainActivity!!.findViewById<View>(R.id.right_drawer).isShown }
        main.onActivity { assertEquals(5, requests.size) }
    }

    @Test fun namedPageToolsRespectSourceAndRequests() = offline("", autoReply = true) { main ->
        fun open(expected: Int, date: Boolean, last: Boolean) {
            await("ready for tools") { requests.size == expected && button(R.id.tools_toggle).isShown }
            main.onActivity {
                verifyAction(button(R.id.tools_toggle), "page tools")
                assertTrue(button(R.id.tools_toggle).performClick())
            }
            await("menu measured") { button(R.id.tool_refresh).height > 0 && button(R.id.tools_card).isShown }
            main.onActivity {
                assertTrue(button(R.id.fab_layout).z > button(R.id.search_bar).z)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, button(R.id.search_bar).importantForAccessibility)
                assertEquals(date, button(R.id.tool_date).isShown)
                assertEquals(last, button(R.id.tool_last).isShown)
                for (id in listOf(R.id.tool_drawer, R.id.tool_refresh, R.id.tool_date, R.id.tool_last)) {
                    if (button(id).isShown) verifyAction(button(id), "tool $id")
                }
                assertEquals(expected, requests.size)
            }
        }
        open(1, true, true)
        shot("tools-home")
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        await("back dismisses tools") { !button(R.id.tools_card).isShown }
        main.onActivity {
            assertEquals(1, requests.size)
            assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, button(R.id.search_bar).importantForAccessibility)
            assertTrue(button(R.id.source_popular).performClick())
        }
        open(2, false, false)
        main.onActivity {
            assertTrue(button(R.id.tools_scrim).performClick())
            assertFalse(button(R.id.tools_card).isShown)
            assertTrue(button(R.id.source_rank).performClick())
        }
        open(3, true, false)
        main.onActivity {
            assertEquals(it.getString(R.string.toplist), (button(R.id.tool_drawer) as android.widget.TextView).text)
            assertTrue(button(R.id.tool_refresh).performClick())
            assertFalse(button(R.id.tools_card).isShown)
        }
        await("one refresh") { requests.size == 4 }
        open(4, true, false)
        main.onActivity { assertTrue(button(R.id.tool_drawer).performClick()) }
        await("ranking drawer") { scene.mainActivity!!.findViewById<View>(R.id.right_drawer).isShown }
        main.onActivity { assertEquals(4, requests.size) }
    }

    @Test fun errorAndEmptyActions() = offline("?f_search=offline") { main ->
        main.onActivity {
            GalleryListScene::class.java.getDeclaredMethod("onGetGalleryListFailure", Exception::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(scene, java.net.SocketTimeoutException(), requests.single().second)
        }
        await("error") { button(R.id.tip).isShown }
        for (phase in listOf("failure", "no-results")) {
            shot(phase)
            main.onActivity {
                val tip = button(R.id.tip)
                verifyAction(tip, phase)
                val node = tip.createAccessibilityNodeInfo()
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, node.liveRegion)
                assertEquals(it.getString(R.string.refresh), node.actionList.single { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }.label)
                val message = if (phase == "failure") R.string.error_timeout else R.string.gallery_list_empty_hit
                assertEquals(it.getString(message) + "\n" + it.getString(R.string.refresh_hint), node.text.toString())
                val count = requests.size
                check(tip.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                assertEquals(count + 1, requests.size)
                respond(if (phase == "failure") emptyList() else listOf(1))
            }
        }
        await("recovered") { adapter.itemCount == 1 && !button(R.id.tip).isShown }
    }

    @Test fun deferredWarmAndCold() = offline("tag/original?next=120", true) { main ->
        main.onActivity {
            assertTrue(requests.isEmpty())
            inst.callActivityOnNewIntent(it, intent("uploader/one?prev=900"))
            inst.callActivityOnNewIntent(it, intent("watched?$terms&prev=721-3&seek=2024-04-10"))
            inst.callActivityOnNewIntent(it, intent("toplist.php?tl=bad"))
            assertEquals(SelectSiteScene::class.java, it.topSceneClass)
        }
        main.recreate()
        main.onActivity {
            assertTrue(requests.isEmpty())
            it.findViewById<View>(R.id.site_e).performClick()
            it.findViewById<View>(R.id.ok).performClick()
        }
        await("deferred") { requests.size == 1 }
        main.onActivity {
            val request = requests.single().first
            assertEquals("/watched", request.path)
            assertEquals("721-3", request.getQueryParameter("prev"))
            assertEquals("2024-04-10", request.getQueryParameter("seek"))
            assertEquals("4", request.getQueryParameter("f_srdd"))
            inst.callActivityOnNewIntent(it, intent("toplist.php?tl=12&p=3"))
            assertEquals("3", requests.last().first.getQueryParameter("p"))
            inst.callActivityOnNewIntent(it, intent("tag/artist%3Atest?next=99"))
            assertEquals("99", requests.last().first.getQueryParameter("next"))
            assertEquals(3, requests.size)
            assertNull(it.pendingDestination)
            Log.i("SearchEntry", "setup warm + recreate=0; accepted latest prev=721-3 and date, top p=3, tag next=99; requests=3")
        }
    }

    private fun toggle() {
        scene.onClickRightIcon()
        val panel = (GalleryListScene::class.java.getDeclaredField("filters").apply { isAccessible = true }.get(scene) as QuickFilters).panel
        val check = panel.findViewById<CheckBox>(R.id.hide_finished)
        assertEquals(View.VISIBLE, check.visibility)
        check.performClick()
        panel.findViewById<View>(R.id.quick_apply).performClick()
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        Thread.sleep(320)
        File(ctx.cacheDir, "search-$name.png").outputStream().use { inst.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun anchor(): Pair<Long, Int> {
        val child = (0 until list.childCount).map { list.getChildAt(it) }.first { it.bottom > 0 }
        return first - adapter.getDataAt(list.getChildAdapterPosition(child))!!.gid to child.top
    }

    @Test fun batchLimitAndRepeatedPage() = offline("?advsearch=1&prev=901") { main ->
        val dao = EhApplication.ehDatabase.historyDao()
        val rows = listOf(0, 1000).map { HistoryInfo(row(it)).apply { readPage = 9; readTotal = 9 } }
        try {
            rows.forEach { dao.insert(it) }
            main.onActivity {
                respond(listOf(0), "800")
                toggle()
            }
            await("first hidden") { button(R.id.show_finished_results).isShown }
            main.onActivity {
                button(R.id.results_next).performClick()
                respond(listOf(0, 0), "700")
                assertEquals(2, requests.size)
            }
            await("duplicate-only page") { button(R.id.results_next).isShown }
            main.onActivity {
                button(R.id.results_next).performClick()
                respond((0..1000).toList(), "700")
            }
            await("two batches") { adapter.itemCount == 999 && !list.hasPendingAdapterUpdates() }
            main.onActivity {
                assertEquals(first - 1, adapter.getDataAt(0)?.gid)
                assertEquals(first - 999, adapter.getDataAt(998)?.gid)
                list.scrollToPosition(998)
            }
            inst.waitForIdleSync()
            main.onActivity {
                assertFalse(button(R.id.results_next).isShown)
                assertEquals(3, requests.size)
                Log.i("SearchEntry", "duplicate page, repeated cursor stopped, raw=1001 visible=999 requests=3")
            }
        } finally {
            dao.delete(rows)
        }
    }

    @Test fun hideFinishedAndContinue() = offline("watched?$terms&next=777") { main ->
        val db = EhApplication.ehDatabase
        val dao = db.historyDao()
        val rows = (0..63).map { HistoryInfo(row(it)).apply { readPage = 5; readTotal = 5 } }
        db.runInTransaction { rows.forEach { dao.insert(it) } }
        try {
            main.onActivity {
                assertEquals("777", requests.single().first.getQueryParameter("next"))
                respond((0..31).toList() + 0, "700", "800")
                assertEquals(32, adapter.itemCount)
            }
            await("dim") { (list.findViewHolderForAdapterPosition(0) as? GalleryHolder)?.thumb?.alpha == 0.45f }
            main.onActivity { toggle() }
            await("hidden") { adapter.itemCount == 0 && button(R.id.show_finished_results).isShown && button(R.id.results_next).isShown }
            shot("hidden")
            main.onActivity {
                for (id in listOf(R.id.results_prev, R.id.results_next, R.id.show_finished_results, R.id.clear_filters, R.id.filter_summary)) {
                    verifyAction(button(id), it.resources.getResourceEntryName(id))
                }
                assertEquals(1, requests.size)
                button(R.id.results_next).performClick()
                button(R.id.results_next).performClick()
                assertEquals(2, requests.size)
                assertEquals("700", requests.last().first.getQueryParameter("next"))
                respond((31..63).toList(), "600")
            }
            await("manual next") { button(R.id.results_next).isShown && adapter.itemCount == 0 }
            main.onActivity {
                button(R.id.show_finished_results).performClick()
                assertEquals(64, adapter.itemCount)
                assertEquals(2, requests.size)
                button(R.id.toggle_layout).performClick()
                assertEquals(GalleryAdapter.TYPE_LIST, adapter.type)
                toggle()
            }
            await("hide in list") { adapter.itemCount == 0 && button(R.id.results_next).isShown }
            main.onActivity {
                button(R.id.results_next).performClick()
                assertEquals(listOf("777", "700", "600"), requests.map { it.first.getQueryParameter("next") })
                requests.forEach { assertEquals("8", it.first.getQueryParameter("f_spf")) }
                respond((63..143).toList() + 65, "500")
            }
            await("visible") { adapter.itemCount == 80 && adapter.getDataAt(0)?.gid == first - 64 && !list.hasPendingAdapterUpdates() }
            main.onActivity { list.scrollBy(0, 3600) }
            shot("detail")
            var original = 0L to 0
            main.onActivity { original = anchor(); assertTrue(original.first > 64) }
            dao.resetMarks(listOf(first))
            await("reset keeps anchor $original") { adapter.itemCount == 81 && !list.hasPendingAdapterUpdates() && anchor() == original }
            dao.update(rows.first())
            await("finish keeps anchor $original") { adapter.itemCount == 80 && !list.hasPendingAdapterUpdates() && anchor() == original }
            main.onActivity { it.startScene(Announcer(HistoryScene::class.java)) }
            inst.waitForIdleSync()
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            inst.waitForIdleSync()
            await("return $original") { scene.isResumed && adapter.itemCount == 80 && !list.hasPendingAdapterUpdates() && anchor() == original }
            main.recreate()
            await("recreate $original") { adapter.itemCount == 80 && !list.hasPendingAdapterUpdates() && anchor() == original }
            fun change(key: String, enabled: Boolean) {
                main.moveToState(Lifecycle.State.STARTED)
                prefs.edit().putBoolean(key, enabled).apply()
                main.moveToState(Lifecycle.State.RESUMED)
            }
            change("show_reading_marks", false)
            main.onActivity {
                assertEquals(144, adapter.itemCount)
                assertFalse(button(R.id.filter_summary).contentDescription.contains(ctx.getString(R.string.hide_finished)))
                button(R.id.toggle_layout).performClick()
            }
            change(Settings.KEY_THUMB_SHOW_TITLE, false)
            change("show_reading_marks", true)
            main.onActivity { assertEquals(144, adapter.itemCount) }
            change(Settings.KEY_THUMB_SHOW_TITLE, true)
            await("grid") { adapter.itemCount == 80 }
            shot("grid")
            main.onActivity {
                assertEquals(3, requests.size)
                inst.callActivityOnNewIntent(it, intent("?f_search=test"))
                respond(emptyList())
                assertFalse(button(R.id.show_finished_results).isShown)
                assertFalse(button(R.id.results_next).isShown)
                assertEquals(4, requests.size)
                Log.i("SearchEntry", "watched [777,700,600] raw=144 visible=80; reset, finish, return, recreate anchor=$original; privacy and cover-only=144; extra requests=0")
            }
            shot("empty")
            main.onActivity {
                inst.callActivityOnNewIntent(it, intent("?f_search=test&prev=820"))
                respond(listOf(0, 1, 64))
            }
            await("normal search") { adapter.itemCount == 1 && adapter.getDataAt(0)?.gid == first - 64 }
            main.onActivity {
                toggle()
                assertEquals(3, adapter.itemCount)
                assertEquals(5, requests.size)
                Log.i("SearchEntry", "normal empty + prev=820; visible 1 -> 3; requests=2")
            }
        } finally {
            dao.delete(rows)
            assertNull(dao.load(first))
        }
    }
}

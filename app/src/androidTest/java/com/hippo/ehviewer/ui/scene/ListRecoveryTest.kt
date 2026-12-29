package com.hippo.ehviewer.ui.scene

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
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
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.dao.HistoryInfo
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.widget.GalleryInfoContentHelper
import com.hippo.widget.ContentLayout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListRecoveryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val requests = mutableListOf<Pair<Uri, Int>>()
    private lateinit var scene: GalleryListScene
    private val helper get() = GalleryListScene::class.java.getDeclaredField("mHelper")
        .apply { isAccessible = true }.get(scene) as GalleryInfoContentHelper
    private val list get() = scene.requireView().findViewById<ContentLayout>(R.id.content_layout).recyclerView
    private var evict: GalleryInfoContentHelper? = null
    private val listener = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && stage == Stage.PRE_ON_CREATE) {
            evict?.let { saved ->
                val id = ContentLayout.ContentHelper::class.java.getDeclaredField("mSavedDataId")
                    .apply { isAccessible = true }.getInt(saved)
                checkNotNull(EhApplication.application.removeGlobalStuff(id))
                evict = null
            }
            activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
                    if (f is GalleryListScene) {
                        scene = f
                        f.requestPage = { url, id ->
                            val uri = Uri.parse(url)
                            requests.add(uri to id)
                            // Don't leave the launcher's animation running while ActivityScenario
                            // waits for idle. The test query is sent separately after launch.
                            if (uri.getQueryParameter("f_search") == null) {
                                activity.window.decorView.post {
                                    if (f.view != null) f.onGetGalleryListSuccess(GalleryListParser.Result(), id)
                                }
                            }
                        }
                    }
                }
            }, false)
        }
    }

    private fun respond(start: Int, count: Int = 56, before: String? = "before", after: String? = "after") {
        val result = GalleryListParser.Result().apply {
            prev = before
            next = after
            repeat(count) { i ->
                galleryInfoList.add(BaseGalleryInfo(gid = -(start + i).toLong(), token = "offline", title = "row $i",
                    category = EhUtils.MANGA, thumbWidth = 600, thumbHeight = 960))
            }
        }
        scene.onGetGalleryListSuccess(result, requests.last().second)
    }

    private fun awaitLayout() {
        repeat(100) {
            inst.waitForIdleSync()
            var ready = false
            inst.runOnMainSync {
                ready = !list.hasPendingAdapterUpdates() && !list.isLayoutRequested && !list.isAnimating && list.scrollState == 0
            }
            if (ready) return
            Thread.sleep(25)
        }
        fail("RecyclerView still updating")
    }

    private fun anchor(): Pair<Long, Int> {
        val child = (0 until list.childCount).map { list.getChildAt(it) }.first { it.bottom > 0 }
        return helper.getDataAtEx(list.getChildAdapterPosition(child))!!.gid to child.top
    }

    private fun withCursor(hide: Boolean, test: (ActivityScenario<MainActivity>, Int) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(inst.targetContext.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val prefs = PreferenceManager.getDefaultSharedPreferences(inst.targetContext)
        val keys = listOf("need_sign_in", "select_site", "show_reading_marks", "hide_finished", Settings.KEY_LIST_MODE)
        val saved = prefs.all.filterKeys { it in keys }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val start = kotlin.random.Random.nextInt(10_000_000, 500_000_000)
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            Settings.listMode = GalleryAdapter.TYPE_LIST
            prefs.edit().putBoolean("show_reading_marks", true).putBoolean("hide_finished", hide).apply()
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                main.onActivity {
                    val query = ListUrlBuilder(category = EhUtils.MANGA, mNext = "800", mKeyword = "sample")
                    scene.onNewArguments(GalleryListScene.getStartAnnouncer(query).args!!)
                    respond(start)
                }
                awaitRows(56)
                main.onActivity { list.scrollBy(0, 3307) }
                awaitLayout()
                test(main, start)
            }
        } finally {
            monitor.removeLifecycleCallback(listener)
            val edit = prefs.edit()
            keys.forEach { key -> when (val value = saved[key]) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key, value)
                is String -> edit.putString(key, value)
            } }
            assertTrue(edit.commit())
        }
    }

    private fun reload(main: ActivityScenario<MainActivity>, next: String) {
        main.onActivity { requests.clear(); evict = helper }
        main.recreate()
        main.onActivity {
            assertEquals(next, requests.single().first.getQueryParameter("next"))
            assertEquals("sample", requests.single().first.getQueryParameter("f_search"))
        }
    }

    private fun awaitRows(count: Int) {
        repeat(120) {
            var ready = false
            inst.runOnMainSync { ready = list.adapter?.itemCount == count && !list.hasPendingAdapterUpdates() }
            if (ready) return awaitLayout()
            Thread.sleep(30)
        }
        fail("Timed out waiting for $count projected rows")
    }

    @Test fun savingKeepsRecoveryResponse() = withCursor(false) { main, start ->
        var original = 0L to 0
        main.onActivity { original = anchor() }
        reload(main, "800")
        main.onActivity {
            respond(start - 100, after = "700")
            val inFlight = requests.last().second
            helper.saveInstanceState(null)
            assertTrue(helper.isCurrentTask(inFlight))
            respond(start - 3, after = "600")
        }
        awaitRows(112)
        main.onActivity {
            assertEquals(original, anchor())
            assertEquals(2, requests.size)
            Log.i("RecoveryCheck", "save during adjacent request retained the response, offset=${original.second}, extra requests=0")
        }
    }

    @Test fun interruptAdjacentAndStopAtBudget() = withCursor(false) { main, start ->
        var original = 0L to 0
        main.onActivity { original = anchor() }
        reload(main, "800")
        main.onActivity {
            respond(start - 100, after = "700")
            // Keep the request pending but let ActivityScenario's idle handler run.
            scene.requireView().findViewById<View>(R.id.bottom_progress).visibility = View.GONE
            assertEquals(listOf("800", "700"), requests.map { it.first.getQueryParameter("next") })
        }
        reload(main, "700")
        main.onActivity { respond(start - 3, after = "600") }
        awaitRows(56)
        main.onActivity {
            assertEquals(original, anchor())
            assertEquals(1, requests.size)
        }
        reload(main, "700")
        main.onActivity {
            respond(start - 100, after = "600")
            scene.requireView().findViewById<View>(R.id.bottom_progress).visibility = View.GONE
            assertEquals(2, requests.size)
        }
        reload(main, "600")
        main.onActivity { respond(start - 70, after = "500") }
        awaitRows(56)
        main.onActivity {
            assertEquals(1, requests.size)
            assertEquals(-(start - 70).toLong(), anchor().first)
            Log.i("RecoveryCheck", "next 800 -> 700 interrupted, 700 resumed once offset=${original.second}; second miss 600 stopped before 500")
        }
    }

    @Test fun markedDuringRecoveryAndEntirePageHidden() = withCursor(true) { main, start ->
        val db = EhApplication.ehDatabase
        val dao = db.historyDao()
        val marks = (0 until 56).map { i -> HistoryInfo().apply {
            gid = -(start + i).toLong(); token = "offline"; title = "row $i"; readPage = 5; readTotal = 5
        } }
        var original = 0L to 0
        main.onActivity { original = anchor() }
        val marked = marks.single { it.gid == original.first }
        try {
            reload(main, "800")
            dao.insert(marked)
            main.onActivity { respond(start, after = "700") }
            awaitRows(55)
            main.onActivity {
                val child = (0 until list.childCount).map { list.getChildAt(it) }.first { it.bottom > 0 }
                val first = (list.adapter as GalleryAdapter).getDataAt(list.getChildAdapterPosition(child))!!
                assertEquals(original.first - 1, first.gid)
                assertEquals(original.second, child.top)
            }
            db.runInTransaction { marks.filterNot { it === marked }.forEach { dao.insert(it) } }
            awaitRows(0)
            reload(main, "800")
            main.onActivity { respond(start, after = "700") }
            awaitRows(0)
            main.onActivity {
                assertEquals(1, requests.size)
                assertTrue(scene.requireView().findViewById<View>(R.id.results_next).isShown)
                scene.requireView().findViewById<View>(R.id.show_finished_results).performClick()
                assertEquals(56, list.adapter!!.itemCount)
                assertEquals(1, requests.size)
                Log.i("RecoveryCheck", "finished anchor -> successor offset=${original.second}; 56 hidden retained cursor 800, requests=1, reveal=56")
            }
        } finally {
            dao.delete(marks)
        }
    }

    @Test fun list() = exercise(GalleryAdapter.TYPE_LIST)
    @Test fun grid() = exercise(GalleryAdapter.TYPE_GRID)

    private fun exercise(mode: Int) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(inst.targetContext.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        val layout = Settings.listMode
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            Settings.listMode = mode
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                val query = ListUrlBuilder(category = EhUtils.MANGA, minRating = 4, advanceSearch = 8, pageTo = 55).apply { keyword = "sample" }
                main.onActivity {
                    scene.onNewArguments(Bundle().apply {
                        putString(GalleryListScene.KEY_ACTION, GalleryListScene.ACTION_LIST_URL_BUILDER)
                        putParcelable(GalleryListScene.KEY_LIST_URL_BUILDER, query)
                    })
                    respond(100)
                    helper.goTo("second", true)
                    respond(200)
                }
                inst.waitForIdleSync()
                // Load a later page, then scroll back: the last request isn't the anchor page.
                main.onActivity { list.scrollToPosition(helper.size() - 1) }
                inst.waitForIdleSync()
                main.onActivity {
                    assertEquals("after", requests.last().first.getQueryParameter("next"))
                    respond(300)
                    assertEquals(112, helper.size())
                    helper.scrollTo(0)
                }
                awaitLayout()
                main.onActivity { list.scrollBy(0, 3307) }
                awaitLayout()
                var original = 0L to 0
                main.onActivity {
                    original = anchor()
                    assertTrue(original.first < -200)
                    requests.clear()
                }
                main.recreate()
                inst.waitForIdleSync()
                main.onActivity {
                    assertEquals(0, requests.size)
                    assertEquals(112, helper.size())
                    assertEquals(original, anchor())
                    Log.i("Reliability", "layout=$mode cache hit requests=0 anchor=$original")
                }
                fun loseCache() {
                    main.onActivity { requests.clear(); evict = helper }
                    main.recreate()
                    main.onActivity {
                        assertEquals(1, requests.size)
                        assertEquals(query.copy(mNext = "second").build(), requests.single().first.toString())
                        assertEquals(mode, (list.adapter as GalleryAdapter).type)
                    }
                }
                loseCache()
                main.onActivity { respond(198) }
                awaitLayout()
                main.onActivity {
                    assertEquals(original, anchor())
                    assertEquals(56, helper.size())
                    assertEquals(1, requests.size)
                    Log.i("Reliability", "layout=$mode lost rows requests=1 cursor=second anchor=${anchor()} filters OK")
                }
                loseCache()
                main.onActivity { respond(500) }
                inst.waitForIdleSync()
                main.onActivity {
                    assertEquals(-500L, anchor().first)
                    assertEquals(1, requests.size)
                    Log.i("Reliability", "layout=$mode missing GID requests=1 page top=${anchor()}")
                }
                loseCache()
                main.onActivity {
                    respond(0, 0)
                    assertEquals(2, requests.size)
                    assertEquals(query.build(), requests.last().first.toString())
                    respond(100)
                }
                inst.waitForIdleSync()
                main.onActivity {
                    assertEquals(-100L, anchor().first)
                    assertEquals(2, requests.size)
                    Log.i("Reliability", "layout=$mode empty cursor requests=2 query retained, first page OK")
                }
            }
        } finally {
            monitor.removeLifecycleCallback(listener)
            Settings.listMode = layout
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
        }
    }
}

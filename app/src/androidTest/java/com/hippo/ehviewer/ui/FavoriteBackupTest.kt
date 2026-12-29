package com.hippo.ehviewer.ui

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.SystemClock.uptimeMillis
import android.util.Log
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.ui.fragment.AdvancedFragment
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavoriteBackupTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val first = System.nanoTime()
    private val requests = CopyOnWriteArrayList<Int>()
    private val times = CopyOnWriteArrayList<Long>()
    private val committed = CopyOnWriteArrayList<Int>()
    @Volatile private var cancelled = false
    private val tips = CopyOnWriteArrayList<String>()
    private val release = CountDownLatch(1)
    private lateinit var activity: SettingsActivity
    private val fragment get() = activity.supportFragmentManager.findFragmentById(R.id.fragment) as PreferenceFragmentCompat
    private val start = uptimeMillis()
    private fun mark(message: String) { Log.i("BackupTest", "+${uptimeMillis() - start}ms $message") }
    private fun ui(block: () -> Unit) {
        var error: Throwable? = null
        inst.runOnMainSync { runCatching(block).onFailure { error = it } }
        error?.let { throw it }
    }

    private fun await(label: String, condition: () -> Boolean) {
        val end = uptimeMillis() + 6000
        while (!condition()) {
            check(uptimeMillis() < end) { "Timeout: $label, requests=$requests tips=$tips" }
            Thread.sleep(15)
        }
    }

    private fun row(key: String): View? {
        val title = fragment.findPreference<Preference>(key)?.title ?: return null
        val list = fragment.listView
        return (0 until list.childCount).map(list::getChildAt).firstOrNull {
            it.findViewById<TextView>(android.R.id.title)?.text == title && it.isShown
        }
    }

    private fun click(key: String) {
        ui { fragment.scrollToPreference(key) }
        inst.waitForIdleSync()
        var clicked = false
        await(key) {
            ui { clicked = row(key)?.performClick() == true }
            clicked
        }
        inst.waitForIdleSync()
    }

    private fun open() {
        click("advanced")
        ui { check(fragment is AdvancedFragment) }
        Thread.sleep(350)
    }

    private fun backup() {
        tips.clear()
        mark("click backup")
        click("backup_favorite")
    }

    private fun tip(success: Boolean) {
        val expected = if (success) "success" else "failed"
        await(expected) { expected in tips }
        assertEquals(listOf(expected), tips.filter { it == "success" || it == "failed" })
        ui { assertTrue(fragment.findPreference<Preference>("backup_favorite")!!.isEnabled) }
        Thread.sleep(240)
        val shot = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "backup-favorite-$expected.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
    }

    // Independent connection sees only committed pages. Read only our synthetic rows.
    private fun records() = SQLiteDatabase.openDatabase(ctx.getDatabasePath("eh.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("SELECT GID, TITLE FROM LOCAL_FAVORITES WHERE GID BETWEEN $first AND ${first + 4} ORDER BY GID", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    assertEquals(first + size, cursor.getLong(0))
                    add(cursor.getString(1))
                }
            }
        }
    }

    private fun verify(count: Int) {
        assertEquals(listOf("original", "row1", "row2", "row3", "row4").take(count), records())
        mark("reopened rows=$count original preserved, GET=$requests")
    }

    private enum class Fault { NONE, WRITE, REQUEST, HTTP, WAIT, IN_FLIGHT }
    @Volatile private var fault = Fault.NONE

    private val fake = Interceptor { chain ->
        val request = chain.request()
        val url = request.url
        val page = when (url.queryParameter("next")) { null -> 1; "200" -> 2; "300" -> 3; else -> -1 }
        times.add(uptimeMillis())
        committed.add(records().size)
        requests.add(page)
        mark("GET page=$page committed=${committed.last()} fault=$fault")
        if (request.method != "GET" || url.encodedPath != "/favorites.php" || url.queryParameter("favcat") != "all" || page < 1) {
            throw IOException("unexpected request")
        }
        if (page == 2 && fault == Fault.REQUEST) throw IOException("offline failure")
        if (page == 2 && fault == Fault.IN_FLIGHT) {
            if (!release.await(6, TimeUnit.SECONDS)) throw IOException("timeout")
            cancelled = chain.call().isCanceled()
            mark("late response cancelled=$cancelled")
        }
        val groups = (0..10).joinToString("") { "<div class='fp'><span>${if (it == 0) 6 else 0}</span><i></i><span>Group</span></div>" }
        val rows = when (page) { 1 -> 0..1; 2 -> 2..3; else -> 3..4 }.joinToString("") {
            val id = first + it
            """<div><div class='glname'><a href='https://e-hentai.org/g/$id/abcd123456/'>row$it</a></div>
                <div id='posted_$id' style='background-color:rgba(240,160,0,1)'>2026</div>
                <div class='glhide'><div>fixture</div><div>20 pages</div></div></div>"""
        }
        val next = if (page == 3) "" else "<a id='unext' href='?next=${(page + 1) * 100}'>next</a>"
        val code = if (page == 2 && fault == Fault.HTTP) 503 else 200
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("offline")
            .body("<div class='ido'>$groups</div><div class='itg'>$rows</div>$next".toResponseBody()).build()
    }

    private fun fixture(mode: Fault, run: () -> Unit) {
        check(ctx.packageName == "org.moedog.ehviewer.debug")
        check(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        check(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val old = prefs.getString(Settings.KEY_DOWNLOAD_DELAY, null)
        val client = EhApplication.okHttpClient
        val field = client.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
        val previous = client.interceptors
        val db = EhApplication.ehDatabase.openHelper.writableDatabase
        check(records().isEmpty())
        fault = mode
        try {
            field.set(client, listOf(fake))
            check(prefs.edit().remove(Settings.KEY_DOWNLOAD_DELAY).commit())
            assertEquals(1000, Settings.downloadDelay)
            EhDB.putLocalFavorites(BaseGalleryInfo(gid = first, title = "original"))
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity {
                    activity = it
                    // A prior snackbar can still be animating out when the user retries.
                    var lastTip: TextView? = null
                    it.window.decorView.viewTreeObserver.addOnGlobalLayoutListener {
                        val view = it.findViewById<TextView>(com.google.android.material.R.id.snackbar_text) ?: return@addOnGlobalLayoutListener
                        if (view === lastTip) return@addOnGlobalLayoutListener
                        lastTip = view
                        val result = when (view.text.toString()) {
                            it.getString(R.string.settings_advanced_backup_favorite_success) -> "success"
                            it.getString(R.string.settings_advanced_backup_favorite_failed) -> "failed"
                            else -> "progress"
                        }
                        tips.add(result)
                        mark("snackbar=$result")
                    }
                }
                inst.waitForIdleSync()
                open()
                mark("begin $mode")
                run()
            }
        } finally {
            release.countDown()
            field.set(client, previous)
            db.execSQL("DROP TRIGGER IF EXISTS temp.backup_fail")
            EhDB.removeLocalFavorites(LongArray(5) { first + it })
            check(records().isEmpty())
            check(prefs.edit().putString(Settings.KEY_DOWNLOAD_DELAY, old).commit())
            mark("cleanup $mode")
        }
    }

    @Test fun pages() = fixture(Fault.NONE) {
        backup()
        await("commit") { records().size >= 2 }
        val posted = uptimeMillis()
        mark("commit visible, click user agent")
        ui {
            val preference = fragment.findPreference<Preference>("backup_favorite")!!
            assertFalse(preference.isEnabled)
            assertEquals(activity.getString(R.string.settings_advanced_backup_favorite_start, "(1/3)"), preference.summary)
            check(row("user_agent")!!.performClick())
        }
        val latency = uptimeMillis() - posted
        mark("input handled in ${latency}ms")
        // The main queue may go idle between the old window losing focus and the dialog gaining it.
        // Keep the input latency assertion independent of that window-manager transition.
        var dismissed = false
        await("focused user-agent dialog") {
            ui {
                val window = WindowInspector.getGlobalWindowViews().singleOrNull { it.hasWindowFocus() }
                val cancel = window?.findViewById<View>(android.R.id.button2)
                if (cancel != null && cancel.isShown && cancel.isEnabled) {
                    check(cancel.performClick())
                    dismissed = true
                }
            }
            dismissed
        }
        tip(true)
        assertEquals(listOf(1, 2, 3), requests.toList())
        assertEquals(listOf(1, 2, 4), committed.toList())
        verify(5)
        val gaps = times.zipWithNext { a, b -> b - a }
        mark("GET gaps=$gaps ms")
        assertTrue(gaps.all { it >= 1000L })
        assertTrue("input latency ${latency}ms", latency < 700)
    }

    private fun retry() {
        val before = requests.toList()
        fault = Fault.NONE
        backup()
        tip(true)
        assertEquals(before + listOf(1, 2, 3), requests.toList())
        assertEquals(listOf(2, 2, 4), committed.takeLast(3))
        verify(5)
    }

    private fun failed(mode: Fault) = fixture(mode) {
        val db = EhApplication.ehDatabase.openHelper.writableDatabase
        if (mode == Fault.WRITE) db.execSQL("CREATE TEMP TRIGGER backup_fail BEFORE INSERT ON LOCAL_FAVORITES WHEN NEW.GID = ${first + 3} BEGIN SELECT RAISE(ABORT,'test'); END")
        backup()
        tip(false)
        Thread.sleep(1250)
        assertEquals(listOf(1, 2), requests.toList())
        verify(2)
        db.execSQL("DROP TRIGGER IF EXISTS temp.backup_fail")
        retry()
    }

    private fun leave(mode: Fault) = fixture(mode) {
        backup()
        if (mode == Fault.WAIT) await("commit") { records().size == 2 } else await("second GET") { requests.size == 2 }
        mark("back")
        ui { activity.onBackPressedDispatcher.onBackPressed() }
        inst.waitForIdleSync()
        ui { check(fragment !is AdvancedFragment) }
        Thread.sleep(350)
        release.countDown()
        Thread.sleep(1300)
        if (mode == Fault.IN_FLIGHT) assertTrue(cancelled)
        assertTrue(tips.all { it == "progress" })
        assertEquals(if (mode == Fault.WAIT) listOf(1) else listOf(1, 2), requests.toList())
        verify(2)
        open()
        retry()
    }

    @Test fun writeFailure() = failed(Fault.WRITE)
    @Test fun requestFailure() = failed(Fault.REQUEST)
    @Test fun errorStatusWithParseableBody() = failed(Fault.HTTP)
    @Test fun backWhileWaiting() = leave(Fault.WAIT)
    @Test fun backDuringRequest() = leave(Fault.IN_FLIGHT)
}

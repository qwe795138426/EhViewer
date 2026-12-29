package com.hippo.ehviewer.ui.scene

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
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
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.CommentSubmission
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.GalleryComment
import com.hippo.ehviewer.client.data.GalleryCommentList
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.scene.Announcer
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommentSubmissionTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var response: String? = null
    private val intercept = Interceptor { chain ->
        val req = chain.request()
        if (req.method != "POST" || req.url.encodedPath != "/g/71/abc1234567/") throw IOException("offline")
        val body = checkNotNull(req.body)
        if (!body.isOneShot()) throw IOException("replayable submission")
        requests.add(Buffer().apply { body.writeTo(this) }.readUtf8())
        val html = response ?: throw IOException("offline fixture")
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(html.toResponseBody()).build()
    }

    private fun window() = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() } as ViewGroup
    private fun find(id: Int) = checkNotNull(window().findViewById<View>(id))
    private fun input() = find(R.id.edit_text) as EditText
    private fun tip() = window().findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
    private fun step(delay: Long = 450, action: () -> Unit) {
        var error: Throwable? = null
        inst.runOnMainSync { runCatching(action).onFailure { error = it } }
        error?.let { throw it }
        if (delay > 0) {
            inst.waitForIdleSync()
            Thread.sleep(delay)
            inst.waitForIdleSync()
        }
    }

    private fun capture(name: String) {
        val bitmap = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "comment-submit-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun row(id: Int, body: String, own: Boolean = true) = """
        <a name="c$id"></a><div class="c1"><div class="c3">Posted on 01 January 2024, 10:00 by: <a>${if (own) "Author" else "Other"}</a></div>
        <div class="c4">${if (own) "<a>Edit</a>" else ""}</div><div class="c6">$body</div></div>
    """.trimIndent()
    private fun page(rows: String) = """<div id="cdiv"><div id="chd"></div>$rows</div>"""

    @Test fun formattingAndAmbiguousMatches() {
        fun comments(vararg rows: Pair<Long, String>) = GalleryCommentList(rows.map { (id, text) ->
            GalleryComment(id = id, editable = true, comment = text)
        }.toTypedArray(), false)
        val previous = comments(5L to "old")
        val submission = CommentSubmission("[b]A & B[/b]\nline", null, previous)
        val html = "<b>A &amp; B</b><br>line"
        assertTrue(submission.confirmedBy(comments(17L to html)))
        assertFalse(submission.confirmedBy(comments(17L to html, 18L to html)))
        assertFalse(submission.confirmedBy(comments(17L to html, 17L to "other")))
        assertFalse(submission.confirmedBy(comments(5L to html)))
        assertFalse(CommentSubmission("old", 5, previous).confirmedBy(previous))
        assertFalse(CommentSubmission("updated", 5, previous).confirmedBy(comments(17L to "updated")))
        Log.i("CommentSubmit", "formatted HTML round trip, ambiguous matches, unchanged edit and missing target checked")
    }

    @Test fun addComment() = exercise(false)
    @Test fun editComment() = exercise(true)

    private fun exercise(edit: Boolean) {
        check(ctx.packageName == "org.moedog.ehviewer.debug")
        check(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        check(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val listener = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && stage == Stage.PRE_ON_CREATE) {
                activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
                        if (f is GalleryListScene) f.requestPage = { _, id ->
                            activity.window.decorView.post {
                                if (f.view != null) f.onGetGalleryListSuccess(GalleryListParser.Result(), id)
                            }
                        }
                    }
                }, false)
            }
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val old = listOf("need_sign_in", "select_site").associateWith { prefs.all[it] as? Boolean }
        val client = EhApplication.okHttpClient
        val field = client.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
        val previous = client.interceptors
        try {
            field.set(client, listOf(intercept))
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var main: MainActivity
                scenario.onActivity { main = it }
                step {}
                val comments = GalleryCommentList(arrayOf(
                    GalleryComment(id = 5, editable = true, user = "Author", comment = "original"),
                    GalleryComment(id = 6, editable = true, user = "Author", comment = "draft"),
                ), false)
                val detail = GalleryDetail(BaseGalleryInfo(gid = 71, token = "abc1234567"), comments = comments)
                step {
                    main.startScene(Announcer(GalleryCommentsScene::class.java).setArgs(Bundle().apply {
                        putParcelable(GalleryCommentsScene.KEY_GALLERY_DETAIL, detail)
                    }))
                }
                if (edit) {
                    step { check((find(R.id.recycler_view) as RecyclerView).findViewHolderForAdapterPosition(0)!!.itemView.performClick()) }
                    step(850) {
                        val list = window().descendants.filterIsInstance<ListView>().first()
                        val index = (0 until list.count).first { list.getItemAtPosition(it) == main.getString(R.string.edit_comment) }
                        check(list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index)))
                    }
                } else step(850) { check(find(R.id.fab).performClick()) }
                step(0) {
                    assertEquals(if (edit) "original" else "", input().text.toString())
                    input().setText("draft")
                }
                val label = if (edit) "edit" else "new"
                val unchanged = row(5, "original") + row(6, "draft")
                var count = 0
                fun submit(name: String, reply: String?, success: Boolean = false) {
                    val draft = if (success) "revised" else "draft"
                    response = reply
                    var oldTip: TextView? = null
                    step(850) {
                        oldTip = tip()
                        if (success) input().setText(draft)
                        check(find(R.id.send).performClick())
                        assertFalse(find(R.id.send).isEnabled)
                        assertFalse(input().isEnabled)
                        find(R.id.send).performClick()
                    }
                    ++count
                    assertEquals(count, requests.size)
                    assertEquals(if (edit) "commenttext_edit=$draft&edit_comment=5" else "commenttext_new=$draft", requests.last())
                    if (name == "old" || success) capture("$label-$name")
                    step(0) {
                        val retained = input().text.toString() == draft
                        val successText = main.getString(if (edit) R.string.edit_comment_successfully else R.string.comment_successfully)
                        val notice = checkNotNull(tip())
                        Log.i("CommentSubmit", "$label $name requests=$count draftRetained=$retained panel=${find(R.id.edit_panel).isShown} successTip=${notice.text == successText}")
                        assertNotSame(oldTip, notice)
                        assertTrue(find(R.id.send).isEnabled && input().isEnabled)
                        assertEquals(!success, find(R.id.edit_panel).isShown)
                        if (!success) {
                            assertTrue(retained)
                            assertSame(comments, detail.comments)
                            assertEquals("original", comments.comments!![0].comment)
                            if (name == "refused") {
                                assertTrue(notice.text.toString().endsWith("fixture refusal"))
                            } else {
                                assertEquals(main.getString(R.string.comment_unconfirmed), notice.text.toString())
                            }
                        } else {
                            assertEquals(successText, notice.text)
                            assertEquals("", input().text.toString())
                            val list = find(R.id.recycler_view) as RecyclerView
                            assertEquals(if (edit) 2 else 3, list.adapter!!.itemCount)
                            val row = list.findViewHolderForAdapterPosition(if (edit) 0 else 2)!!.itemView
                            assertEquals(draft, row.findViewById<TextView>(R.id.comment).text.toString())
                            if (!edit) assertEquals(17L, detail.comments!!.comments!!.last().id)
                        }
                    }
                }
                submit("old", page(unchanged))
                submit("unrelated", page(unchanged + row(17, "different")))
                submit("other-author", page(unchanged + row(17, "draft", false)))
                submit("refused", page("<p>fixture refusal</p>" + unchanged))
                submit("empty", "")
                submit("disconnected", null)
                if (edit) {
                    scenario.recreate()
                    scenario.onActivity { main = it }
                    step {}
                    step(0) {
                        assertTrue(find(R.id.edit_panel).isShown)
                        assertEquals("draft", input().text.toString())
                        assertEquals(count, requests.size)
                        Log.i("CommentSubmit", "editor restored with draft, no extra POST")
                    }
                }
                submit("confirmed", page(if (edit) row(5, "revised") + row(6, "draft") else unchanged + row(17, "revised")), true)
            }
        } finally {
            monitor.removeLifecycleCallback(listener)
            field.set(client, previous)
            val restore = prefs.edit()
            old.forEach { (key, value) -> if (value == null) restore.remove(key) else restore.putBoolean(key, value) }
            check(restore.commit())
        }
    }
}

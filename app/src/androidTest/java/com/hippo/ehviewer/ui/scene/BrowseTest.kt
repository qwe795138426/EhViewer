package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Bundle
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.hippo.ehviewer.setTestLocales
import com.hippo.ehviewer.testLocales
import androidx.appcompat.widget.Toolbar
import androidx.core.os.LocaleListCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.tabs.TabLayout
import com.hippo.drawable.UnikeryDrawable
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.GalleryComment
import com.hippo.ehviewer.client.data.GalleryCommentList
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.scene.Announcer
import com.hippo.util.loadHtml
import com.hippo.widget.ObservedTextView
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowseTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    @Test fun restoredFirstPageOverridesOriginalJump() {
        assertEquals(0, GalleryActivity.initialPage(0, 15, 5, 20))
        assertEquals(15, GalleryActivity.initialPage(-1, 15, 5, 20))
        assertEquals(5, GalleryActivity.initialPage(-1, -1, 5, 20))
        assertEquals(8, GalleryActivity.initialPage(-1, -1, 15, 9))
    }

    @Test fun longCommentHeaderAndRebind() = inst.runOnMainSync {
        val config = Configuration().apply { fontScale = 1.4f }
        val themed = ContextThemeWrapper(ctx.createConfigurationContext(config), R.style.AppTheme)
        val view = LayoutInflater.from(themed).inflate(R.layout.item_gallery_comment, null)
        val header = CommentHeader(view)
        header.bind(GalleryComment(id = 1, user = "Long nickname ".repeat(12), time = 100000, score = 120))
        val width = (320 * themed.resources.displayMetrics.density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, width, view.measuredHeight)
        val score = view.findViewById<TextView>(R.id.comment_score)
        assertEquals("+120", score.text.toString())
        assertTrue(header.user.right <= score.left && score.right <= view.findViewById<View>(R.id.time).left)
        header.bind(GalleryComment())
        assertEquals(View.GONE, score.visibility)
        assertEquals(themed.getString(R.string.comment_anonymous), header.user.text.toString())
    }

    @Test fun recycledCommentReleasesAllInlineImages() = inst.runOnMainSync {
        val view = ObservedTextView(ContextThemeWrapper(ctx, R.style.AppTheme))
        var released = 0
        repeat(3) {
            view.addWindowAttachListener(object : ObservedTextView.OnWindowAttachListener {
                override fun onAttachedToWindow() = Unit
                override fun onDetachedFromWindow() { released++ }
            })
        }
        loadHtml(null, view)
        loadHtml("plain text", view)
        assertEquals(3, released)
    }

    @Test fun filterAndReturnFromComments() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val gid = -System.nanoTime()
        val oldLanguage = ctx.testLocales()
        val oldSite = Settings.selectSite
        val signIn = Settings.needSignIn
        val dao = EhApplication.ehDatabase.historyDao()
        val files = List(2) { File.createTempFile("comment", ".png", ctx.cacheDir) }
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            inst.runOnMainSync { ctx.setTestLocales(LocaleListCompat.forLanguageTags("zh-CN")) }
            listOf(0, 9, 30).forEachIndexed { index, page ->
                val info = BaseGalleryInfo(gid = gid - index, title = "夏日列车 ${index + 1}", titleJpn = "夏の旅", uploader = "Studio_100%", category = 4)
                EhDB.history.save(info, page, 30)
            }
            EhDB.history.drain()
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                main.onActivity { it.startScene(Announcer(HistoryScene::class.java)) }
                lateinit var history: HistoryScene
                fun waitForTitle(label: String?) {
                    repeat(80) {
                        var found = false
                        main.onActivity {
                            history = it.supportFragmentManager.fragments.filterIsInstance<HistoryScene>().single()
                            val list = history.view?.findViewById<RecyclerView>(R.id.recycler_view)
                            val title = list?.findViewHolderForAdapterPosition(0)?.itemView?.findViewById<TextView>(R.id.title)
                            found = if (label == null) {
                                val tip = history.view?.findViewById<TextView>(R.id.tip)
                                list?.adapter?.itemCount == 0 && tip?.isShown == true && tip.text == history.getString(R.string.history_no_match)
                            } else {
                                list?.adapter?.itemCount == 1 && title?.text?.toString() == label
                            }
                        }
                        if (found) return
                        Thread.sleep(50)
                    }
                    fail("History did not show $label")
                }
                inst.waitForIdleSync()
                main.onActivity {
                    history = it.supportFragmentManager.fragments.filterIsInstance<HistoryScene>().single()
                    val root = history.requireView()
                    root.findViewById<EditText>(R.id.history_query).setText("studio_100%")
                    root.findViewById<TabLayout>(R.id.history_tabs).getTabAt(1)!!.select()
                    assertFalse(root.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_clear_all).isVisible)
                }
                waitForTitle("夏日列车 1")
                main.onActivity {
                    history.requireView().findViewById<EditText>(R.id.history_query).setText("夏の旅")
                    history.requireView().findViewById<TabLayout>(R.id.history_tabs).getTabAt(3)!!.select()
                }
                waitForTitle("夏日列车 3")
                main.onActivity {
                    history.requireView().findViewById<EditText>(R.id.history_query).setText("夏日")
                    history.requireView().findViewById<TabLayout>(R.id.history_tabs).getTabAt(2)!!.select()
                }
                waitForTitle("夏日列车 2")
                capture("history")
                main.onActivity { history.requireView().findViewById<EditText>(R.id.history_query).setText("missing-$gid") }
                waitForTitle(null)
                main.onActivity {
                    history.requireView().findViewById<View>(R.id.history_clear_query).performClick()
                    history.requireView().findViewById<EditText>(R.id.history_query).setText("夏日")
                }
                waitForTitle("夏日列车 2")
                val comments = arrayOf(
                    GalleryComment(id = 1, user = "海岸线", score = 18, time = System.currentTimeMillis() - 600000, comment = "第九页的跨页很适合横屏看，远处还有一列小火车。"),
                    GalleryComment(user = "Studio", uploader = true, comment = "这次补上了卷末的小故事。"),
                    GalleryComment(id = 2, score = -2, comment = "期待下次旅行。"),
                )
                val detail = GalleryDetail(comments = GalleryCommentList(comments, true))
                main.onActivity {
                    val args = Bundle().apply { putParcelable(GalleryCommentsScene.KEY_GALLERY_DETAIL, detail) }
                    it.startScene(Announcer(GalleryCommentsScene::class.java).setArgs(args))
                }
                capture("comments")
                files.forEachIndexed { index, file ->
                    val bitmap = Bitmap.createBitmap(32 + index, 24, Bitmap.Config.ARGB_8888)
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                lateinit var body: ObservedTextView
                lateinit var images: List<UnikeryDrawable>
                main.onActivity {
                    val scene = it.supportFragmentManager.fragments.filterIsInstance<GalleryCommentsScene>().single()
                    val row = scene.requireView().findViewById<RecyclerView>(R.id.recycler_view).findViewHolderForAdapterPosition(0)!!.itemView
                    assertTrue(row.findViewById<TextView>(R.id.time).text.contains("分钟前"))
                    body = row.findViewById(R.id.comment)
                    val html = files.joinToString("") { file -> "<img src=\"${file.toURI()}\">" }
                    val spans: Spanned = loadHtml(html, body)
                    body.text = spans
                    images = spans.getSpans(0, spans.length, ImageSpan::class.java).map { span -> span.drawable as UnikeryDrawable }
                    assertEquals(2, images.size)
                }
                val deadline = android.os.SystemClock.elapsedRealtime() + 4000
                var ready = false
                while (!ready && android.os.SystemClock.elapsedRealtime() < deadline) {
                    main.onActivity { ready = images.all { image -> image.drawable != null } }
                    if (!ready) Thread.sleep(50)
                }
                assertTrue("Both inline images should load", ready)
                main.onActivity {
                    body.text = loadHtml("text", body)
                    assertTrue(images.all { image -> image.drawable == null })
                    val scene = it.supportFragmentManager.fragments.filterIsInstance<GalleryCommentsScene>().single()
                    val refresh = scene.requireView().findViewById<SwipeRefreshLayout>(R.id.refresh_layout)
                    refresh.isRefreshing = true
                    scene.onRefresh()
                    assertFalse(refresh.isRefreshing)
                    assertEquals(4, scene.requireView().findViewById<RecyclerView>(R.id.recycler_view).adapter!!.itemCount)
                    scene.finish()
                }
                waitForTitle("夏日列车 2")
            }
        } finally {
            files.forEach { it.delete() }
            repeat(3) { dao.load(gid - it)?.let(dao::delete) }
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(oldSite)
            inst.runOnMainSync { ctx.setTestLocales(oldLanguage) }
        }
    }

    private fun capture(name: String) {
        Thread.sleep(650)
        val bitmap = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}

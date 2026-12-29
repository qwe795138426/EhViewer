package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.ConnectivityManager
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.dao.ReadingMark
import com.hippo.ehviewer.ui.MainActivity
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalleryCardsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
    private val gid = -System.nanoTime()
    private val books = List(40) { i ->
        BaseGalleryInfo(
            gid = gid - i, title = if (i % 2 == 0) "夏日列车：沿着海岸线的漫长旅途" else "The Long Journey Home, Vol. 3",
            category = EhUtils.MANGA, simpleLanguage = if (i % 2 == 0) "ZH" else "EN",
            rating = 4.5f, pages = 1024, posted = "2026-08-17 09:15", favoriteSlot = -1,
            uploader = "Long Studio Name", simpleTags = if (i % 2 == 0) arrayOf("artist:Jun") else null,
            favoriteNote = if (i % 2 == 0) "Extra chapter / 番外篇" else null,
        )
    }

    private fun adapter(list: RecyclerView, type: Int) = object : GalleryAdapter(
        LayoutInflater.from(list.context), list.resources, list, type, true,
    ) {
        override fun getItemCount() = books.size
        override fun getDataAt(position: Int) = books[position]
        override fun onItemClick(view: View, position: Int) = Unit
        override fun onItemLongClick(view: View, position: Int) = false
    }

    private fun withPreferences(block: () -> Unit) {
        val keys = listOf("dim_finished_covers", "show_reading_marks", Settings.KEY_THUMB_SHOW_TITLE, "show_gallery_pages")
        val old = keys.associateWith { if (prefs.contains(it)) prefs.getBoolean(it, false) else null }
        try {
            prefs.edit().remove(keys.first()).putBoolean(keys[1], true).putBoolean(keys[2], true).putBoolean(keys[3], true).apply()
            assertFalse(Settings.dimFinishedCovers)
            block()
        } finally {
            val editor = prefs.edit()
            for ((key, value) in old) if (value == null) editor.remove(key) else editor.putBoolean(key, value)
            editor.apply()
        }
    }

    @Test fun narrowCardsAndRecycling() = withPreferences {
        inst.runOnMainSync {
            prefs.edit().putBoolean("dim_finished_covers", true).apply()
            for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
                for (dark in listOf(false, true)) {
                    val config = Configuration().apply {
                        setLocale(locale)
                        fontScale = 1.4f
                        uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                    }
                    val themed = ContextThemeWrapper(ctx.createConfigurationContext(config), R.style.AppTheme)
                    val density = themed.resources.displayMetrics.density
                    val width = (320 * density).toInt()
                    val gap = (4 * density).toInt()
                    val bitmap = Bitmap.createBitmap(width, (850 * density).toInt(), Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(if (dark) Color.rgb(32, 34, 35) else Color.rgb(239, 243, 242))
                    var y = gap
                    for (mode in listOf(GalleryAdapter.TYPE_GRID, GalleryAdapter.TYPE_LIST)) {
                        val grid = mode == GalleryAdapter.TYPE_GRID
                        val list = RecyclerView(themed)
                        val adapter = adapter(list, mode)
                        val w = if (grid) (width - gap * 3) / 2 else width - gap * 2
                        var row = 0
                        repeat(2) { i ->
                            val holder = adapter.onCreateViewHolder(list, mode)
                            adapter.onBindViewHolder(holder, i)
                            holder.bindReadingMark(ReadingMark(gid - i, if (i == 0) 1024 else 52, 1024))
                            assertEquals(if (i == 0) 0.45f else 1f, holder.thumb.alpha, 0.001f)
                            val cover = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
                            Canvas(cover).apply {
                                drawColor(Color.rgb(24, 89, 105))
                                drawCircle(107f, 135f, 67f, Paint().apply { color = Color.rgb(255, 194, 92) })
                                drawRect(0f, 163f, 200f, 300f, Paint().apply { color = Color.rgb(19, 52, 74) })
                            }
                            holder.thumb.setImageBitmap(cover)
                            val card = holder.card
                            card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                            card.layout(0, 0, w, card.measuredHeight)
                            assertTrue(card.isClickable && card.width >= 48 * density && card.height >= 48 * density)
                            assertTrue(holder.title.lineCount in 1..2)
                            assertTrue(holder.title.bottom <= holder.uploader!!.top)
                            assertTrue(holder.rating.width > 0 && holder.rating.right <= holder.pages.left)
                            assertTrue(holder.mark.width <= holder.thumb.width)
                            for (label in listOf(holder.title, holder.uploader, holder.category, holder.pages)) {
                                assertTrue(label.width > 0)
                                assertTrue(ColorUtils.calculateContrast(label.currentTextColor, card.cardBackgroundColor.defaultColor) >= 4.5)
                            }
                            if (!grid && i == 0) assertTrue(holder.uploader.bottom <= holder.note!!.top)
                            canvas.save()
                            canvas.translate((gap + if (grid) i * (gap + w) else 0).toFloat(), y.toFloat())
                            card.draw(canvas)
                            canvas.restore()
                            if (grid) row = maxOf(row, card.height) else y += card.height + gap
                            adapter.onBindViewHolder(holder, 3)
                            holder.bindReadingMark(ReadingMark(gid, 1024, 1024))
                            assertEquals(1f, holder.thumb.alpha, 0f)
                            assertEquals(View.GONE, holder.mark.visibility)
                            cover.recycle()
                        }
                        if (grid) y += row + gap
                    }
                    assertTrue(y <= bitmap.height)
                    val file = File(ctx.cacheDir, "cards-${locale.language}-${if (dark) "dark" else "light"}.png")
                    val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, y)
                    file.outputStream().use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    cropped.recycle()
                    bitmap.recycle()
                }
            }
        }
    }

    @Test fun visibleCardsFollowRoomAndPrivacy() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            withPreferences {
                ActivityScenario.launch(MainActivity::class.java).use { main ->
                    lateinit var list: RecyclerView
                    lateinit var adapter: GalleryAdapter
                    main.onActivity {
                        list = RecyclerView(it)
                        list.itemAnimator = null
                        adapter = adapter(list, GalleryAdapter.TYPE_GRID)
                        // This standalone list is hosted by the activity, not a gallery scene.
                        it.lifecycle.addObserver(adapter.readingBadges)
                        it.addContentView(list, ViewGroup.LayoutParams(-1, -1))
                    }
                    fun await(position: Int, expected: Int?, dim: Boolean) {
                        repeat(80) {
                            var ready = false
                            main.onActivity {
                                val h = list.findViewHolderForAdapterPosition(position) as? GalleryHolder ?: return@onActivity
                                val badge = if (expected == null) h.mark.visibility == View.GONE else
                                    h.mark.isShown && h.mark.text == it.getString(expected)
                                ready = badge && h.thumb.alpha == (if (dim) 0.45f else 1f) && h.markGid == gid - position
                            }
                            if (ready) return
                            Thread.sleep(50)
                        }
                        fail("Card $position did not reach label $expected, dim=$dim")
                    }
                    fun toggle(key: String, enabled: Boolean) = main.onActivity {
                        prefs.edit().putBoolean(key, enabled).apply()
                        adapter.refreshMarks()
                    }
                    EhDB.history.save(books[0], 1024, 1024)
                    await(0, R.string.reading_finished, false)
                    toggle("dim_finished_covers", true)
                    await(0, R.string.reading_finished, true)
                    toggle(Settings.KEY_THUMB_SHOW_TITLE, false)
                    await(0, null, false)
                    toggle(Settings.KEY_THUMB_SHOW_TITLE, true)
                    await(0, R.string.reading_finished, true)
                    for (type in listOf(GalleryAdapter.TYPE_GRID, GalleryAdapter.TYPE_LIST)) {
                        main.onActivity { adapter.type = type }
                        await(0, R.string.reading_finished, true)
                        toggle("show_reading_marks", false)
                        await(0, null, false)
                        toggle("show_reading_marks", true)
                        await(0, R.string.reading_finished, true)
                        main.onActivity { list.scrollToPosition(35) }
                        await(35, null, false)
                        main.onActivity { list.scrollToPosition(0) }
                        await(0, R.string.reading_finished, true)
                        EhDB.history.reset(listOf(gid))
                        await(0, R.string.reading_visited, false)
                        EhDB.history.save(books[0], 1024, 1024)
                        await(0, R.string.reading_finished, true)
                    }
                    toggle("dim_finished_covers", false)
                    await(0, R.string.reading_finished, false)
                    EhDB.history.delete(gid)
                    await(0, null, false)
                }
            }
        } finally {
            EhDB.history.delete(gid)
            EhDB.history.drain()
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
        }
    }
}

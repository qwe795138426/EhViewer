package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.dao.ReadingMark
import com.hippo.ehviewer.download.DownloadManager
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalleryCardMetadataTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(inst.targetContext)
    private val book = BaseGalleryInfo(
        gid = -42L, title = "海边列车 / The Long Journey Home ".repeat(10),
        simpleTags = arrayOf("artist:${"Long Studio Name ".repeat(10)}"), simpleLanguage = "ZH",
        category = EhUtils.DOUJINSHI, rating = 4.5f, pages = 1024, posted = "2026-08-17 09:15",
        favoriteSlot = -1, favoriteNote = "Special edition ".repeat(12),
    )

    private fun cards(check: (GalleryAdapter, GalleryHolder) -> Unit) = inst.runOnMainSync {
        val flags = listOf(Settings.KEY_THUMB_SHOW_TITLE, "show_gallery_pages", "show_reading_marks", "dim_finished_covers")
        val old = prefs.all
        try {
            prefs.edit().apply {
                flags.forEach { putBoolean(it, true) }
                putInt(Settings.KEY_LIST_THUMB_SIZE, 40)
            }.apply()
            for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
                val config = Configuration().apply { setLocale(locale); fontScale = 1.4f }
                val context = ContextThemeWrapper(inst.targetContext.createConfigurationContext(config), R.style.AppTheme)
                for (mode in listOf(GalleryAdapter.TYPE_GRID, GalleryAdapter.TYPE_LIST)) {
                    prefs.edit().putBoolean(Settings.KEY_THUMB_SHOW_TITLE, true).putBoolean("show_reading_marks", true).apply()
                    val list = RecyclerView(context)
                    val adapter = object : GalleryAdapter(LayoutInflater.from(context), context.resources, list, mode, true) {
                        override fun getItemCount() = 2
                        override fun getDataAt(position: Int) = book.takeIf { position == 0 }
                        override fun onItemClick(view: View, position: Int) = Unit
                        override fun onItemLongClick(view: View, position: Int) = false
                    }
                    val holder = adapter.onCreateViewHolder(list, mode)
                    adapter.onBindViewHolder(holder, 0)
                    check(adapter, holder)
                }
            }
        } finally {
            val editor = prefs.edit()
            for (key in flags + Settings.KEY_LIST_THUMB_SIZE) {
                when (val value = old[key]) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    else -> editor.remove(key)
                }
            }
            editor.apply()
        }
    }

    private fun GalleryHolder.place(widthDp: Int) {
        val width = (widthDp * card.resources.displayMetrics.density).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, width, card.measuredHeight)
    }

    @Test fun longCreditsAndNotesLeaveRoomForMetadata() = cards { adapter, holder ->
        val grid = adapter.type == GalleryAdapter.TYPE_GRID
        holder.bindReadingMark(ReadingMark(book.gid, 763, 1024))
        holder.place(if (grid) 154 else 306)
        assertEquals(2, holder.title.lineCount)
        val credit = requireNotNull(holder.uploader)
        assertEquals(1, credit.lineCount)
        assertTrue(credit.layout.getEllipsisCount(0) > 0)
        assertEquals(0, holder.category.layout.getEllipsisCount(0))
        assertEquals(0, holder.pages.layout.getEllipsisCount(0))
        assertTrue(holder.rating.width > 0 && holder.rating.right <= holder.pages.left)
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also { holder.card.offsetDescendantRectToMyCoords(view, it) }
        val cover = bounds(holder.thumb)
        for (label in listOf(holder.mark, holder.simpleLanguage, holder.readingProgress)) {
            assertTrue(label.visibility == View.VISIBLE && label.width > 0 && label.height > 0)
            assertTrue(cover.contains(bounds(label)))
        }
        assertTrue(bounds(holder.mark).bottom <= bounds(holder.simpleLanguage).top)
        assertTrue(bounds(holder.simpleLanguage).bottom <= bounds(holder.readingProgress).top)
        assertEquals(holder.thumb.width, holder.readingProgress.width)
        if (grid) {
            holder.pages.text = holder.card.resources.getString(R.string.gallery_pages_short, 123456789)
            holder.place(104)
            assertTrue(holder.rating.width >= holder.card.width / 4 && holder.rating.right <= holder.pages.left)
        } else {
            val posted = requireNotNull(holder.posted)
            assertTrue(holder.category.right <= posted.left)
            assertEquals(book.posted, posted.text.toString())
            assertTrue(posted.lineCount in 1..2 && posted.layout.getEllipsisCount(posted.lineCount - 1) == 0)
            assertEquals(1, requireNotNull(holder.note).lineCount)
            assertEquals(View.VISIBLE, requireNotNull(holder.favourited).visibility)
        }
    }

    @Test fun progressOnlyForCurrentPartlyReadBook() = cards { adapter, holder ->
        val reading = ReadingMark(book.gid, 257, 1024)
        holder.bindReadingMark(reading)
        assertEquals(View.VISIBLE, holder.readingProgress.visibility)
        assertEquals(257, holder.readingProgress.progress)
        assertEquals(1024, holder.readingProgress.max)
        for (mark in listOf(reading.copy(total = 0), reading.copy(page = 0), reading.copy(page = 1024))) {
            holder.bindReadingMark(mark)
            assertEquals(View.VISIBLE, holder.mark.visibility)
            assertEquals(View.GONE, holder.readingProgress.visibility)
            assertEquals(0, holder.readingProgress.progress)
        }
        assertEquals(0.45f, holder.thumb.alpha, 0f)
        holder.bindReadingMark(reading.copy(gid = -43L))
        assertEquals(1f, holder.thumb.alpha, 0f)
        assertEquals(View.GONE, holder.mark.visibility)
        assertEquals(View.GONE, holder.readingProgress.visibility)
        holder.bindReadingMark(reading)
        prefs.edit().putBoolean("show_reading_marks", false).apply()
        holder.bindReadingMark(reading)
        assertEquals(View.GONE, holder.mark.visibility)
        assertEquals(View.GONE, holder.readingProgress.visibility)
    }

    @Test fun cachedDownloadBadgeIsRecheckedWithoutRebinding() = cards { adapter, holder ->
        if (adapter.type == GalleryAdapter.TYPE_GRID) {
            assertNull(holder.downloaded)
            return@cards
        }
        val icon = requireNotNull(holder.downloaded)
        val listed = DownloadManager.containDownloadInfo(book.gid)
        val expected = if (listed) View.VISIBLE else View.GONE
        assertEquals(expected, icon.visibility)
        assertEquals(icon.resources.getString(R.string.added_to_download_list), icon.contentDescription)
        // Simulate a stale cached icon without changing any download records.
        icon.visibility = if (listed) View.GONE else View.VISIBLE
        adapter.onViewAttachedToWindow(holder)
        assertEquals(expected, icon.visibility)
        adapter.onViewDetachedFromWindow(holder)
        icon.visibility = View.VISIBLE
        adapter.onBindViewHolder(holder, 1)
        assertEquals(View.GONE, icon.visibility)
    }

    @Test fun placeholderAndCoverOnlyDoNotRetainBookData() = cards { adapter, holder ->
        val reading = ReadingMark(book.gid, 257, 1024)
        val details = listOfNotNull(holder.title, holder.uploader, holder.note, holder.category, holder.posted,
            holder.pages, holder.rating, holder.simpleLanguage, holder.favourited, holder.mark, holder.readingProgress)
        holder.bindReadingMark(reading)
        adapter.onBindViewHolder(holder, 1)
        assertNull(holder.thumb.transitionName)
        assertTrue(details.all { it.visibility == View.GONE })
        prefs.edit().putBoolean(Settings.KEY_THUMB_SHOW_TITLE, false).apply()
        adapter.onBindViewHolder(holder, 0)
        holder.bindReadingMark(reading)
        if (adapter.type == GalleryAdapter.TYPE_GRID) {
            assertTrue(details.all { it.visibility == View.GONE })
            holder.place(154)
            assertEquals(holder.thumb.height, holder.card.height)
            prefs.edit().putBoolean(Settings.KEY_THUMB_SHOW_TITLE, true).apply()
            adapter.onBindViewHolder(holder, 0)
            holder.bindReadingMark(reading)
        }
        assertTrue(details.all { it.visibility == View.VISIBLE })
        assertEquals(book.title, holder.title.text.toString())
        assertEquals(book.rating, holder.rating.rating, 0f)
    }
}

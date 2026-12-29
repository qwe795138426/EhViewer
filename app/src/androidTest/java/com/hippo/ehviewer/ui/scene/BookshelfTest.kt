package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.widget.SearchBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookshelfTest {
    @Test fun excludeTagKeepsEarlierFilters() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
            val bar = SearchBar(context)
            bar.setText("l:english$ a:ju")
            bar.TagSuggestion(null, "a:jun smith").insert(exclude = true)
            assertEquals("l:english$ -a:\"jun smith$\" ", bar.getEditText().text.toString())
            bar.setText("-ch")
            bar.TagSuggestion(null, "character:").onClick()
            assertEquals("-character:", bar.getEditText().text.toString())
            bar.TagSuggestion(null, "c:jun").onClick()
            assertEquals("-c:jun$ ", bar.getEditText().text.toString())
        }
    }

    @Test fun normalScreen() = checkLayout(392, 1f)

    @Test fun narrowScreenLargeText() = checkLayout(320, 1.4f)

    private fun checkLayout(widthDp: Int, scale: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val config = Configuration().apply { fontScale = scale }
            val context = ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.AppTheme)
            val inflater = LayoutInflater.from(context)
            val list = RecyclerView(context)
            val sample = BaseGalleryInfo(
                title = "The Long Journey Home: A Story in Twelve Volumes, Vol. 3",
                simpleTags = arrayOf("artist:Jun"), uploader = "Lin", pages = 1024, category = EhUtils.MANGA,
            )
            val adapter = object : GalleryAdapter(inflater, context.resources, list, GalleryAdapter.TYPE_GRID, true) {
                override fun getItemCount() = 1
                override fun getDataAt(position: Int) = sample
                override fun onItemClick(view: View, position: Int) = Unit
                override fun onItemLongClick(view: View, position: Int) = false
            }
            val holder = adapter.onCreateViewHolder(list, GalleryAdapter.TYPE_GRID)
            adapter.onBindViewHolder(holder, 0)
            val density = context.resources.displayMetrics.density
            val width = (widthDp * density).toInt()
            holder.itemView.place(width / 2 - (8 * density).toInt())
            val credit = requireNotNull(holder.uploader)
            assertEquals(context.getString(R.string.artist_credit, "Jun"), credit.text.toString())
            assertTrue(holder.title.bottom <= credit.top)
            assertTrue(credit.bottom <= holder.category.top)
            assertTrue(holder.category.bottom <= holder.pages.top)
            assertTrue(holder.rating.right <= holder.pages.left)
            sample.simpleTags = null
            adapter.onBindViewHolder(holder, 0)
            assertEquals(context.getString(R.string.upload_credit, "Lin"), credit.text.toString())
            sample.uploader = null
            adapter.onBindViewHolder(holder, 0)
            assertEquals(View.GONE, credit.visibility)
            val actions = inflater.inflate(R.layout.gallery_detail_actions, list, false)
            actions.findViewById<TextView>(R.id.torrent).text = context.getString(R.string.torrent_count, 123)
            actions.place(width)
            for (id in listOf(R.id.heart_group, R.id.open_comments, R.id.share, R.id.torrent, R.id.archive, R.id.similar)) {
                val button = actions.findViewById<View>(id)
                assertTrue(button.width >= 48 * density && button.height >= 48 * density)
                assertTrue(button.left >= 0 && button.right <= width)
            }
        }
    }

    private fun View.place(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }
}

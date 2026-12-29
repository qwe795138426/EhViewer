package com.hippo.ehviewer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.widget.SeekBar
import android.widget.TextView
import android.view.View
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.ChipGroup
import com.google.android.material.navigation.NavigationView
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.ui.scene.GalleryListScene
import com.hippo.ehviewer.ui.scene.HistoryScene
import com.hippo.ehviewer.ui.scene.tagQuery
import com.hippo.ehviewer.widget.GalleryInfoContentHelper
import com.hippo.ehviewer.widget.QuickFilters
import com.hippo.glgallery.GalleryView
import com.hippo.widget.ContentLayout
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class FrontendTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun offline() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
    }

    @Test fun navigationAndFilterRequests() {
        offline()
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                main.onActivity { activity ->
                    val nav = activity.findViewById<NavigationView>(R.id.nav_view)
                    assertEquals(R.id.nav_homepage, nav.checkedItem?.itemId)
                    assertEquals(R.id.nav_history, nav.menu.getItem(1).itemId)
                    assertTrue(nav.menu.performIdentifierAction(R.id.nav_history, 0))
                }
                inst.waitForIdleSync()
                main.onActivity { activity ->
                    val nav = activity.findViewById<NavigationView>(R.id.nav_view)
                    assertEquals(R.id.nav_history, nav.checkedItem?.itemId)
                    assertTrue(nav.checkedItem!!.actionView!!.isVisible)
                    assertFalse(nav.menu.findItem(R.id.nav_homepage).actionView!!.isVisible)
                    activity.supportFragmentManager.fragments.filterIsInstance<HistoryScene>().single().onBackPressed()
                }
                inst.waitForIdleSync()
                main.onActivity { activity ->
                    val nav = activity.findViewById<NavigationView>(R.id.nav_view)
                    assertEquals(R.id.nav_homepage, nav.checkedItem?.itemId)
                    val scene = activity.supportFragmentManager.fragments.filterIsInstance<GalleryListScene>().single()
                    fun field(name: String) = scene.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(scene)
                    val helper = field("mHelper") as GalleryInfoContentHelper
                    val task = ContentLayout.ContentHelper::class.java.getDeclaredField("mCurrentTaskId").apply { isAccessible = true }
                    fun query() = field("mUrlBuilder") as ListUrlBuilder
                    fun panel() = (field("filters") as QuickFilters).panel
                    val bar = activity.findViewById<View>(R.id.active_filters)
                    val summary = activity.findViewById<TextView>(R.id.filter_summary)
                    val list = activity.findViewById<ContentLayout>(R.id.content_layout).recyclerView
                    val shortcuts = activity.findViewById<View>(R.id.browse_sources)
                    assertTrue(shortcuts.isVisible)
                    assertTrue(activity.findViewById<View>(R.id.source_latest).isSelected)
                    val initialPadding = list.paddingTop
                    val slot = activity.resources.getDimensionPixelSize(R.dimen.filter_summary_height)
                    val current = task.getInt(helper)
                    assertTrue(activity.findViewById<View>(R.id.source_latest).performClick())
                    assertEquals(current, task.getInt(helper))
                    query().mode = ListUrlBuilder.MODE_SUBSCRIPTION
                    scene.onApplySearch("travel")
                    assertFalse(shortcuts.isVisible)
                    val base = list.paddingTop
                    assertEquals(initialPadding - slot, base)
                    assertFalse(bar.isVisible)
                    var id = task.getInt(helper)
                    activity.findViewById<View>(R.id.search_action).performClick()
                    panel().findViewById<ChipGroup>(R.id.quick_rating).getChildAt(3).performClick()
                    panel().findViewById<View>(R.id.quick_apply).performClick()
                    assertEquals(++id, task.getInt(helper))
                    assertTrue(bar.isVisible && summary.text.contains("≥4★"))
                    assertEquals(base + slot, list.paddingTop)
                    assertFalse(shortcuts.isVisible)
                    helper.goTo("8321", true)
                    assertEquals(++id, task.getInt(helper))
                    assertTrue(query().build().contains("next=8321"))
                    summary.performClick()
                    panel().findViewById<View>(R.id.quick_apply).performClick()
                    assertEquals(id, task.getInt(helper))
                    assertTrue(query().build().contains("next=8321"))
                    summary.performClick()
                    panel().findViewById<ChipGroup>(R.id.quick_pages).getChildAt(1).performClick()
                    panel().findViewById<View>(R.id.quick_apply).performClick()
                    assertEquals(++id, task.getInt(helper))
                    assertFalse(query().build().contains("next="))
                    assertTrue(summary.text.contains("40"))
                    helper.goTo("666", false)
                    assertEquals(++id, task.getInt(helper))
                    assertTrue(query().build().contains("prev=666"))
                    activity.findViewById<View>(R.id.clear_filters).performClick()
                    assertEquals(++id, task.getInt(helper))
                    assertFalse(bar.isVisible || query().hasFilters || query().build().contains("prev="))
                    assertEquals("travel", query().keyword)
                    assertEquals(ListUrlBuilder.MODE_SUBSCRIPTION, query().mode)
                    assertEquals(base, list.paddingTop)
                }
            }
        } finally {
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
        }
    }

    @Test fun exactTagSearch() {
        assertEquals("artist:\"summer holiday$\"", tagQuery("artist:summer holiday", false).keyword)
        assertEquals("-artist:\"summer holiday$\"", tagQuery("artist:summer holiday", true).keyword)
        assertEquals("-other:旅行$", tagQuery("other:旅行", true).keyword)
        assertTrue(tagQuery("other:旅行", false).supportsFilters)
    }

    @Test fun readerRecreation() {
        offline()
        val archive = File.createTempFile("layout", ".cbz", ctx.externalCacheDir)
        val guide = Settings.guideGallery
        val direction = Settings.readingDirection
        val spread = Settings.doublePageMode
        try {
            Settings.putGuideGallery(false)
            Settings.putReadingDirection(1)
            Settings.putDoublePageMode(0)
            ZipOutputStream(archive.outputStream()).use { zip ->
                val bitmap = Bitmap.createBitmap(300, 620, Bitmap.Config.ARGB_8888)
                repeat(9) {
                    zip.putNextEntry(ZipEntry("$it.png"))
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                    zip.closeEntry()
                }
                bitmap.recycle()
            }
            val intent = Intent(ctx, GalleryActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", archive)
            }
            ActivityScenario.launch<GalleryActivity>(intent).use { reader ->
                fun await(index: Int) {
                    repeat(100) {
                        var ready = false
                        reader.onActivity {
                            val bar = it.findViewById<SeekBar>(R.id.seek_bar)
                            ready = bar.max == 8 && bar.progress == index
                        }
                        if (ready) return
                        Thread.sleep(50)
                    }
                    fail("Page $index not restored")
                }
                await(0)
                reader.onActivity {
                    val bar = it.findViewById<SeekBar>(R.id.seek_bar)
                    it.onStartTrackingTouch(bar)
                    bar.progress = 4
                    it.onStopTrackingTouch(bar)
                }
                await(4)
                reader.onActivity { activity ->
                    val menu = activity.showReadingMenu()
                    menu.findViewById<ChipGroup>(R.id.reading_direction)!!.getChildAt(2).performClick()
                    menu.getButton(-1).performClick()
                }
                inst.waitForIdleSync()
                assertEquals(GalleryView.LAYOUT_TOP_TO_BOTTOM, Settings.readingDirection)
                Thread.sleep(350)
                await(4)
                reader.onActivity { activity ->
                    val menu = activity.showReadingMenu()
                    val directions = menu.findViewById<ChipGroup>(R.id.reading_direction)!!
                    val doubles = menu.findViewById<ChipGroup>(R.id.double_page)!!
                    assertEquals(directions.getChildAt(2).id, directions.checkedChipId)
                    assertFalse(menu.findViewById<View>(R.id.double_options)!!.isVisible)
                    directions.getChildAt(0).performClick()
                    doubles.getChildAt(1).performClick()
                    assertTrue(menu.findViewById<View>(R.id.double_options)!!.isVisible)
                    assertEquals(doubles.getChildAt(1).id, doubles.checkedChipId)
                    menu.getButton(-1).performClick()
                }
                inst.waitForIdleSync()
                assertEquals(GalleryView.LAYOUT_LEFT_TO_RIGHT, Settings.readingDirection)
                assertEquals(1, Settings.doublePageMode)
                Thread.sleep(350)
                await(4)
                reader.recreate()
                await(4)
                reader.onActivity {
                    val menu = it.showReadingMenu()
                    val doubles = menu.findViewById<ChipGroup>(R.id.double_page)!!
                    assertEquals(doubles.getChildAt(1).id, doubles.checkedChipId)
                    doubles.getChildAt(0).performClick()
                    menu.getButton(-2).performClick()
                    assertEquals(1, Settings.doublePageMode)
                }
            }
        } finally {
            Settings.putGuideGallery(guide)
            Settings.putReadingDirection(direction)
            Settings.putDoublePageMode(spread)
            archive.delete()
        }
    }
    @Test fun narrowViews() {
        offline()
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                host.onActivity { activity ->
                    for (chinese in listOf(false, true)) for (dark in listOf(false, true)) {
                        FrontendSnapshot(activity, chinese, dark).capture()
                    }
                }
            }
        } finally {
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
        }
    }
}

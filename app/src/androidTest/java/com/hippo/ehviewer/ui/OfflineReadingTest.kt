package com.hippo.ehviewer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.ConnectivityManager
import android.view.View
import android.widget.SeekBar
import com.hippo.ehviewer.setTestLocales
import com.hippo.ehviewer.testLocales
import androidx.core.content.FileProvider
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.ChipGroup
import android.widget.TextView
import androidx.core.view.descendants
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.data.GalleryTagGroup
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.ehviewer.spider.saveToCache
import com.hippo.glgallery.GalleryView
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.scene.GalleryDetailScene
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.ui.scene.GalleryListScene
import com.hippo.ehviewer.widget.GalleryInfoContentHelper
import com.hippo.ehviewer.widget.QuickFilters
import com.hippo.widget.ContentLayout
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineReadingTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    @Test fun returnToScrolledResults() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val archive = File.createTempFile("test-reader", ".cbz", ctx.externalCacheDir)
        val presetName = "高分短篇"
        val firstGid = -System.nanoTime()
        val presetFile = ctx.getSharedPreferences("filter_presets", 0)
        check(!presetFile.contains(presetName))
        val previous = ctx.testLocales()
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        val guide = Settings.guideGallery
        val direction = Settings.readingDirection
        val spread = Settings.doublePageMode
        var detailGid = 0L
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            Settings.putGuideGallery(false)
            Settings.putReadingDirection(GalleryView.LAYOUT_RIGHT_TO_LEFT)
            Settings.putDoublePageMode(0)
            inst.runOnMainSync { ctx.setTestLocales(LocaleListCompat.forLanguageTags("zh-CN")) }
            ZipOutputStream(archive.outputStream()).use { zip ->
                val page = Bitmap.createBitmap(600, 960, Bitmap.Config.ARGB_8888)
                val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 96f }
                for (i in 1..12) {
                    val canvas = Canvas(page)
                    canvas.drawColor(Color.WHITE)
                    canvas.drawText("$i / 12", 150f, 480f, ink)
                    zip.putNextEntry(ZipEntry("$i.png"))
                    page.compress(Bitmap.CompressFormat.PNG, 100, zip)
                    zip.closeEntry()
                }
                page.recycle()
            }
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                lateinit var sheet: QuickFilters
                lateinit var chip: com.google.android.material.chip.Chip
                lateinit var scene: GalleryListScene
                main.onActivity { activity ->
                    scene = activity.supportFragmentManager.fragments.filterIsInstance<GalleryListScene>().single()
                    scene.onApplySearch("旅行")
                    activity.findViewById<View>(R.id.search_action).performClick()
                    sheet = scene.field("filters") as QuickFilters
                    sheet.panel.findViewById<ChipGroup>(R.id.quick_category).getChildAt(1).performClick()
                    sheet.panel.findViewById<ChipGroup>(R.id.quick_rating).getChildAt(3).performClick()
                    sheet.panel.findViewById<ChipGroup>(R.id.quick_pages).getChildAt(1).performClick()
                    assertTrue(sheet.panel.findViewById<View>(R.id.save_preset).performClick())
                    val dialog = sheet.dialog()
                    dialog.findViewById<android.widget.EditText>(R.id.edit_text)!!.setText(presetName)
                    dialog.getButton(-1).performClick()
                    assertTrue(presetFile.contains(presetName))
                    sheet.panel.findViewById<View>(R.id.quick_reset).performClick()
                    assertFalse(sheet.selection().hasFilters)
                    val group = sheet.panel.findViewById<ChipGroup>(R.id.filter_presets)
                    chip = (0 until group.childCount).map { group.getChildAt(it) as com.google.android.material.chip.Chip }
                        .single { it.text.toString() == presetName }
                    chip.performClick()
                    assertEquals(4, sheet.selection().minRating)
                }
                capture("filters")
                main.onActivity {
                    assertTrue(chip.performCloseIconClick())
                    sheet.dialog().getButton(-1).performClick()
                }
                inst.waitForIdleSync()
                main.onActivity {
                    assertFalse(presetFile.contains(presetName))
                    sheet.panel.findViewById<View>(R.id.quick_apply).performClick()
                }
                main.onActivity {
                    val helper = scene.field("mHelper") as GalleryInfoContentHelper
                    val data = List(60) { i -> BaseGalleryInfo(gid = firstGid - i, token = "offline", title = "旅行 ${i + 1}",
                        pages = 12, rating = 4.5f, category = EhUtils.MANGA, thumbWidth = 600, thumbHeight = 960) }
                    val id = ContentLayout.ContentHelper::class.java.getDeclaredField("mCurrentTaskId")
                    id.isAccessible = true
                    helper.onGetPageData(id.getInt(helper), 1, 1, null, null, data)
                }
                inst.waitForIdleSync()
                fun anchor(): Pair<Int, Int> {
                    val list = scene.requireView().findViewById<ContentLayout>(R.id.content_layout).recyclerView
                    val first = (0 until list.childCount).map { list.getChildAt(it) }.first { it.bottom > 0 }
                    return list.getChildAdapterPosition(first) to first.top
                }
                main.onActivity { it.findViewById<ContentLayout>(R.id.content_layout).recyclerView.scrollBy(0, 4100) }
                var before = 0 to 0
                main.onActivity {
                    before = anchor()
                    assertTrue(before.first > 0)
                }
                val intent = Intent(ctx, GalleryActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", archive)
                }
                // A second ActivityScenario would clear the task containing our search results.
                val monitor = inst.addMonitor(GalleryActivity::class.java.name, null, false)
                main.onActivity { it.startActivity(intent) }
                val reader = inst.waitForMonitorWithTimeout(monitor, 5000) as GalleryActivity
                try {
                    await { reader.withBar { it.max == 11 } }
                    inst.runOnMainSync { reader.onTapSliderArea() }
                    inst.runOnMainSync {
                        val activity = reader
                        val bar = activity.findViewById<SeekBar>(R.id.seek_bar)
                        activity.onStartTrackingTouch(bar)
                        bar.progress = 7
                        activity.onStopTrackingTouch(bar)
                    }
                    await {
                        reader.withBar { it.progress == 7 && it.rootView.findViewById<View>(R.id.reader_return).isClickable }
                    }
                    capture("reader")
                    inst.runOnMainSync {
                        val menu = reader.showReadingMenu()
                        val choices = menu.findViewById<ChipGroup>(R.id.reading_direction)!!
                        assertEquals(choices.getChildAt(1).id, choices.checkedChipId)
                        choices.getChildAt(0).performClick()
                        menu.findViewById<ChipGroup>(R.id.double_page)!!.getChildAt(2).performClick()
                        menu.getButton(-1).performClick()
                    }
                    inst.waitForIdleSync()
                    assertEquals(GalleryView.LAYOUT_LEFT_TO_RIGHT, Settings.readingDirection)
                    assertEquals(2, Settings.doublePageMode)
                    inst.runOnMainSync {
                        val menu = reader.showReadingMenu()
                        val choices = menu.findViewById<ChipGroup>(R.id.reading_direction)!!
                        assertEquals(choices.getChildAt(0).id, choices.checkedChipId)
                        menu.dismiss()
                    }
                    assertTrue(reader.withBar { it.progress == 7 })
                    inst.runOnMainSync { assertTrue(reader.findViewById<View>(R.id.reader_return).performClick()) }
                    await { reader.withBar { it.progress == 0 } }
                } finally {
                    inst.runOnMainSync { reader.finish() }
                }
                await { main.state == androidx.lifecycle.Lifecycle.State.RESUMED }
                main.onActivity {
                    assertEquals(before, anchor())
                    val query = scene.field("mUrlBuilder") as ListUrlBuilder
                    assertEquals("旅行", query.keyword)
                    assertEquals(4, query.minRating)
                    assertEquals(40, query.pageTo)
                    assertEquals(EhUtils.MANGA, query.category)
                    val list = it.findViewById<ContentLayout>(R.id.content_layout).recyclerView
                    detailGid = firstGid - before.first
                    val info = BaseGalleryInfo(gid = detailGid, token = "offline", title = "旅行", pages = 12, category = EhUtils.MANGA)
                    EhApplication.galleryDetailCache.put(detailGid, GalleryDetail(info, tags = arrayOf(
                        GalleryTagGroup(arrayListOf("summer holiday"), "other"),
                    )))
                    SpiderInfo(detailGid, "offline", 12, startPage = 7).saveToCache().getOrThrow()
                    scene.onItemClick(list.findViewHolderForAdapterPosition(before.first)!!.itemView, before.first)
                }
                await {
                    var ready = false
                    main.onActivity { activity ->
                        val read = activity.findViewById<TextView>(R.id.read)
                        ready = read?.text?.contains("8 / 12") == true && read.contentDescription?.contains("8") == true
                    }
                    ready
                }
                main.onActivity { activity ->
                    assertTrue(!activity.findViewById<View>(R.id.archive).isEnabled)
                    assertTrue(!activity.findViewById<View>(R.id.torrent).isEnabled)
                    assertTrue(activity.findViewById<View>(R.id.share).isEnabled)
                    android.util.Log.i("OperationSafety", "cached detail: missing archive/torrent disabled, valid share enabled")
                    val tags = activity.findViewById<android.widget.LinearLayout>(R.id.tags)
                    val tag = tags.descendants.single { it.getTag(R.id.tag) == "other:summer holiday" }
                    assertTrue(tag.isClickable && tag.isLongClickable && tag.isFocusable)
                    assertTrue(tag.contentDescription.isNotBlank())
                }
                capture("detail-live")
                main.onActivity { activity ->
                    val tags = activity.findViewById<android.widget.LinearLayout>(R.id.tags)
                    assertTrue(tags.descendants.single { it.getTag(R.id.tag) == "other:summer holiday" }.performLongClick())
                }
                capture("frontend-tag-menu")
                await {
                    val window = inst.uiAutomation.rootInActiveWindow ?: return@await false
                    listOf(R.string.tag_include, R.string.tag_exclude, R.string.add_filter, android.R.string.copy).all {
                        window.findAccessibilityNodeInfosByText(reader.getString(it)).isNotEmpty()
                    }
                }
                inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                inst.waitForIdleSync()
                main.onActivity {
                    it.supportFragmentManager.fragments.filterIsInstance<GalleryDetailScene>().single().onBackPressed()
                }
                await {
                    var ready = false
                    main.onActivity { activity ->
                        val list = activity.findViewById<ContentLayout>(R.id.content_layout)?.recyclerView
                        val holder = list?.findViewHolderForAdapterPosition(before.first)
                        ready = holder?.itemView?.findViewById<View>(R.id.reading_mark)?.isShown == true
                    }
                    ready
                }
                inst.waitForIdleSync()
                main.onActivity {
                    assertEquals(before, anchor())
                    assertEquals("旅行", (scene.field("mUrlBuilder") as ListUrlBuilder).keyword)
                }
            }
        } finally {
            val dao = com.hippo.ehviewer.EhApplication.ehDatabase.historyDao()
            repeat(60) { dao.load(firstGid - it)?.let(dao::delete) }
            archive.delete()
            EhApplication.galleryDetailCache.remove(detailGid)
            Settings.putReadingDirection(direction)
            Settings.putDoublePageMode(spread)
            presetFile.edit().remove(presetName).apply()
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
            Settings.putGuideGallery(guide)
            inst.runOnMainSync { ctx.setTestLocales(previous) }
        }
    }

    private fun QuickFilters.dialog() = javaClass.getDeclaredField("editing").apply { isAccessible = true }
        .get(this) as androidx.appcompat.app.AlertDialog

    private fun GalleryListScene.field(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

    private fun GalleryActivity.withBar(check: (SeekBar) -> Boolean): Boolean {
        var passed = false
        inst.runOnMainSync { passed = check(findViewById(R.id.seek_bar)) }
        return passed
    }

    private fun await(check: () -> Boolean) {
        repeat(60) {
            if (check()) return
            Thread.sleep(50)
        }
        fail("Reader did not reach the requested state")
    }

    private fun capture(name: String) {
        Thread.sleep(750)
        val bitmap = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}

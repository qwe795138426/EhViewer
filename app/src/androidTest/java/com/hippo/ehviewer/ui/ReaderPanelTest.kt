package com.hippo.ehviewer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.descendants
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import com.hippo.app.CheckBoxDialogBuilder
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.widget.ReaderOption
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderPanelTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun withBook(block: (GalleryActivity) -> Unit) {
        assumeTrue(Build.VERSION.SDK_INT >= 29 && InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val cbz = File.createTempFile("reader-panel", ".cbz", ctx.externalCacheDir)
        val guide = Settings.guideGallery
        val direction = Settings.readingDirection
        try {
            Settings.putGuideGallery(false)
            Settings.putReadingDirection(0)
            ZipOutputStream(cbz.outputStream()).use { zip ->
                val bitmap = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
                repeat(3) {
                    zip.putNextEntry(ZipEntry("$it.png"))
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                    zip.closeEntry()
                }
                bitmap.recycle()
            }
            val intent = Intent(ctx, GalleryActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", cbz)
            }
            ActivityScenario.launch<GalleryActivity>(intent).use { scenario ->
                lateinit var activity: GalleryActivity
                scenario.onActivity { activity = it }
                waitUntil { activity.findViewById<SeekBar>(R.id.seek_bar).max == 2 }
                block(activity)
            }
        } finally {
            Settings.putGuideGallery(guide)
            Settings.putReadingDirection(direction)
            cbz.delete()
        }
    }

    private fun ui(block: () -> Unit) = inst.runOnMainSync(block)

    private fun waitUntil(condition: () -> Boolean) {
        repeat(120) {
            var ready = false
            ui { ready = condition() }
            if (ready) return
            Thread.sleep(50)
        }
        fail("Window or view did not become ready")
    }

    private fun snapshot(name: String) {
        inst.waitForIdleSync()
        Thread.sleep(360)
        repeat(3) {
            val bitmap = inst.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                File(ctx.cacheDir, "panel-$name.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                bitmap.recycle()
                return
            }
            Thread.sleep(150)
        }
        fail("No screenshot for $name")
    }

    @Test fun sectionsAndSelectionAreDrafts() = withBook { activity ->
        val before = listOf(Settings.pageScaling, Settings.pageInterval, Settings.screenLightness,
            Settings.turnPageInterval, Settings.volumePageInterval, Settings.volumePage, Settings.customScreenLightness)
        lateinit var dialog: AlertDialog
        fun <T : View> get(id: Int) = dialog.findViewById<T>(id)!!
        fun tab(i: Int) = get<TabLayout>(R.id.reader_sections).getTabAt(i)!!.select()
        ui { dialog = activity.showReadingMenu() }
        waitUntil { dialog.window!!.decorView.hasWindowFocus() }
        snapshot("layout")
        ui {
            val root = dialog.window!!.decorView as ViewGroup
            assertEquals(10, root.descendants.filterIsInstance<MaterialSwitch>().count())
            assertEquals(4, root.descendants.filterIsInstance<Slider>().count())
            assertEquals(4, root.descendants.filterIsInstance<ReaderOption>().count())
            get<Slider>(R.id.page_interval).value = 18f
            assertTrue(get<TextView>(R.id.page_interval_value).text.contains("18"))
            assertTrue(get<ReaderOption>(R.id.page_scaling).performClick())
        }
        fun options() = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
            .firstOrNull { it.hasWindowFocus() }?.descendants?.filterIsInstance<ListView>()?.firstOrNull()
        waitUntil { options()?.childCount == 5 }
        snapshot("scale")
        val next = if (Settings.pageScaling == 0) 1 else 0
        ui {
            val list = options()!!
            assertTrue(list.performItemClick(list.getChildAt(next), next, list.getItemIdAtPosition(next)))
        }
        waitUntil { dialog.window!!.decorView.hasWindowFocus() }
        ui {
            assertEquals(next, get<ReaderOption>(R.id.page_scaling).selection)
            assertTrue(get<View>(R.id.start_position).isVisible)
            tab(1)
            assertFalse(get<View>(R.id.page_interval).isShown)
            get<MaterialSwitch>(R.id.custom_screen_lightness).isChecked = true
            get<Slider>(R.id.screen_lightness).value = 164f
        }
        snapshot("screen")
        val position = IntArray(2)
        ui { get<TabLayout>(R.id.reader_sections).getLocationOnScreen(position) }
        ui {
            tab(2)
            get<MaterialSwitch>(R.id.volume_page).isChecked = false
            assertFalse(get<View>(R.id.volume_page_interval).isShown)
            get<MaterialSwitch>(R.id.volume_page).isChecked = true
            get<Slider>(R.id.volume_page_interval).value = 4f
            get<Slider>(R.id.turn_page_interval).value = 7f
            assertTrue(get<TextView>(R.id.turn_page_interval_value).text.contains("8"))
        }
        snapshot("turn")
        ui {
            val after = IntArray(2)
            get<TabLayout>(R.id.reader_sections).getLocationOnScreen(after)
            assertArrayEquals(position, after)
            tab(0)
            assertEquals(18f, get<Slider>(R.id.page_interval).value)
            assertEquals(next, get<ReaderOption>(R.id.page_scaling).selection)
            dialog.getButton(-2).performClick()
        }
        inst.waitForIdleSync()
        assertEquals(before, listOf(Settings.pageScaling, Settings.pageInterval, Settings.screenLightness,
            Settings.turnPageInterval, Settings.volumePageInterval, Settings.volumePage, Settings.customScreenLightness))
    }

    @Test fun spacingOnlyPersistsOnConfirm() = withBook { activity ->
        val saved = Settings.pageInterval
        try {
            for (target in listOf(0, 24, 100, 0)) {
                val before = Settings.pageInterval
                for (confirm in listOf(false, true)) {
                    ui {
                        val dialog = activity.showReadingMenu()
                        val slider = dialog.findViewById<Slider>(R.id.page_interval)!!
                        assertEquals(before.toFloat(), slider.value)
                        slider.value = target.toFloat()
                        assertEquals(activity.getString(R.string.reader_spacing_dp, target),
                            dialog.findViewById<TextView>(R.id.page_interval_value)!!.text.toString())
                        assertEquals(before, Settings.pageInterval)
                        dialog.getButton(if (confirm) -1 else -2).performClick()
                    }
                    inst.waitForIdleSync()
                    assertEquals(if (confirm) target else before, Settings.pageInterval)
                }
                ui {
                    val again = activity.showReadingMenu()
                    assertEquals(target.toFloat(), again.findViewById<Slider>(R.id.page_interval)!!.value)
                    again.cancel()
                }
            }
        } finally {
            Settings.putPageInterval(saved)
        }
    }

    @Test fun confirmConvertsIntervalsOnce() = withBook { activity ->
        val turn = Settings.turnPageInterval
        val volume = Settings.volumePageInterval
        val space = Settings.pageInterval
        try {
            ui {
                val dialog = activity.showReadingMenu()
                dialog.findViewById<Slider>(R.id.turn_page_interval)!!.value = 14f
                dialog.findViewById<Slider>(R.id.volume_page_interval)!!.value = 0f
                dialog.findViewById<Slider>(R.id.page_interval)!!.value = 27f
                dialog.getButton(-1).performClick()
            }
            inst.waitForIdleSync()
            assertEquals(15, Settings.turnPageInterval)
            assertEquals(0, Settings.volumePageInterval)
            assertEquals(27, Settings.pageInterval)
            ui {
                val again = activity.showReadingMenu()
                assertEquals(14f, again.findViewById<Slider>(R.id.turn_page_interval)!!.value)
                again.cancel()
            }
        } finally {
            Settings.putTurnPageInterval(turn)
            Settings.putVolumePageInterval(volume)
            Settings.putPageInterval(space)
        }
    }

    @Test fun dialogContentAndCancel() = withBook { activity ->
        var accepted = 0
        lateinit var dialog: AlertDialog
        ui {
            val builder = CheckBoxDialogBuilder(activity, activity.getString(R.string.app_link_not_verified_message),
                activity.getString(R.string.dont_show_again), false)
            dialog = builder.setTitle(R.string.app_link_not_verified_title)
                .setPositiveButton(R.string.open_settings) { _, _ -> accepted++ }
                .setNegativeButton(android.R.string.cancel, null).show()
            val check = dialog.findViewById<CheckBox>(R.id.checkbox)!!
            assertTrue(check.isFocusable && check.isClickable)
            check.performClick()
            assertTrue(builder.isChecked)
        }
        snapshot("check")
        ui {
            dialog.cancel()
            dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.go_to)
                .setView(R.layout.dialog_go_to).setNegativeButton(android.R.string.cancel, null).show()
            val slider = dialog.findViewById<Slider>(R.id.slider)!!
            slider.valueTo = 128f
            slider.value = 128f
            assertEquals(128f, slider.value)
            dialog.cancel()
        }
        assertEquals(0, accepted)
    }
}

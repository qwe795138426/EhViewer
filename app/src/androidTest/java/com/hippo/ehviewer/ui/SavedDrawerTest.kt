package com.hippo.ehviewer.ui

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.view.Gravity
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.dao.SavedSearches
import com.hippo.ehviewer.ui.scene.GalleryListScene
import com.hippo.ehviewer.widget.QuickFilters
import com.google.android.material.chip.ChipGroup
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SavedDrawerTest {
    @Test fun saveAndRestoreFilteredQuery() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val store = SavedSearches.shared
        val original = runBlocking { store.load().await() }
        val label = "Summer @ Coast"
        check(original.none { it.name == label })
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        val progress = Settings.qSSaveProgress
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                fun list(a: MainActivity) = a.findViewById<RecyclerView>(R.id.recycler_view_drawer)
                fun await(condition: (MainActivity) -> Boolean) {
                    repeat(120) {
                        var ok = false
                        main.onActivity { ok = condition(it) }
                        if (ok) return
                        Thread.sleep(50)
                    }
                    fail("Saved search drawer did not settle")
                }
                main.onActivity { a ->
                    val scene = a.supportFragmentManager.fragments.filterIsInstance<GalleryListScene>().single()
                    scene.onApplySearch("coast")
                    a.findViewById<View>(R.id.search_action).performClick()
                    val panel = (scene.javaClass.getDeclaredField("filters").apply { isAccessible = true }.get(scene) as QuickFilters).panel
                    panel.findViewById<ChipGroup>(R.id.quick_rating).getChildAt(3).performClick()
                    panel.findViewById<View>(R.id.quick_apply).performClick()
                    a.openDrawer(Gravity.END)
                }
                await { list(it).isShown || it.findViewById<View>(R.id.right_drawer).findViewById<View>(R.id.tip).isShown }
                inst.waitForIdleSync()
                main.onActivity { a ->
                    val toolbar = a.findViewById<View>(R.id.right_drawer).findViewById<Toolbar>(R.id.toolbar)
                    assertTrue(toolbar.menu.performIdentifierAction(R.id.action_add, 0))
                }
                await { WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() && it.findViewById<View>(R.id.checkbox) != null } }
                main.onActivity {
                    val dialog = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() }
                    val box = dialog.findViewById<CheckBox>(R.id.checkbox)
                    val initial = box.isChecked
                    box.performClick()
                    assertNotEquals(initial, box.isChecked)
                    box.isChecked = false
                    dialog.findViewById<EditText>(R.id.edit_text).setText(label)
                    dialog.findViewById<View>(android.R.id.button1).performClick()
                }
                await { list(it).adapter?.itemCount == original.size + 1 }
                main.onActivity { list(it).scrollToPosition(original.size) }
                await { list(it).findViewHolderForAdapterPosition(original.size) != null }
                inst.waitForIdleSync()
                Thread.sleep(350)
                val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
                File(ctx.cacheDir, "saved-search.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
                main.onActivity { a ->
                    val row = list(a).findViewHolderForAdapterPosition(original.size)!!.itemView
                    assertEquals(label, row.findViewById<TextView>(R.id.tv_key).text.toString())
                    assertTrue(row.findViewById<TextView>(R.id.saved_conditions).text.contains("≥4★"))
                    a.findViewById<View>(R.id.clear_filters).performClick()
                    row.performClick()
                    assertTrue(a.findViewById<TextView>(R.id.filter_summary).text.contains("≥4★"))
                }
            }
        } finally {
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
            Settings.putQSSaveProgress(progress)
            runBlocking {
                store.load().await().singleOrNull { it.name == label && it.keyword == "coast" }?.let { store.remove(it).await() }
                assertEquals(original, store.load().await())
            }
        }
    }
}

package com.hippo.ehviewer.ui

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import com.hippo.ehviewer.EhProxySelector
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.preference.ProxyPreference
import com.hippo.ehviewer.widget.ReaderOption
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SettingsSectionsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val SettingsActivity.page get() = supportFragmentManager.findFragmentById(R.id.fragment) as PreferenceFragmentCompat

    private fun open(scenario: ActivityScenario<SettingsActivity>, key: String) {
        scenario.onActivity {
            val link = it.page.findPreference<Preference>(key)!!
            assertTrue(it.page.onPreferenceTreeClick(link))
            it.supportFragmentManager.executePendingTransactions()
        }
        inst.waitForIdleSync()
        Thread.sleep(420)
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        Thread.sleep(320)
        repeat(3) {
            val bitmap = inst.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                File(ctx.cacheDir, "settings-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
                return
            }
            Thread.sleep(150)
        }
        fail("No capture: $name")
    }

    @Test fun groupedSettingsPreserveRowTypesAndNavigation() {
        for ((key, first) in listOf("read" to "reading_direction", "privacy" to "security", "eh" to "account")) {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                if (key == "read") shot("home")
                open(scenario, key)
                scenario.onActivity {
                    val page = it.page
                    val pref = page.findPreference<Preference>(first)!!
                    assertTrue(pref.parent is PreferenceCategory)
                    if (key != "eh") {
                        val toggle = page.listView.descendants.filterIsInstance<MaterialSwitch>().first()
                        assertNotNull(toggle.thumbDrawable)
                        assertNotNull(toggle.trackDrawable)
                        assertFalse(toggle.showText)
                        assertTrue(toggle.width >= 40 * it.resources.displayMetrics.density)
                        assertFalse(toggle.isClickable)
                    }
                }
                shot(key)
            }
        }
    }

    @Test fun proxyDraftCanBeCorrectedAndCancelled() {
        check(ctx.packageName.endsWith(".debug") && InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        check(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val before = Triple(Settings.proxyType, Settings.proxyIp, Settings.proxyPort)
        check(before.second.isNullOrEmpty()) // Only the blank test profile may be captured.
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            open(scenario, "advanced")
            lateinit var dialog: AlertDialog
            scenario.onActivity {
                val proxy = it.page.findPreference<ProxyPreference>("proxy")!!
                proxy.performClick()
                dialog = proxy.dialog as AlertDialog
                val type = dialog.findViewById<ReaderOption>(R.id.type)!!
                assertEquals(before.first, type.selection)
                assertTrue(type.performClick())
            }
            var selected = false
            for (attempt in 1..60) {
                scenario.onActivity {
                    val window = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>().firstOrNull { it.hasWindowFocus() }
                    val list = window?.descendants?.filterIsInstance<ListView>()?.firstOrNull()
                    val index = EhProxySelector.TYPE_HTTP
                    if (list != null && list.childCount > index) {
                        assertTrue(list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index)))
                        selected = true
                    }
                }
                if (selected) break
                Thread.sleep(50)
            }
            assertTrue(selected)
            inst.waitForIdleSync()
            scenario.onActivity {
                assertTrue(dialog.findViewById<View>(R.id.ip_input_layout)!!.isShown)
                dialog.findViewById<EditText>(R.id.ip)!!.setText("127.0.0.1")
                dialog.findViewById<EditText>(R.id.port)!!.setText("70000")
                dialog.getButton(-1).performClick()
                assertTrue(dialog.isShowing)
                assertFalse(dialog.findViewById<TextInputLayout>(R.id.port_input_layout)!!.error.isNullOrEmpty())
            }
            shot("proxy-error")
            scenario.onActivity { dialog.getButton(-2).performClick() }
            inst.waitForIdleSync()
            assertFalse(dialog.isShowing)
            assertEquals(before, Triple(Settings.proxyType, Settings.proxyIp, Settings.proxyPort))
        }
    }
}

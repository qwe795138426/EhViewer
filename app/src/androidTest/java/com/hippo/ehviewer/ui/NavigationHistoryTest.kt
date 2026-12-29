package com.hippo.ehviewer.ui

import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.R
import com.hippo.ehviewer.widget.isolatedHistory
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationHistoryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun orderedLiteralPrefixes() = runBlocking {
        isolatedHistory(inst.targetContext) { history ->
            val prefix = "test'!"
            inst.runOnMainSync {
                history.add(prefix + "xx")
                history.add(prefix + "_%")
                history.add(prefix + "_x")
                history.add(prefix + "_%")
            }
            assertEquals(listOf(prefix + "_%", prefix + "_x"), history.suggestions(prefix + "_", 8).toList())
            assertTrue(history.suggestions(prefix + "_%", 8).isEmpty())
            history.delete(prefix + "_%")
            assertEquals(listOf(prefix + "_x"), history.suggestions(prefix, 1).toList())
            history.add("before")
            history.clear()
            history.add("after")
            assertEquals(listOf("after"), history.suggestions("", 8).toList())
        }
    }

    @Test fun settingsDestinations() {
        for ((key, child) in listOf("download" to "smart_preload", "advanced" to "export_data")) {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val fm = activity.supportFragmentManager
                    fm.executePendingTransactions()
                    val screen = fm.findFragmentById(R.id.fragment) as PreferenceFragmentCompat
                    val link = checkNotNull(screen.findPreference<Preference>(key))
                    assertTrue(!link.summary.isNullOrBlank())
                    assertTrue(screen.onPreferenceTreeClick(link))
                    fm.executePendingTransactions()
                    val page = fm.findFragmentById(R.id.fragment) as PreferenceFragmentCompat
                    checkNotNull(page.findPreference<Preference>(child))
                }
                inst.waitForIdleSync()
                Thread.sleep(400)
                val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
                File(inst.targetContext.cacheDir, "settings-$key.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
        }
    }
}

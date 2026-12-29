package com.hippo.ehviewer.ui.scene

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.ConnectivityManager
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.CheckedTextView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import com.hippo.ehviewer.setTestLocales
import com.hippo.ehviewer.testLocales
import androidx.appcompat.widget.Toolbar
import androidx.core.content.res.use
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.os.LocaleListCompat
import androidx.core.view.ancestors
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.SettingsActivity
import com.hippo.ehviewer.ui.fragment.SettingsFragment
import com.hippo.ehviewer.widget.CategoryTable
import com.hippo.scene.Announcer
import com.hippo.widget.ContentLayout
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TitleContrastTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
    private val failures = mutableListOf<String>()
    private val first = -System.nanoTime()
    private val rows = List(60) { i ->
        BaseGalleryInfo(gid = first - i, token = "offline", title = "海边列车 第${i + 1}卷", uploader = "夏日",
            pages = 12, rating = 4.5f, category = EhUtils.MANGA, simpleLanguage = "ZH", posted = "2026-08-17",
            thumbWidth = 600, thumbHeight = 960)
    }
    private val listener = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && stage == Stage.PRE_ON_CREATE) {
            activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: android.content.Context) {
                    if (f is GalleryListScene) f.requestPage = { _, id ->
                        f.requireActivity().window.decorView.post {
                            if (f.view != null) f.onGetGalleryListSuccess(GalleryListParser.Result().apply {
                                galleryInfoList.addAll(rows)
                            }, id)
                        }
                    }
                }
            }, false)
        }
    }

    @Test fun followSystem() = exercise("follow", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    @Test fun forceDark() = exercise("dark", AppCompatDelegate.MODE_NIGHT_YES)
    @Test fun black() = exercise("black", AppCompatDelegate.MODE_NIGHT_YES)
    @Test fun light() = exercise("light", AppCompatDelegate.MODE_NIGHT_NO)

    private fun exercise(name: String, mode: Int) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val oldMode = AppCompatDelegate.getDefaultNightMode()
        val locales = ctx.testLocales()
        val saved = listOf(
            "show_reading_marks", "hide_finished", "dim_finished_covers", "default_sorting_method",
            Settings.KEY_THEME, Settings.KEY_LIST_MODE, Settings.KEY_BLACK_DARK_THEME, Settings.KEY_THUMB_SHOW_TITLE,
            "need_sign_in", "select_site", "guide_gallery", "read_theme", "recent_fav_cat", "recent_download_label", "fav_local",
        ).associateWith { prefs.all[it] }
        val archive = File.createTempFile("title", ".cbz", ctx.externalCacheDir)
        val sample = rows.first()
        val originalService = inst.uiAutomation.serviceInfo
        inst.uiAutomation.serviceInfo = inst.uiAutomation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
        }
        val systemDark = ctx.resources.configuration.isDark()
        val dark = if (mode == AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) systemDark else mode == AppCompatDelegate.MODE_NIGHT_YES
        val prefix = if (name == "follow") "$name-${if (dark) "dark" else "light"}" else name
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            Settings.putGuideGallery(false)
            Settings.putReadTheme(0)
            Settings.putTheme(mode)
            Settings.listMode = GalleryAdapter.TYPE_GRID
            Settings.putRecentFavCat(FavListUrlBuilder.FAV_CAT_LOCAL)
            Settings.putRecentDownloadLabel(null)
            prefs.edit().putBoolean(Settings.KEY_BLACK_DARK_THEME, name == "black")
                .putBoolean("show_reading_marks", true).putBoolean("hide_finished", false)
                .putInt("default_sorting_method", 0)
                .putBoolean(Settings.KEY_THUMB_SHOW_TITLE, true).apply()
            inst.runOnMainSync {
                AppCompatDelegate.setDefaultNightMode(mode)
                val language = InstrumentationRegistry.getArguments().getString("uiLanguage", "zh-CN")
                ctx.setTestLocales(LocaleListCompat.forLanguageTags(language))
                DownloadManager.addDownload(listOf(DownloadInfo(sample).apply { time = System.currentTimeMillis() }))
            }
            EhDB.putLocalFavorites(sample)
            EhDB.history.save(sample, 3, 12)
            EhDB.history.drain()
            EhApplication.galleryDetailCache.put(first, GalleryDetail(sample))
            monitor.addLifecycleCallback(listener)
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                lateinit var current: MainActivity
                fun root() = current.window.decorView as ViewGroup
                fun list() = root().findViewById<ContentLayout>(R.id.content_layout).recyclerView
                main.onActivity {
                    current = it
                    assertEquals(dark, it.resources.configuration.isDark())
                    assertEquals(name == "black", it.getThemeStyleRes() == R.style.ThemeOverlay_Black)
                    val config = it.resources.configuration
                    Log.i("TitleProbe", "$prefix systemDark=$systemDark activityDark=$dark width=${config.screenWidthDp} font=${config.fontScale}")
                }
                capture("$prefix-grid") { titles(root()) }
                if (android.os.Build.VERSION.SDK_INT >= 29 && name != "follow") {
                    fun window() = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() } as ViewGroup
                    fun labels(vararg ids: Int): List<TextView> {
                        val target = window()
                        return ids.map { id ->
                            target.descendants.filterIsInstance<TextView>().first { it.text == current.getString(id) && it.isShown }
                        }
                    }
                    main.onActivity { it.openDrawer(android.view.Gravity.START) }
                    capture("$prefix-nav") { labels(R.string.homepage, R.string.history) }
                    main.onActivity { it.closeDrawer(android.view.Gravity.START) }
                    inst.waitForIdleSync()
                    main.onActivity { assertTrue(it.findViewById<View>(R.id.search_action).performClick()) }
                    capture("$prefix-filters") { labels(R.string.download_filter, R.string.filter_presets, R.string.key_category) }
                    inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    inst.waitForIdleSync()
                    main.onActivity {
                        val row = list().findViewHolderForAdapterPosition(0)!!.itemView
                        assertTrue(row.findViewById<View>(R.id.card).performLongClick())
                    }
                    capture("$prefix-menu") {
                        listOf(window().descendants.filterIsInstance<TextView>().first { it.text == sample.title })
                    }
                    inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    inst.waitForIdleSync()
                }
                if (name == "follow" && InstrumentationRegistry.getArguments().getString("systemSwitch") == "1") {
                    val original = when (ctx.getSystemService(android.app.UiModeManager::class.java).nightMode) {
                        android.app.UiModeManager.MODE_NIGHT_YES -> "yes"
                        android.app.UiModeManager.MODE_NIGHT_NO -> "no"
                        else -> error("System switch requires explicit day or night on the test AVD")
                    }
                    fun night(value: String) {
                        val fd = inst.uiAutomation.executeShellCommand("cmd uimode night $value")
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
                        Thread.sleep(1200)
                        inst.waitForIdleSync()
                    }
                    try {
                        night(if (systemDark) "no" else "yes")
                        main.onActivity {
                            check(it !== current)
                            current = it
                            assertEquals(!dark, it.resources.configuration.isDark())
                        }
                        capture("$prefix-changed") { titles(root()).also { check(it.first().text == sample.title) } }
                    } finally {
                        night(original)
                    }
                    main.onActivity {
                        current = it
                        assertEquals(dark, it.resources.configuration.isDark())
                    }
                    capture("$prefix-restored") { titles(root()).also { check(it.first().text == sample.title) } }
                }
                main.onActivity { assertTrue(it.findViewById<View>(R.id.toggle_layout).performClick()) }
                capture("$prefix-list") { titles(root()) }
                main.onActivity {
                    val scene = it.supportFragmentManager.fragments.filterIsInstance<GalleryListScene>().single()
                    scene.onItemClick(list().findViewHolderForAdapterPosition(0)!!.itemView, 0)
                }
                capture("$prefix-detail") { titles(root()) }
                main.onActivity { it.startScene(Announcer(FavoritesScene::class.java)) }
                capture("$prefix-favorites") { titles(root()) }
                main.onActivity { it.startScene(Announcer(HistoryScene::class.java)) }
                capture("$prefix-history") { titles(root()) }
                main.onActivity { it.startScene(Announcer(DownloadsScene::class.java)) }
                capture("$prefix-downloads") { titles(root()) }
                fun bindDownload(state: Int) {
                    main.onActivity {
                        val scene = it.supportFragmentManager.fragments.filterIsInstance<DownloadsScene>().single()
                        val list = DownloadManager.allDownloadInfoList
                        val temp = list.single { info -> info.gid == first }
                        temp.state = state
                        temp.total = 1200
                        temp.finished = 1024
                        temp.speed = 12345678
                        scene.onUpdate(temp, list)
                    }
                }
                bindDownload(DownloadInfo.STATE_WAIT)
                capture("$prefix-waiting") { titles(root()) }
                bindDownload(DownloadInfo.STATE_DOWNLOAD)
                capture("$prefix-progress") { titles(root()) }
                main.onActivity {
                    val temp = DownloadManager.allDownloadInfoList.single { info -> info.gid == first }
                    temp.state = DownloadInfo.STATE_NONE
                }
            }
            if (name == "dark" || name == "black") {
                // Fault injection only: isolate the inherited text palette from the night card surface.
                ActivityScenario.launch(MainActivity::class.java).use { main ->
                    lateinit var root: ViewGroup
                    main.onActivity {
                        root = it.window.decorView as ViewGroup
                        assertTrue(it.resources.configuration.isDark())
                        it.theme.applyStyle(com.google.android.material.R.style.ThemeOverlay_MaterialComponents_Light, true)
                        val primary = it.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).use { attrs ->
                            attrs.getColorStateList(0)!!.defaultColor
                        }
                        check(ColorUtils.calculateLuminance(primary) < .1)
                        Log.i("TitleProbe", "$prefix controlled overlay textColorPrimary=${primary.toUInt().toString(16)}")
                        assertTrue(it.findViewById<View>(R.id.toggle_layout).performClick())
                    }
                    capture("$prefix-overlay-grid") { titles(root) }
                    main.onActivity {
                        val rv = it.findViewById<ContentLayout>(R.id.content_layout).recyclerView
                        rv.recycledViewPool.clear()
                        assertTrue(it.findViewById<View>(R.id.toggle_layout).performClick())
                    }
                    capture("$prefix-overlay-list") { titles(root) }
                }
            }
            ActivityScenario.launch(SettingsActivity::class.java).use { settings ->
                lateinit var root: ViewGroup
                settings.onActivity {
                    root = it.window.decorView as ViewGroup
                    val headers = it.supportFragmentManager.findFragmentById(R.id.fragment) as SettingsFragment
                    headers.findPreference<androidx.preference.Preference>("read")!!.performClick()
                }
                capture("$prefix-settings") {
                    val labels = root.descendants.filterIsInstance<TextView>()
                    listOf(R.string.settings_read, R.string.settings_read_reading_direction).map { id ->
                        labels.first { it.text.toString() == root.context.getString(id) }
                    }
                }
            }
            if (name != "follow") ActivityScenario.launch(SettingsActivity::class.java).use { settings ->
                lateinit var root: ViewGroup
                settings.onActivity {
                    root = it.window.decorView as ViewGroup
                    val headers = it.supportFragmentManager.findFragmentById(R.id.fragment) as SettingsFragment
                    headers.findPreference<androidx.preference.Preference>("privacy")!!.performClick()
                }
                capture("$prefix-privacy") {
                    val labels = root.descendants.filterIsInstance<TextView>()
                    listOf(R.string.show_reading_marks, R.string.dim_finished_covers, R.string.hide_finished).map { id ->
                        val label = labels.first { it.text.toString() == root.context.getString(id) }
                        if ((0 until label.lineCount).any { label.layout.getEllipsisCount(it) != 0 }) {
                            failures += "$prefix clipped privacy ${ctx.resources.getResourceEntryName(id)}"
                        }
                        label
                    }
                }
                lateinit var table: CategoryTable
                settings.onActivity {
                    table = CategoryTable(it)
                    table.setBackgroundColor(it.getColor(R.color.content))
                    table.category = EhUtils.MANGA
                    it.setContentView(table)
                }
                capture("$prefix-advanced") {
                    val options = table.descendants.filterIsInstance<CheckedTextView>().toList()
                    check(options.size == 10)
                    options.onEach { option ->
                        val node = option.createAccessibilityNodeInfo()
                        check(node.isCheckable && node.isClickable && !node.text.isNullOrBlank()) { node.toString() }
                        check(node.isChecked == (option.text.toString() == table.context.getString(R.string.manga)))
                        check(node.actionList.any { it.label == table.context.getString(R.string.category_invert_others) })
                        check(option.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                        check(option.createAccessibilityNodeInfo().isChecked != node.isChecked)
                        check(option.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                    }
                }
                assertEquals(EhUtils.MANGA, table.category)
            }
            if (name == "light" || name == "black") {
                ActivityScenario.launch(MainActivity::class.java).use { main ->
                    lateinit var current: MainActivity
                    main.onActivity { current = it }
                    fun root() = current.window.decorView as ViewGroup
                    fun list() = root().findViewById<ContentLayout>(R.id.content_layout).recyclerView
                    capture("$prefix-original") { titles(root()) }
                    repeat(2) { step ->
                        val old = current
                        main.onActivity { assertTrue(it.findViewById<View>(R.id.night_mode).performClick()) }
                        inst.waitForIdleSync()
                        main.onActivity {
                            check(it !== old)
                            current = it
                            assertEquals(if (step == 0) !dark else dark, it.resources.configuration.isDark())
                        }
                        capture("$prefix-switch$step") { titles(root()).also { check(it.first().text == sample.title) } }
                    }
                    main.onActivity {
                        val seen = mutableMapOf<View, Int>()
                        var reused = false
                        repeat(6) {
                            list().children.forEach { child ->
                                val position = list().getChildAdapterPosition(child)
                                if (seen.put(child, position)?.let { it != position } == true) reused = true
                            }
                            list().scrollBy(0, list().height / 2)
                        }
                        check(reused) { "No recycled row observed" }
                    }
                    capture("$prefix-scroll") { titles(root()).also { check(it.first().text != sample.title) } }
                    main.onActivity { list().scrollToPosition(0) }
                    capture("$prefix-return") { titles(root()).also { check(it.first().text == sample.title) } }
                }
            }
            ZipOutputStream(archive.outputStream()).use { zip ->
                val page = Bitmap.createBitmap(300, 500, Bitmap.Config.ARGB_8888)
                zip.putNextEntry(ZipEntry("1.png"))
                page.compress(Bitmap.CompressFormat.PNG, 100, zip)
                page.recycle()
            }
            val intent = Intent(ctx, GalleryActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", archive)
            }
            ActivityScenario.launch<GalleryActivity>(intent).use { reader ->
                lateinit var dialog: androidx.appcompat.app.AlertDialog
                reader.onActivity {
                    assertEquals(dark, it.resources.configuration.isDark())
                    dialog = it.showReadingMenu()
                }
                capture("$prefix-reader") {
                    val labels = (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<TextView>()
                    listOf(R.string.reader_tools, R.string.settings_read_reading_direction).map { id ->
                        labels.first { it.text.toString() == dialog.context.getString(id) }
                    }
                }
                reader.onActivity { dialog.dismiss() }
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        } finally {
            inst.uiAutomation.serviceInfo = originalService
            monitor.removeLifecycleCallback(listener)
            archive.delete()
            EhApplication.galleryDetailCache.remove(first)
            EhDB.history.drain()
            val dao = EhApplication.ehDatabase.historyDao()
            dao.load(first)?.let(dao::delete)
            EhDB.removeLocalFavorites(first)
            inst.runOnMainSync {
                DownloadManager.deleteDownload(first)
                ctx.setTestLocales(locales)
                AppCompatDelegate.setDefaultNightMode(oldMode)
            }
            EhDB.awaitDownloadWrites()
            val restore = prefs.edit()
            saved.forEach { (key, value) ->
                when (value) {
                    null -> restore.remove(key)
                    is Boolean -> restore.putBoolean(key, value)
                    is String -> restore.putString(key, value)
                    is Int -> restore.putInt(key, value)
                }
            }
            check(restore.commit())
        }
    }

    private fun Configuration.isDark() = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun titles(root: ViewGroup): List<TextView> {
        val visible = root.descendants.filterIsInstance<TextView>().filter { it.isShown && it.getGlobalVisibleRect(Rect()) }
        val book = visible.first {
            val rect = Rect()
            it.id == R.id.title && it.text.startsWith("海边列车") && it.getGlobalVisibleRect(rect) && rect.height() == it.height
        }
        val header = visible.firstOrNull { it.id == R.id.search_title || it.parent is Toolbar && it.text == (it.parent as Toolbar).title }
        return listOfNotNull(book, header)
    }

    private fun audit(name: String) {
        val root = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() } as ViewGroup
        val visible = root.descendants.filter { it.isShown && it.getGlobalVisibleRect(Rect()) }.toList()
        val page = name.substringAfterLast('-')
        val ids = when (page) {
            "grid", "list", "switch0", "switch1", "changed", "restored" -> listOf(R.id.search_menu, R.id.search_action, R.id.toggle_layout, R.id.card)
            "favorites" -> listOf(R.id.search_menu, R.id.search_action, R.id.card)
            "detail" -> listOf(R.id.category, R.id.read, R.id.download, R.id.back_action, R.id.other_actions, R.id.heart_group, R.id.open_comments, R.id.share)
            "history" -> listOf(R.id.history_query, R.id.card)
            "downloads" -> listOf(R.id.thumb, R.id.start)
            "waiting", "progress" -> listOf(R.id.stop)
            "filters" -> listOf(R.id.quick_reset, R.id.quick_advanced, R.id.quick_apply)
            "nav" -> listOf(R.id.night_mode)
            else -> emptyList()
        }
        fun action(v: View, label: String) {
            val node = v.createAccessibilityNodeInfo()
            val named = !node.contentDescription.isNullOrBlank() || !node.text.isNullOrBlank() || !node.hintText.isNullOrBlank() ||
                v is ViewGroup && v.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.isNotBlank() }
            val labeledActions = node.actionList.count { !it.label.isNullOrBlank() }
            val click = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            val minSize = 48 * v.resources.displayMetrics.density
            val focus = node.isAccessibilityFocused || v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            val focused = focus && v.createAccessibilityNodeInfo().isAccessibilityFocused
            if (focus) v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null)
            val msg = "$name $label size=${v.width}x${v.height} named=$named click=$click focus=$focused checked=${node.isChecked} custom=$labeledActions"
            Log.i("Surface", msg)
            if (!named || !click || !focused || minOf(v.width, v.height) < minSize) failures += msg
        }
        for (id in ids) {
            val label = ctx.resources.getResourceEntryName(id)
            val view = visible.firstOrNull { it.id == id }
            if (view == null) failures += "$name missing $label" else action(view, label)
        }
        if (page == "settings") {
            action(visible.first { it.isClickable && it is ViewGroup && it.descendants.any { v -> v.id == android.R.id.title } }, "setting")
        }
        if (page == "progress") {
            val move = visible.first { it.id == R.id.move }
            val box = Rect()
            check(move.getGlobalVisibleRect(box))
            var bottom = 0
            for (id in listOf(R.id.percent, R.id.speed, R.id.progress_bar)) {
                val value = visible.first { it.id == id }
                val rect = Rect()
                check(value.getGlobalVisibleRect(rect) && !Rect.intersects(box, rect) && rect.top >= bottom)
                bottom = rect.bottom
                Log.i("Surface", "$name ${ctx.resources.getResourceEntryName(id)} $rect reorder=$box")
            }
        }
        if (page == "detail") {
            val comments = visible.first { it.id == R.id.open_comments } as TextView
            check(comments.lineCount == 1 && comments.layout.getEllipsisCount(0) == 0) { comments.text.toString() }
        }
        if (page == "downloads") {
            val handle = visible.first { it.id == R.id.move }
            val node = handle.createAccessibilityNodeInfo()
            val labels = node.actionList.mapNotNull { it.label?.toString() }
            check(labels.containsAll(listOf(R.string.download_move_up, R.string.download_move_down).map { handle.context.getString(it) }))
            check(!node.contentDescription.isNullOrBlank() && minOf(handle.width, handle.height) >= 48 * handle.resources.displayMetrics.density)
            val rect = Rect()
            val chip = Rect()
            check(handle.getGlobalVisibleRect(rect))
            check(visible.first { it.id == R.id.category }.getGlobalVisibleRect(chip))
            check(!Rect.intersects(rect, chip))
            Log.i("Surface", "$name reorder=$labels target=$rect category=$chip")
        }
        if (page == "privacy") {
            val label = visible.filterIsInstance<TextView>().first { it.text.toString() == it.context.getString(R.string.hide_finished) }
            val row = label.ancestors.filterIsInstance<ViewGroup>().first { it.isClickable }
            action(row, "hide_finished")
            val toggle = row.descendants.filterIsInstance<android.widget.CompoundButton>().single()
            val before = toggle.isChecked
            repeat(2) {
                check(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                check(toggle.createAccessibilityNodeInfo().isChecked == if (it == 0) !before else before)
            }
            Log.i("Surface", "$name hide_finished checked=$before -> ${!before} -> $before")
        }
        if (page == "advanced") visible.filterIsInstance<CheckedTextView>().forEach { action(it, it.text.toString()) }
        if (page == "filters") {
            for (button in visible.filterIsInstance<TextView>().filter { it.id == R.id.quick_advanced || it.id == R.id.quick_apply }) {
                check(button.lineCount in 1..2 && (0 until button.lineCount).all { button.layout.getEllipsisCount(it) == 0 }) { button.text.toString() }
            }
            visible.filterIsInstance<com.google.android.material.chip.Chip>().filter { (it.parent as View).id == R.id.quick_category }
                .forEach { action(it, "category-${it.tag}") }
            val hide = visible.firstOrNull { it.id == R.id.hide_finished }
            if (hide != null) action(hide, "hide_finished")
        }
        if (page == "reader") action(visible.first { it.id == R.id.one_hand_taps }, "one_hand_taps")
        if (page in listOf("list", "grid", "favorites", "history", "downloads")) {
            val rating = visible.first { it.id == R.id.rating }.createAccessibilityNodeInfo()
            Log.i("Surface", "$name rating=${rating.contentDescription}")
            if (rating.contentDescription?.contains("4.5") != true) failures += "$name missing rating value"
        }
    }

    private fun capture(name: String, views: () -> List<TextView>) {
        inst.waitForIdleSync()
        Thread.sleep(800)
        val shot = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "title-$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        inst.runOnMainSync {
            if ("overlay" !in name) audit(name)
            val primary = views()
            val secondary = if (name.substringAfterLast('-') in listOf("grid", "list", "favorites", "history", "downloads", "detail")) {
                val root = primary.first().rootView as ViewGroup
                listOf(R.id.category, R.id.uploader, R.id.simple_language, R.id.posted, R.id.pages, R.id.state).mapNotNull { id ->
                    root.descendants.filterIsInstance<TextView>().firstOrNull {
                        it.id == id && it.isShown && it.text.isNotEmpty() && it.getGlobalVisibleRect(Rect())
                    }
                }
            } else emptyList()
            (primary + secondary).forEach { view ->
                val pos = IntArray(2)
                view.getLocationOnScreen(pos)
                val bounds = Rect(pos[0], pos[1], pos[0] + view.width, pos[1] + view.height)
                check(bounds.intersect(0, 0, shot.width, shot.height))
                val pixels = IntArray(bounds.width() * bounds.height())
                shot.getPixels(pixels, 0, bounds.width(), bounds.left, bounds.top, bounds.width(), bounds.height())
                val bg = pixels.asIterable().groupingBy { it }.eachCount().maxBy { it.value }.key
                val alpha = view.ancestors.filterIsInstance<View>().fold(view.alpha) { a, parent -> a * parent.alpha }
                val color = view.currentTextColor
                val fg = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(color, (Color.alpha(color) * alpha).toInt()), bg)
                val contrast = ColorUtils.calculateContrast(fg, bg)
                // Check rendered strokes too: a matching TextView property alone cannot prove the title was drawn.
                val ink = pixels.count {
                    kotlin.math.abs(Color.red(it) - Color.red(fg)) <= 3 &&
                        kotlin.math.abs(Color.green(it) - Color.green(fg)) <= 3 &&
                        kotlin.math.abs(Color.blue(it) - Color.blue(fg)) <= 3
                }
                val spans = (view.text as? Spanned)?.getSpans(0, view.length(), ForegroundColorSpan::class.java)
                check(spans.isNullOrEmpty())
                val line = String.format(Locale.ROOT, "%s %s raw=%08x alpha=%.2f fg=%08x bg=%08x contrast=%.2f ink=%d dark=%s bounds=%s",
                    name, view.text, color, alpha, fg, bg, contrast, ink, view.resources.configuration.isDark(), bounds)
                Log.i("TitleProbe", line)
                if (contrast < 4.5 || ink < 10) failures += line
            }
        }
        shot.recycle()
    }
}

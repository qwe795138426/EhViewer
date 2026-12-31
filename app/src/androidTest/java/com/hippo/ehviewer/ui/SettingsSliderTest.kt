package com.hippo.ehviewer.ui

import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.R
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

class SettingsSliderTest {
    /** Inflate the real XML entry in isolation; all persistence goes to this test's map. */
    @Test fun pageSpacingDragSaveAndReopen() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync {
            val ctx = ContextThemeWrapper(inst.targetContext, R.style.AppTheme)
            val key = "gallery_page_interval"
            val values = mutableMapOf(key to 42)
            val store = object : PreferenceDataStore() {
                override fun putInt(key: String, value: Int) { values[key] = value }
                override fun getInt(key: String, defValue: Int) = values[key] ?: defValue
            }
            fun open(): View {
                val pref = ctx.resources.getXml(R.xml.read_settings).use { xml ->
                    while (xml.next() != XmlPullParser.END_DOCUMENT) {
                        if (xml.eventType == XmlPullParser.START_TAG && xml.name == "SeekBarPreference" &&
                            xml.getAttributeValue("http://schemas.android.com/apk/res/android", "key") == key) break
                    }
                    check(xml.eventType == XmlPullParser.START_TAG)
                    SeekBarPreference(ctx, xml)
                }
                val manager = PreferenceManager(ctx).apply { preferenceDataStore = store }
                check(manager.createPreferenceScreen(ctx).addPreference(pref))
                check(pref.layoutResource == R.layout.settings_slider)
                val row = LayoutInflater.from(ctx).inflate(pref.layoutResource, null)
                pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(row))
                val width = (300 * ctx.resources.displayMetrics.density).toInt()
                row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                row.layout(0, 0, width, row.measuredHeight)
                return row
            }
            for (target in listOf(0, 24, 100, 0)) {
                val row = open()
                val bar = row.findViewById<SeekBar>(R.id.seekbar)
                val number = row.findViewById<TextView>(R.id.seekbar_value)
                check(bar.height == ctx.resources.getDimensionPixelSize(R.dimen.settings_slider_target))
                check(bar.max == 100 && bar.isEnabled && number.visibility == View.VISIBLE)
                val start = SystemClock.uptimeMillis()
                fun drag(action: Int, n: Int) {
                    val ratio = if (bar.layoutDirection == View.LAYOUT_DIRECTION_RTL) 100 - n else n
                    val x = bar.paddingLeft + ratio * (bar.width - bar.paddingLeft - bar.paddingRight) / 100f
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, bar.height / 2f, 0)
                    try { check(bar.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                val before = values[key]
                drag(MotionEvent.ACTION_DOWN, 50)
                drag(MotionEvent.ACTION_MOVE, target)
                check(number.text.toString() == target.toString() && values[key] == before)
                drag(MotionEvent.ACTION_UP, target)
                check(values[key] == target)
                val again = open()
                check(again.findViewById<SeekBar>(R.id.seekbar).progress == target)
                check(again.findViewById<TextView>(R.id.seekbar_value).text.toString() == target.toString())
            }
        }
    }
}

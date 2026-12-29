package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputLayout
import com.hippo.ehviewer.R
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignInScenesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    // Only create detached views. Never submit a form, open a URL, read the clipboard or save a site.
    @Test fun narrowFormsAndSiteChoices() {
        for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
            for (theme in listOf("light", "dark", "black")) inst.runOnMainSync {
                val config = Configuration().apply {
                    setLocale(locale)
                    fontScale = 1.4f
                    uiMode = if (theme == "light") Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
                }
                val context = ContextThemeWrapper(inst.targetContext.createConfigurationContext(config), R.style.AppTheme)
                if (theme == "black") context.theme.applyStyle(R.style.ThemeOverlay_Black, true)
                val inflater = LayoutInflater.from(context)
                val name = "sign-in-${locale.language}-$theme"
                val login = SignInScene().onCreateView(inflater, null, null)
                val cookieScene = CookieSignInScene()
                val cookie = cookieScene.onCreateView(inflater, null, null)
                val site = SelectSiteScene().onCreateView(inflater, null, null)
                for (id in listOf(R.id.ipb_member_id_layout, R.id.ipb_pass_hash_layout)) {
                    val field = cookie.findViewById<TextInputLayout>(id)
                    val input = field.editText!!
                    assertEquals(TextInputLayout.END_ICON_PASSWORD_TOGGLE, field.endIconMode)
                    assertTrue(!input.isSaveEnabled && !field.isSaveEnabled)
                    assertTrue(input.transformationMethod is android.text.method.PasswordTransformationMethod)
                    val eye = field.findViewById<View>(com.google.android.material.R.id.text_input_end_icon)
                    input.setText("TEST-ONLY")
                    assertTrue(eye.performClick())
                    assertTrue(input.transformationMethod !is android.text.method.PasswordTransformationMethod)
                    cookieScene.maskCredentials()
                    assertTrue(input.transformationMethod is android.text.method.PasswordTransformationMethod)
                    input.text.clear()
                }
                val password = login.findViewById<TextInputLayout>(R.id.password_layout)
                assertEquals(TextInputLayout.END_ICON_PASSWORD_TOGGLE, password.endIconMode)
                val group = site.findViewById<MaterialButtonToggleGroup>(R.id.button_group)
                assertEquals(R.id.site_ex, group.checkedButtonId)
                checkPanel(login, "$name-login", R.id.login_form, R.string.app_waring,
                    R.id.sign_in, R.id.register, R.id.sign_in_via_webview, R.id.sign_in_via_cookies, R.id.tourist_mode)
                checkPanel(cookie, "$name-cookie", R.id.cookie_signin_form, R.string.cookie_explain,
                    R.id.ok, R.id.from_clipboard)
                checkPanel(site, "$name-site", R.id.site_form, R.string.select_scene_explain,
                    R.id.site_e, R.id.site_ex, R.id.ok)
                group.check(R.id.site_e)
                group.uncheck(R.id.site_e)
                assertEquals(listOf(R.id.site_e), group.checkedButtonIds)
            }
        }
    }

    private fun checkPanel(root: View, name: String, formId: Int, noticeId: Int, vararg actions: Int) {
        val density = root.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        fun size(height: Int) {
            root.measure(View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(height), View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        val scroll = root.findViewById<ScrollView>(formId)
        val background = (root.background as ColorDrawable).color
        if ("-black-" in name) assertEquals(Color.BLACK, background)
        size(640)
        val notice = root.context.getString(noticeId)
        checkText(scroll.descendants.filterIsInstance<TextView>().single { it.text.toString() == notice })
        val buttons = actions.map { scroll.findViewById<MaterialButton>(it) }
        for (button in buttons) {
            checkText(button)
            assertTrue(button.isClickable && button.isFocusable && button.width >= dp(48) && button.height >= dp(48))
            if (button.id != R.id.site_e && button.id != R.id.site_ex) assertTrue(button.hasOnClickListeners())
            assertEquals(0, button.paintFlags and Paint.UNDERLINE_TEXT_FLAG)
            val tint = button.backgroundTintList?.getColorForState(button.drawableState, Color.TRANSPARENT) ?: Color.TRANSPARENT
            val surface = ColorUtils.compositeColors(tint, background)
            assertTrue("$name ${button.text}", ColorUtils.calculateContrast(button.currentTextColor, surface) >= 4.5)
        }
        val content = scroll.getChildAt(0)
        assertTrue(content.width <= scroll.width)
        val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(background)
            content.draw(canvas)
            File(root.context.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }

        // Simulate the reduced viewport and inline errors without bringing up a real keyboard.
        val fields = scroll.descendants.filterIsInstance<TextInputLayout>().toList()
        if (formId != R.id.site_form) {
            assertEquals(View.GONE, root.findViewById<View>(R.id.progress).visibility)
            assertEquals(2, fields.size)
            assertEquals(EditorInfo.IME_ACTION_NEXT, fields.first().editText!!.imeOptions and EditorInfo.IME_MASK_ACTION)
            assertEquals(EditorInfo.IME_ACTION_DONE, fields.last().editText!!.imeOptions and EditorInfo.IME_MASK_ACTION)
            val error = if (formId == R.id.login_form) R.string.error_username_cannot_empty else R.string.text_is_empty
            fields.first().error = root.context.getString(error)
            fields.first().editText!!.requestFocus()
        }
        size(240)
        for (field in fields) {
            assertTrue(field.editText!!.height >= dp(48) && field.width <= scroll.width)
        }
        if (fields.isNotEmpty()) {
            val first = fields.first()
            checkText(first.descendants.filterIsInstance<TextView>().single { it.text.toString() == first.error.toString() })
            assertTrue(first.bottom <= fields.last().top)
        }
        scroll.scrollTo(0, content.height)
        val last = buttons.last()
        val rect = Rect(0, 0, last.width, last.height)
        scroll.offsetDescendantRectToMyCoords(last, rect)
        rect.offset(0, -scroll.scrollY)
        assertTrue("$name last action: $rect", rect.top >= 0 && rect.bottom <= scroll.height)
    }

    private fun checkText(view: TextView) {
        val layout = view.layout
        assertTrue(view.text.toString(), layout.lineCount > 0 && layout.height <= view.height)
        assertEquals(view.text.length, layout.getLineEnd(layout.lineCount - 1))
        for (i in 0 until layout.lineCount) assertEquals(view.text.toString(), 0, layout.getEllipsisCount(i))
    }
}

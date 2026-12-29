package com.hippo.ehviewer

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

// During test setup there may be no active AppCompat delegate to supply a context.
internal fun Context.testLocales(): LocaleListCompat = if (Build.VERSION.SDK_INT >= 33) {
    LocaleListCompat.wrap(getSystemService(LocaleManager::class.java).applicationLocales)
} else {
    AppCompatDelegate.getApplicationLocales()
}

internal fun Context.setTestLocales(locales: LocaleListCompat) {
    if (Build.VERSION.SDK_INT >= 33) {
        getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(locales.toLanguageTags())
    } else {
        AppCompatDelegate.setApplicationLocales(locales)
    }
}

package com.gamyhub.x.ui

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

object LocaleHelper {
    fun applyLanguage(code: String) {
        val locales = when (code) {
            "fr" -> LocaleListCompat.forLanguageTags("fr")
            "en" -> LocaleListCompat.forLanguageTags("en")
            else -> LocaleListCompat.getEmptyLocaleList()
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }
}

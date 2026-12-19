package com.quickbubble.data

import android.content.Context
import com.quickbubble.common.BubbleProtocol

class QuickBubblePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var skipCurrentApp: Boolean
        get() = prefs.getBoolean(KEY_SKIP_CURRENT, false)
        set(value) = prefs.edit().putBoolean(KEY_SKIP_CURRENT, value).apply()

    var maxRecentItems: Int
        get() = prefs.getInt(KEY_MAX_ITEMS, 15).coerceIn(5, 30)
        set(value) = prefs.edit().putInt(KEY_MAX_ITEMS, value.coerceIn(5, 30)).apply()

    var methodOverride: String
        get() = prefs.getString(KEY_METHOD_OVERRIDE, BubbleProtocol.MODE_AUTO) ?: BubbleProtocol.MODE_AUTO
        set(value) = prefs.edit().putString(KEY_METHOD_OVERRIDE, value).apply()

    companion object {
        private const val PREFS_NAME = "quickbubble_prefs"
        private const val KEY_SKIP_CURRENT = "skip_current_app"
        private const val KEY_MAX_ITEMS = "max_recent_items"
        private const val KEY_METHOD_OVERRIDE = "method_override"
    }
}

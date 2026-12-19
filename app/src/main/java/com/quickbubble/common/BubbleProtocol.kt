package com.quickbubble.common

/**
 * Shared IPC contract between the QuickBubble UI / Tasker and the SystemUI LSPosed API 102 hook.
 */
object BubbleProtocol {
    const val MODULE_PACKAGE = "com.quickbubble"
    const val SYSTEMUI_PACKAGE = "com.android.systemui"
    const val TASKER_PACKAGE = "net.dinglisch.android.taskerm"

    /**
     * libxposed RemotePreferences group shared between the module app and the SystemUI hook.
     */
    const val REMOTE_PREFS_GROUP = "quickbubble_prefs"
    const val PREF_METHOD_OVERRIDE = "method_override"

    /**
     * Broadcast sent to SystemUI to open an app as a native Android App Bubble.
     *
     * Extras:
     * - [EXTRA_PACKAGE] (String): target package name (required unless [EXTRA_COMPONENT] is set).
     * - [EXTRA_COMPONENT] (String, optional): flattened ComponentName, e.g. "com.foo/.MainActivity".
     * - [EXTRA_TASK_ID] (Int, optional): Android task ID from Recents.
     * - [EXTRA_USER_ID] (Int, optional): Android user/profile ID (defaults to current user).
     * - [EXTRA_METHOD_OVERRIDE] (String, optional): "auto", "showAppBubble", "showOrHideAppBubble",
     *   "createAppBubble", or "task". Falls back to libxposed RemotePreferences when omitted.
     * - [EXTRA_RESULT_RECEIVER] (ResultReceiver, optional): receives status callback.
     */
    const val ACTION_BUBBLE_APP = "com.quickbubble.action.BUBBLE_APP"

    /**
     * Broadcast sent to SystemUI to query the exact ordered Android Recents list.
     */
    const val ACTION_GET_RECENT_TASKS = "com.quickbubble.action.GET_RECENT_TASKS"

    /**
     * Broadcast sent to SystemUI to verify the hook is active and inspect BubbleController methods.
     */
    const val ACTION_INSPECT = "com.quickbubble.action.INSPECT"

    /**
     * Activity action to open the floating Recent Apps Bubble Picker from Tasker or shortcuts.
     */
    const val ACTION_PICK_RECENT_APP = "com.quickbubble.action.PICK_RECENT_APP"

    // Request extras
    const val EXTRA_PACKAGE = "package"
    const val EXTRA_COMPONENT = "component"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_USER_ID = "user_id"
    const val EXTRA_METHOD_OVERRIDE = "method_override"
    const val EXTRA_MAX_ITEMS = "max_items"
    const val EXTRA_SKIP_CURRENT = "skip_current"
    const val EXTRA_CALLER_TOKEN = "caller_token"
    const val EXTRA_RESULT_RECEIVER = "result_receiver"

    // Method override modes
    const val MODE_AUTO = "auto"
    const val MODE_SHOW_APP_BUBBLE = "showAppBubble"
    const val MODE_SHOW_OR_HIDE_APP_BUBBLE = "showOrHideAppBubble"
    const val MODE_CREATE_APP_BUBBLE = "createAppBubble"
    const val MODE_TASK = "task"

    // ResultReceiver codes & bundle keys
    const val RESULT_OK = 1
    const val RESULT_ERROR = 0

    const val KEY_OK = "ok"
    const val KEY_METHOD_USED = "method_used"
    const val KEY_ERROR = "error"
    const val KEY_DIAGNOSTICS = "diagnostics"
    const val KEY_HOOKED = "hooked"
    const val KEY_ANDROID_RELEASE = "android_release"
    const val KEY_SDK_INT = "sdk_int"
    const val KEY_FRAMEWORK_NAME = "framework_name"
    const val KEY_FRAMEWORK_VERSION = "framework_version"
    const val KEY_API_VERSION = "api_version"
    const val KEY_RELOAD_GENERATION = "reload_generation"
    const val KEY_ACTIVE_HOOKS = "active_hooks"

    const val KEY_PACKAGES = "packages"
    const val KEY_COMPONENTS = "components"
    const val KEY_LABELS = "labels"
    const val KEY_TASK_IDS = "task_ids"
    const val KEY_USER_IDS = "user_ids"
}

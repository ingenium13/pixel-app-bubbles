package com.quickbubble.data

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import com.quickbubble.common.BubbleProtocol
import com.quickbubble.common.RecentAppItem
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Communicates with the SystemUI LSPosed API 102 hook via exported broadcasts + cross-process
 * ResultReceiver, with a root `dumpsys activity recents` fallback for listing recent tasks.
 */
object SystemUiBridge {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    data class InspectResult(
        val connected: Boolean,
        val hooked: Boolean,
        val androidRelease: String,
        val sdkInt: Int,
        val frameworkName: String = "",
        val frameworkVersion: String = "",
        val apiVersion: Int = 0,
        val reloadGeneration: Int = 0,
        val activeHooks: Int = 0,
        val diagnostics: String
    )

    data class BubbleResult(
        val ok: Boolean,
        val methodUsed: String? = null,
        val error: String? = null
    )

    data class RecentAppsResult(
        val items: List<RecentAppItem>,
        val source: Source,
        val error: String? = null
    ) {
        enum class Source { SYSTEMUI_HOOK, ROOT_FALLBACK, NONE }
    }

    fun inspectHook(
        context: Context,
        timeoutMs: Long = 1200L,
        callback: (InspectResult) -> Unit
    ) {
        val completed = AtomicBoolean(false)
        val timeoutRunnable = Runnable {
            if (completed.compareAndSet(false, true)) {
                callback(
                    InspectResult(
                        connected = false,
                        hooked = false,
                        androidRelease = Build.VERSION.RELEASE,
                        sdkInt = Build.VERSION.SDK_INT,
                        diagnostics = "No response from SystemUI hook.\n\n" +
                            "Ensure QuickBubble is enabled in an LSPosed API 102+ manager with " +
                            "'System UI' (com.android.systemui) in scope, then reboot once (future " +
                            "module updates hot-reload automatically)."
                    )
                )
            }
        }
        mainHandler.postDelayed(timeoutRunnable, timeoutMs)

        val receiver = createCrossProcessReceiver { resultCode, data ->
            if (completed.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutRunnable)
                val hooked = data?.getBoolean(BubbleProtocol.KEY_HOOKED, false) ?: false
                callback(
                    InspectResult(
                        connected = true,
                        hooked = hooked && resultCode == BubbleProtocol.RESULT_OK,
                        androidRelease = data?.getString(BubbleProtocol.KEY_ANDROID_RELEASE) ?: Build.VERSION.RELEASE,
                        sdkInt = data?.getInt(BubbleProtocol.KEY_SDK_INT, Build.VERSION.SDK_INT) ?: Build.VERSION.SDK_INT,
                        frameworkName = data?.getString(BubbleProtocol.KEY_FRAMEWORK_NAME) ?: "",
                        frameworkVersion = data?.getString(BubbleProtocol.KEY_FRAMEWORK_VERSION) ?: "",
                        apiVersion = data?.getInt(BubbleProtocol.KEY_API_VERSION, 0) ?: 0,
                        reloadGeneration = data?.getInt(BubbleProtocol.KEY_RELOAD_GENERATION, 0) ?: 0,
                        activeHooks = data?.getInt(BubbleProtocol.KEY_ACTIVE_HOOKS, 0) ?: 0,
                        diagnostics = data?.getString(BubbleProtocol.KEY_DIAGNOSTICS) ?: "(empty)"
                    )
                )
            }
        }

        val intent = Intent(BubbleProtocol.ACTION_INSPECT).apply {
            setPackage(BubbleProtocol.SYSTEMUI_PACKAGE)
            putExtra(BubbleProtocol.EXTRA_RESULT_RECEIVER, receiver)
        }
        sendBroadcastWithIdentity(context, intent)
    }

    fun fetchRecentApps(
        context: Context,
        maxItems: Int,
        skipCurrent: Boolean,
        timeoutMs: Long = 800L,
        callback: (RecentAppsResult) -> Unit
    ) {
        val completed = AtomicBoolean(false)

        val fallbackRunnable = Runnable {
            if (completed.compareAndSet(false, true)) {
                fetchViaRootFallback(context, maxItems, skipCurrent, callback)
            }
        }
        mainHandler.postDelayed(fallbackRunnable, timeoutMs)

        val receiver = createCrossProcessReceiver { resultCode, data ->
            if (completed.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(fallbackRunnable)
                if (resultCode == BubbleProtocol.RESULT_OK && data != null) {
                    val items = unpackRecentItems(data)
                    if (items.isNotEmpty()) {
                        callback(RecentAppsResult(items, RecentAppsResult.Source.SYSTEMUI_HOOK))
                        return@createCrossProcessReceiver
                    }
                }
                fetchViaRootFallback(context, maxItems, skipCurrent, callback)
            }
        }

        val callerToken = PendingIntent.getBroadcast(
            context,
            0,
            Intent(BubbleProtocol.ACTION_GET_RECENT_TASKS).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE
        )

        val intent = Intent(BubbleProtocol.ACTION_GET_RECENT_TASKS).apply {
            setPackage(BubbleProtocol.SYSTEMUI_PACKAGE)
            putExtra(BubbleProtocol.EXTRA_MAX_ITEMS, maxItems)
            putExtra(BubbleProtocol.EXTRA_SKIP_CURRENT, skipCurrent)
            putExtra(BubbleProtocol.EXTRA_CALLER_TOKEN, callerToken)
            putExtra(BubbleProtocol.EXTRA_RESULT_RECEIVER, receiver)
        }
        sendBroadcastWithIdentity(context, intent)
    }

    fun bubbleApp(
        context: Context,
        item: RecentAppItem,
        methodOverride: String = BubbleProtocol.MODE_AUTO,
        timeoutMs: Long = 1500L,
        callback: ((BubbleResult) -> Unit)? = null
    ) {
        val completed = AtomicBoolean(false)
        val timeoutRunnable = if (callback != null) {
            Runnable {
                if (completed.compareAndSet(false, true)) {
                    callback(
                        BubbleResult(
                            ok = false,
                            error = "SystemUI hook did not respond. Is QuickBubble enabled in LSPosed for System UI?"
                        )
                    )
                }
            }.also { mainHandler.postDelayed(it, timeoutMs) }
        } else null

        val receiver = if (callback != null) {
            createCrossProcessReceiver { resultCode, data ->
                if (completed.compareAndSet(false, true)) {
                    timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                    callback(
                        BubbleResult(
                            ok = resultCode == BubbleProtocol.RESULT_OK &&
                                (data?.getBoolean(BubbleProtocol.KEY_OK, false) == true),
                            methodUsed = data?.getString(BubbleProtocol.KEY_METHOD_USED),
                            error = data?.getString(BubbleProtocol.KEY_ERROR)
                        )
                    )
                }
            }
        } else null

        val intent = Intent(BubbleProtocol.ACTION_BUBBLE_APP).apply {
            setPackage(BubbleProtocol.SYSTEMUI_PACKAGE)
            putExtra(BubbleProtocol.EXTRA_PACKAGE, item.packageName)
            item.componentName?.let { putExtra(BubbleProtocol.EXTRA_COMPONENT, it) }
            if (item.taskId > 0) putExtra(BubbleProtocol.EXTRA_TASK_ID, item.taskId)
            putExtra(BubbleProtocol.EXTRA_USER_ID, item.userId)
            putExtra(BubbleProtocol.EXTRA_METHOD_OVERRIDE, methodOverride)
            receiver?.let { putExtra(BubbleProtocol.EXTRA_RESULT_RECEIVER, it) }
        }
        sendBroadcastWithIdentity(context, intent)
    }

    private fun fetchViaRootFallback(
        context: Context,
        maxItems: Int,
        skipCurrent: Boolean,
        callback: (RecentAppsResult) -> Unit
    ) {
        ioExecutor.execute {
            try {
                val proc = ProcessBuilder("su", "-c", "dumpsys activity recents")
                    .redirectErrorStream(true)
                    .start()
                val output = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
                proc.waitFor()

                val homePackages = resolveHomePackages(context)
                val parsed = RootRecentsParser.parse(output, homePackages, maxItems, skipCurrent)
                val pm = context.packageManager
                val labeled = parsed.map { item ->
                    val label = try {
                        val appInfo = pm.getApplicationInfo(item.packageName, 0)
                        pm.getApplicationLabel(appInfo).toString()
                    } catch (_: Throwable) {
                        item.packageName
                    }
                    item.copy(label = label)
                }

                mainHandler.post {
                    if (labeled.isNotEmpty()) {
                        callback(RecentAppsResult(labeled, RecentAppsResult.Source.ROOT_FALLBACK))
                    } else {
                        callback(
                            RecentAppsResult(
                                emptyList(),
                                RecentAppsResult.Source.NONE,
                                "No recent apps found (SystemUI hook inactive and root dumpsys returned empty)."
                            )
                        )
                    }
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    callback(
                        RecentAppsResult(
                            emptyList(),
                            RecentAppsResult.Source.NONE,
                            "SystemUI hook not responding & root fallback failed: ${t.message}"
                        )
                    )
                }
            }
        }
    }

    private fun unpackRecentItems(data: Bundle): List<RecentAppItem> {
        val packages = data.getStringArrayList(BubbleProtocol.KEY_PACKAGES) ?: return emptyList()
        val components = data.getStringArrayList(BubbleProtocol.KEY_COMPONENTS)
        val labels = data.getStringArrayList(BubbleProtocol.KEY_LABELS)
        val taskIds = data.getIntegerArrayList(BubbleProtocol.KEY_TASK_IDS)
        val userIds = data.getIntegerArrayList(BubbleProtocol.KEY_USER_IDS)

        return packages.indices.map { i ->
            RecentAppItem(
                packageName = packages[i],
                componentName = components?.getOrNull(i)?.takeIf { it.isNotEmpty() },
                label = labels?.getOrNull(i) ?: packages[i],
                taskId = taskIds?.getOrNull(i) ?: -1,
                userId = userIds?.getOrNull(i) ?: 0
            )
        }
    }

    private fun resolveHomePackages(context: Context): Set<String> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return try {
            context.packageManager
                .queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun sendBroadcastWithIdentity(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                val options = BroadcastOptions.makeBasic()
                options.setShareIdentityEnabled(true)
                context.sendBroadcast(intent, null, options.toBundle())
                return
            } catch (_: Throwable) {
            }
        }
        context.sendBroadcast(intent)
    }

    /**
     * Converts an anonymous ResultReceiver subclass into a plain framework ResultReceiver so
     * SystemUI can unparcel it without needing QuickBubble's classloader.
     */
    private fun createCrossProcessReceiver(
        onResult: (resultCode: Int, resultData: Bundle?) -> Unit
    ): ResultReceiver {
        val local = object : ResultReceiver(mainHandler) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                onResult(resultCode, resultData)
            }
        }
        val parcel = Parcel.obtain()
        return try {
            local.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }
}

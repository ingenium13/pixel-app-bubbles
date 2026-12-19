package com.quickbubble.xposed

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import com.quickbubble.common.BubbleProtocol
import com.quickbubble.common.RecentAppItem

/**
 * Queries Android's ActivityTaskManager from inside the privileged SystemUI process to return
 * the exact list of apps shown in Android's multitasking / Recents view, in most-recent-first order.
 */
@SuppressLint("BlockedPrivateApi", "PrivateApi", "DiscouragedPrivateApi")
object RecentTasksProvider {

    private const val RECENT_IGNORE_UNAVAILABLE = 0x0002
    private const val USER_CURRENT = -2

    fun getRecentApps(
        context: Context,
        maxItems: Int = 20,
        skipCurrent: Boolean = false,
        logger: (String) -> Unit = {}
    ): List<RecentAppItem> {
        val rawTasks = fetchRawRecentTasks(context, (maxItems * 2).coerceAtLeast(30), logger)
        if (rawTasks.isEmpty()) return emptyList()

        val homePackages = resolveHomePackages(context)
        val pm = context.packageManager
        val launcherApps = context.getSystemService(LauncherApps::class.java)

        val seen = LinkedHashSet<String>()
        val items = mutableListOf<RecentAppItem>()

        for (task in rawTasks) {
            val component: ComponentName? = extractComponent(task)
            val pkg = component?.packageName ?: task.baseIntent.`package` ?: continue

            if (pkg == BubbleProtocol.MODULE_PACKAGE ||
                pkg == BubbleProtocol.SYSTEMUI_PACKAGE ||
                pkg in homePackages
            ) {
                continue
            }

            val userId = extractUserId(task)
            val dedupeKey = "$pkg#$userId"
            if (!seen.add(dedupeKey)) continue

            val label = resolveAppLabel(pm, launcherApps, pkg, userId)
            items.add(
                RecentAppItem(
                    packageName = pkg,
                    componentName = component?.flattenToShortString(),
                    label = label,
                    taskId = extractTaskId(task),
                    userId = userId
                )
            )
            if (items.size >= maxItems + if (skipCurrent) 1 else 0) break
        }

        return if (skipCurrent && items.isNotEmpty()) {
            items.drop(1).take(maxItems)
        } else {
            items.take(maxItems)
        }
    }

    fun findRunningTask(
        taskId: Int,
        logger: (String) -> Unit = {}
    ): ActivityManager.RunningTaskInfo? {
        if (taskId <= 0) return null
        return try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val getService = atmClass.getDeclaredMethod("getService")
            val service = getService.invoke(null) ?: return null
            val getTasks = service.javaClass.methods.firstOrNull {
                it.name == "getTasks" && it.parameterTypes.isNotEmpty() &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: return null

            val args = Array<Any?>(getTasks.parameterTypes.size) { idx ->
                when (idx) {
                    0 -> 40
                    else -> when (getTasks.parameterTypes[idx]) {
                        Boolean::class.javaPrimitiveType -> false
                        Int::class.javaPrimitiveType -> -1
                        else -> null
                    }
                }
            }
            @Suppress("UNCHECKED_CAST")
            val list = unwrapList(getTasks.invoke(service, *args)) as? List<ActivityManager.RunningTaskInfo>
            list?.firstOrNull { extractTaskId(it) == taskId }
        } catch (t: Throwable) {
            logger("findRunningTask($taskId) failed: ${t.message}")
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun fetchRawRecentTasks(
        context: Context,
        maxNum: Int,
        logger: (String) -> Unit
    ): List<ActivityManager.RecentTaskInfo> {
        val currentUserId = getCurrentUserId()

        // Strategy 1: ActivityTaskManager.getInstance().getRecentTasks(maxNum, flags, userId)
        try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val instance = atmClass.getDeclaredMethod("getInstance").invoke(null)
            val method = atmClass.getDeclaredMethod(
                "getRecentTasks",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            val res = method.invoke(instance, maxNum, RECENT_IGNORE_UNAVAILABLE, currentUserId)
            val list = unwrapList(res) as? List<ActivityManager.RecentTaskInfo>
            if (!list.isNullOrEmpty()) return list
        } catch (t: Throwable) {
            logger("ATM.getInstance().getRecentTasks failed: ${t.message}")
        }

        // Strategy 2: ActivityTaskManager.getService().getRecentTasks(maxNum, flags, userId)
        try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val service = atmClass.getDeclaredMethod("getService").invoke(null)
            if (service != null) {
                val method = service.javaClass.getMethod(
                    "getRecentTasks",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                val res = method.invoke(service, maxNum, RECENT_IGNORE_UNAVAILABLE, currentUserId)
                val list = unwrapList(res) as? List<ActivityManager.RecentTaskInfo>
                if (!list.isNullOrEmpty()) return list
            }
        } catch (t: Throwable) {
            logger("ATM.getService().getRecentTasks failed: ${t.message}")
        }

        // Strategy 3: ActivityManager.getRecentTasks fallback
        return try {
            val am = context.getSystemService(ActivityManager::class.java)
            @Suppress("DEPRECATION")
            am?.getRecentTasks(maxNum, RECENT_IGNORE_UNAVAILABLE).orEmpty()
        } catch (t: Throwable) {
            logger("ActivityManager.getRecentTasks failed: ${t.message}")
            emptyList()
        }
    }

    private fun unwrapList(obj: Any?): List<*>? {
        if (obj == null) return null
        if (obj is List<*>) return obj
        return try {
            val getList = obj.javaClass.getMethod("getList")
            getList.invoke(obj) as? List<*>
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractComponent(task: ActivityManager.RecentTaskInfo): ComponentName? {
        return task.baseActivity
            ?: task.topActivity
            ?: task.origActivity
            ?: task.baseIntent.component
    }

    private fun extractUserId(task: Any): Int {
        return try {
            val f = task.javaClass.getField("userId")
            f.getInt(task)
        } catch (_: Throwable) {
            0
        }
    }

    private fun extractTaskId(task: Any): Int {
        return try {
            val f = task.javaClass.getField("taskId")
            f.getInt(task)
        } catch (_: Throwable) {
            try {
                val f = task.javaClass.getField("persistentId")
                f.getInt(task)
            } catch (_: Throwable) {
                -1
            }
        }
    }

    private fun getCurrentUserId(): Int {
        return try {
            val m = ActivityManager::class.java.getDeclaredMethod("getCurrentUser")
            m.invoke(null) as Int
        } catch (_: Throwable) {
            USER_CURRENT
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

    private fun resolveAppLabel(
        pm: PackageManager,
        launcherApps: LauncherApps?,
        packageName: String,
        userId: Int
    ): String {
        if (launcherApps != null) {
            try {
                val userHandle = createUserHandle(userId)
                val activities = launcherApps.getActivityList(packageName, userHandle)
                if (activities.isNotEmpty()) {
                    return activities[0].label.toString()
                }
            } catch (_: Throwable) {
            }
        }
        return try {
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (_: Throwable) {
            packageName
        }
    }

    fun createUserHandle(userId: Int): UserHandle {
        return try {
            val of = UserHandle::class.java.getDeclaredMethod("of", Int::class.javaPrimitiveType)
            of.invoke(null, userId) as UserHandle
        } catch (_: Throwable) {
            android.os.Process.myUserHandle()
        }
    }
}

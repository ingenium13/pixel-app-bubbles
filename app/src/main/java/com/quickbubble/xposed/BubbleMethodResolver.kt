package com.quickbubble.xposed

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.UserHandle
import com.quickbubble.common.BubbleProtocol
import java.lang.reflect.Method
import java.util.concurrent.Executor

/**
 * Reflectively discovers and invokes the best available App Bubble API on SystemUI's
 * [com.android.wm.shell.bubbles.BubbleController] (and/or its IBubblesImpl / BubblesImpl delegates)
 * across Android 14, 15, 16, 17, and 18+.
 */
object BubbleMethodResolver {

    data class InvocationContext(
        val intent: Intent,
        val userHandle: UserHandle,
        val icon: Icon?,
        val taskId: Int,
        val pendingIntentProvider: () -> PendingIntent?,
        val runningTaskProvider: (Int) -> ActivityManager.RunningTaskInfo?,
        val bubbleBarLocationProvider: () -> Any?
    )

    data class InvokeResult(
        val success: Boolean,
        val methodUsed: String? = null,
        val error: String? = null
    )

    private val PREFERRED_ENTRY_POINT_NAMES = listOf(
        "LAUNCHER",
        "ALL_APPS",
        "TASKBAR",
        "RECENTS",
        "OVERVIEW",
        "SHORTCUT",
        "APP_MENU",
        "BUBBLE_BAR",
        "UNKNOWN"
    )

    /**
     * Collects diagnostic signatures of bubble/app/task methods on the target objects.
     */
    fun describeAvailableMethods(vararg targets: Any?): String {
        val sb = StringBuilder()
        for (target in targets.filterNotNull()) {
            val clazz = target.javaClass
            sb.appendLine("Class: ${clazz.name}")
            val methods = collectAllMethods(clazz)
                .filter { m ->
                    val name = m.name.lowercase()
                    name.contains("bubble") || name.contains("inflate") || name.contains("task")
                }
                .distinctBy { signatureOf(it) }
                .sortedBy { it.name }
            for (m in methods) {
                sb.appendLine("  - ${signatureOf(m)}")
            }
        }
        return sb.toString().trim()
    }

    /**
     * Attempts to create/show an Android App Bubble using the highest-priority compatible method.
     */
    fun invokeAppBubble(
        controller: Any,
        ibubblesImpl: Any?,
        ctx: InvocationContext,
        mode: String = BubbleProtocol.MODE_AUTO
    ): InvokeResult {
        val targets = buildList {
            add(controller)
            if (ibubblesImpl != null && ibubblesImpl !== controller) {
                add(ibubblesImpl)
            }
            findFieldInstanceBySimpleName(controller, "BubblesImpl")?.let {
                if (it !== controller && it !== ibubblesImpl) add(it)
            }
            findFieldInstanceBySimpleName(controller, "IBubblesImpl")?.let {
                if (it !== controller && it !== ibubblesImpl) add(it)
            }
        }

        val errors = mutableListOf<String>()

        val strategyOrder: List<() -> InvokeResult?> = when (mode) {
            BubbleProtocol.MODE_SHOW_APP_BUBBLE -> listOf(
                { tryMethodNames(targets, listOf("showAppBubble"), ctx, errors) }
            )
            BubbleProtocol.MODE_SHOW_OR_HIDE_APP_BUBBLE -> listOf(
                { tryMethodNames(targets, listOf("showOrHideAppBubble"), ctx, errors) }
            )
            BubbleProtocol.MODE_TASK -> listOf(
                { tryTaskMethods(targets, ctx, errors) },
                { tryMethodNames(targets, listOf("showAppBubble", "showOrHideAppBubble"), ctx, errors) }
            )
            BubbleProtocol.MODE_CREATE_APP_BUBBLE -> listOf(
                { tryDirectCreateAndInflate(controller, ctx, errors) }
            )
            else -> listOf(
                // 1. Native Android 16/17/18 multi-app bubble API (used by Pixel Launcher)
                { tryMethodNames(targets, listOf("showAppBubble"), ctx, errors) },
                // 2. Newer/renamed Intent-based show/expand methods
                {
                    tryMethodNames(
                        targets,
                        listOf(
                            "showOrHideBubble",
                            "expandStackAndSelectBubbleForApp",
                            "expandStackAndSelectBubble",
                            "showBubbleForApp"
                        ),
                        ctx,
                        errors
                    )
                },
                // 3. Task-to-bubble API if a running taskId was provided
                { if (ctx.taskId > 0) tryTaskMethods(targets, ctx, errors) else null },
                // 4. Classic AOSP app bubble API (Android 14/15+)
                { tryMethodNames(targets, listOf("showOrHideAppBubble"), ctx, errors) },
                // 5. Direct Bubble.createAppBubble(...) + BubbleController.inflateAndAdd(...)
                { tryDirectCreateAndInflate(controller, ctx, errors) }
            )
        }

        for (strategy in strategyOrder) {
            val result = strategy()
            if (result != null && result.success) {
                return result
            }
        }

        val summary = if (errors.isEmpty()) {
            "No compatible BubbleController method found (mode=$mode)"
        } else {
            errors.joinToString(" | ")
        }
        return InvokeResult(success = false, error = summary)
    }

    private fun tryTaskMethods(
        targets: List<Any>,
        ctx: InvocationContext,
        errors: MutableList<String>
    ): InvokeResult? {
        if (ctx.taskId <= 0) return null
        val names = listOf(
            "moveTaskToBubble",
            "convertTaskToBubble",
            "convertToBubble",
            "createBubbleFromTask",
            "expandStackAndSelectBubble"
        )
        return tryMethodNames(targets, names, ctx, errors, requireTaskParam = true)
    }

    private fun tryMethodNames(
        targets: List<Any>,
        methodNames: List<String>,
        ctx: InvocationContext,
        errors: MutableList<String>,
        requireTaskParam: Boolean = false
    ): InvokeResult? {
        for (name in methodNames) {
            for (target in targets) {
                val candidates = collectAllMethods(target.javaClass)
                    .filter { it.name == name }
                    .distinctBy { signatureOf(it) }
                    .mapNotNull { method ->
                        val bound = bindArguments(method, target, ctx, requireTaskParam)
                        if (bound != null) Pair(method, bound) else null
                    }
                    // Prefer overloads with Intent + UserHandle and fewer unknown nulls
                    .sortedByDescending { (method, bound) -> scoreCandidate(method, bound) }

                for ((method, args) in candidates) {
                    try {
                        method.isAccessible = true
                        method.invoke(target, *args)
                        return InvokeResult(
                            success = true,
                            methodUsed = "${target.javaClass.simpleName}.${signatureOf(method)}"
                        )
                    } catch (t: Throwable) {
                        val cause = t.cause ?: t
                        errors.add("${target.javaClass.simpleName}.${signatureOf(method)}: ${cause.javaClass.simpleName}: ${cause.message}")
                    }
                }
            }
        }
        return null
    }

    private fun tryDirectCreateAndInflate(
        controller: Any,
        ctx: InvocationContext,
        errors: MutableList<String>
    ): InvokeResult? {
        return try {
            val classLoader = controller.javaClass.classLoader
            val bubbleClass = Class.forName(
                "com.android.wm.shell.bubbles.Bubble",
                false,
                classLoader
            )

            val mainExecutor = findExecutorField(controller, "mMainExecutor")
            val bgExecutor = findExecutorField(controller, "mBackgroundExecutor") ?: mainExecutor

            val bubble = createBubbleInstance(bubbleClass, ctx, mainExecutor, bgExecutor)
                ?: run {
                    errors.add("Bubble.createAppBubble: no compatible factory/constructor found")
                    return null
                }

            // Ensure the newly created app bubble expands automatically
            try {
                val setAutoExpand = bubbleClass.getMethod("setShouldAutoExpand", Boolean::class.javaPrimitiveType)
                setAutoExpand.invoke(bubble, true)
            } catch (_: Throwable) {
                // Non-fatal if method name changed
            }

            // Find BubbleController.inflateAndAdd(Bubble, boolean, boolean) or inflateAndAdd(Bubble, ...)
            val inflateMethod = collectAllMethods(controller.javaClass)
                .filter { it.name == "inflateAndAdd" }
                .firstOrNull { m ->
                    val params = m.parameterTypes
                    params.isNotEmpty() && params[0].isAssignableFrom(bubbleClass)
                }

            if (inflateMethod == null) {
                errors.add("BubbleController.inflateAndAdd not found")
                return null
            }

            val inflateArgs = Array<Any?>(inflateMethod.parameterTypes.size) { index ->
                when (index) {
                    0 -> bubble
                    1 -> true // suppressFlyout
                    2 -> false // showInShade
                    else -> defaultOptionalValue(inflateMethod.parameterTypes[index], controller, ctx)
                }
            }
            inflateMethod.isAccessible = true
            inflateMethod.invoke(controller, *inflateArgs)
            InvokeResult(
                success = true,
                methodUsed = "Bubble.createAppBubble -> ${controller.javaClass.simpleName}.${signatureOf(inflateMethod)}"
            )
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            errors.add("createAppBubble fallback: ${cause.javaClass.simpleName}: ${cause.message}")
            null
        }
    }

    private fun createBubbleInstance(
        bubbleClass: Class<*>,
        ctx: InvocationContext,
        mainExecutor: Executor?,
        bgExecutor: Executor?
    ): Any? {
        val factoryMethods = bubbleClass.declaredMethods
            .filter { it.name == "createAppBubble" }
            .sortedByDescending { it.parameterTypes.size }

        for (factory in factoryMethods) {
            val args = bindBubbleFactoryArgs(factory.parameterTypes, ctx, mainExecutor, bgExecutor)
                ?: continue
            try {
                factory.isAccessible = true
                return factory.invoke(null, *args)
            } catch (_: Throwable) {
                // Try next overload
            }
        }

        // Fallback to Bubble constructor taking (Intent, UserHandle, ...)
        val constructors = bubbleClass.declaredConstructors
            .sortedByDescending { it.parameterTypes.size }
        for (ctor in constructors) {
            val params = ctor.parameterTypes
            if (params.none { it == Intent::class.java }) continue
            val args = bindBubbleFactoryArgs(params, ctx, mainExecutor, bgExecutor) ?: continue
            try {
                ctor.isAccessible = true
                return ctor.newInstance(*args)
            } catch (_: Throwable) {
                // Try next constructor
            }
        }
        return null
    }

    private fun bindBubbleFactoryArgs(
        paramTypes: Array<Class<*>>,
        ctx: InvocationContext,
        mainExecutor: Executor?,
        bgExecutor: Executor?
    ): Array<Any?>? {
        var executorCount = 0
        val args = Array<Any?>(paramTypes.size) { i ->
            val p = paramTypes[i]
            when {
                p == Intent::class.java -> ctx.intent
                p == UserHandle::class.java -> ctx.userHandle
                p == Icon::class.java -> ctx.icon
                Executor::class.java.isAssignableFrom(p) -> {
                    val exec = if (executorCount == 0) mainExecutor else bgExecutor
                    executorCount++
                    exec ?: return null
                }
                p == Boolean::class.javaPrimitiveType || p == Boolean::class.java -> true
                else -> return null
            }
        }
        return args
    }

    internal fun bindArguments(
        method: Method,
        target: Any,
        ctx: InvocationContext,
        requireTaskParam: Boolean
    ): Array<Any?>? {
        val paramTypes = method.parameterTypes
        if (paramTypes.isEmpty()) return null

        var hasPrimaryTarget = false
        var hasTaskTarget = false

        val args = Array<Any?>(paramTypes.size) { index ->
            val p = paramTypes[index]
            when {
                p == Intent::class.java -> {
                    hasPrimaryTarget = true
                    ctx.intent
                }
                p == PendingIntent::class.java -> {
                    val pi = ctx.pendingIntentProvider() ?: return null
                    hasPrimaryTarget = true
                    pi
                }
                p == ActivityManager.RunningTaskInfo::class.java -> {
                    if (ctx.taskId <= 0) return null
                    val taskInfo = ctx.runningTaskProvider(ctx.taskId) ?: return null
                    hasPrimaryTarget = true
                    hasTaskTarget = true
                    taskInfo
                }
                p == UserHandle::class.java -> ctx.userHandle
                p == Icon::class.java -> ctx.icon
                p == Int::class.javaPrimitiveType || p == Int::class.java -> {
                    if (requireTaskParam && ctx.taskId > 0) {
                        hasPrimaryTarget = true
                        hasTaskTarget = true
                        ctx.taskId
                    } else if (ctx.taskId > 0) {
                        ctx.taskId
                    } else {
                        return null
                    }
                }
                p == Boolean::class.javaPrimitiveType || p == Boolean::class.java -> true
                p.isEnum -> resolveEnumParam(p, target, ctx)
                isBubbleBarLocation(p) -> ctx.bubbleBarLocationProvider() ?: resolveLocationObject(p)
                isNullableOptionalParam(p) -> null
                else -> return null
            }
        }

        if (!hasPrimaryTarget) return null
        if (requireTaskParam && !hasTaskTarget) return null
        return args
    }

    private fun scoreCandidate(method: Method, args: Array<Any?>): Int {
        var score = 0
        val params = method.parameterTypes
        if (params.any { it == Intent::class.java }) score += 100
        if (params.any { it == UserHandle::class.java }) score += 50
        if (params.any { isBubbleBarLocation(it) }) score += 20
        if (params.any { it.isEnum }) score += 15
        if (params.any { it == Icon::class.java }) score += 10
        // Slight penalty for null arguments so richer matches win
        score -= args.count { it == null } * 2
        return score
    }

    private fun resolveEnumParam(enumClass: Class<*>, target: Any, ctx: InvocationContext): Any? {
        if (isBubbleBarLocation(enumClass)) {
            ctx.bubbleBarLocationProvider()?.takeIf { enumClass.isInstance(it) }?.let { return it }
            val constants = enumClass.enumConstants ?: return null
            return constants.firstOrNull { (it as Enum<*>).name == "DEFAULT" }
                ?: constants.firstOrNull { (it as Enum<*>).name == "RIGHT" }
                ?: constants.firstOrNull()
        }

        val constants = enumClass.enumConstants ?: return null
        for (preferred in PREFERRED_ENTRY_POINT_NAMES) {
            val exact = constants.firstOrNull { (it as Enum<*>).name.equals(preferred, ignoreCase = true) }
            if (exact != null) return exact
            val contains = constants.firstOrNull { (it as Enum<*>).name.contains(preferred, ignoreCase = true) }
            if (contains != null) return contains
        }
        return constants.firstOrNull()
    }

    private fun resolveLocationObject(clazz: Class<*>): Any? {
        if (clazz.isEnum) {
            val constants = clazz.enumConstants ?: return null
            return constants.firstOrNull { (it as Enum<*>).name == "DEFAULT" }
                ?: constants.firstOrNull()
        }
        return try {
            clazz.getField("DEFAULT").get(null)
        } catch (_: Throwable) {
            null
        }
    }

    private fun defaultOptionalValue(p: Class<*>, target: Any, ctx: InvocationContext): Any? = when {
        p == Boolean::class.javaPrimitiveType || p == Boolean::class.java -> false
        p == Int::class.javaPrimitiveType || p == Int::class.java -> 0
        p.isEnum -> resolveEnumParam(p, target, ctx)
        isBubbleBarLocation(p) -> ctx.bubbleBarLocationProvider() ?: resolveLocationObject(p)
        else -> null
    }

    private fun isBubbleBarLocation(clazz: Class<*>): Boolean {
        val name = clazz.simpleName
        return name.contains("BubbleBarLocation", ignoreCase = true)
    }

    private fun isNullableOptionalParam(clazz: Class<*>): Boolean {
        val name = clazz.simpleName
        return clazz == Icon::class.java ||
            clazz == Point::class.java ||
            clazz == Rect::class.java ||
            clazz == Runnable::class.java ||
            name.contains("BubbleBarLocation", ignoreCase = true) ||
            name.contains("DropTarget", ignoreCase = true) ||
            name.contains("Callback", ignoreCase = true)
    }

    private fun findExecutorField(obj: Any, fieldName: String): Executor? {
        var clazz: Class<*>? = obj.javaClass
        while (clazz != null) {
            try {
                val f = clazz.getDeclaredField(fieldName)
                f.isAccessible = true
                val value = f.get(obj)
                if (value is Executor) return value
            } catch (_: NoSuchFieldException) {
            }
            clazz = clazz.superclass
        }
        return null
    }

    private fun findFieldInstanceBySimpleName(obj: Any, simpleName: String): Any? {
        var clazz: Class<*>? = obj.javaClass
        while (clazz != null) {
            for (field in clazz.declaredFields) {
                if (field.type.simpleName == simpleName) {
                    try {
                        field.isAccessible = true
                        val value = field.get(obj)
                        if (value != null) return value
                    } catch (_: Throwable) {
                    }
                }
            }
            clazz = clazz.superclass
        }
        return null
    }

    internal fun collectAllMethods(clazz: Class<*>): List<Method> {
        val result = mutableListOf<Method>()
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            result.addAll(current.declaredMethods)
            current = current.superclass
        }
        return result
    }

    fun signatureOf(method: Method): String {
        val params = method.parameterTypes.joinToString(", ") { it.simpleName }
        return "${method.name}($params)"
    }
}

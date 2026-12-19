package com.quickbubble.xposed

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.UserHandle
import android.util.Log
import com.quickbubble.common.BubbleProtocol
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.Collections
import java.util.concurrent.Executor

/**
 * Modern libxposed API 102 module scoped to `com.android.systemui`.
 *
 * Uses API 102 capabilities:
 * - [XposedModule] lifecycle ([onModuleLoaded], [onPackageReady])
 * - Named, protective Interceptor hooks (`ExceptionMode.PROTECTIVE`, `HookBuilder.setId`)
 * - Live Hot Reloading ([onHotReloading], [onHotReloaded], `HookHandle.replaceHook`) so module
 *   updates apply inside running SystemUI without rebooting or losing the captured BubbleController
 * - [getRemotePreferences] so Tasker broadcasts honor QuickBubble's configured API strategy
 */
class BubbleHookEntry : XposedModule() {

    companion object {
        private const val TAG = "QuickBubble"
        private const val BUBBLE_CONTROLLER_CLASS = "com.android.wm.shell.bubbles.BubbleController"
        private const val IBUBBLES_IMPL_CLASS = "com.android.wm.shell.bubbles.BubbleController\$IBubblesImpl"

        private const val HOOK_PREFIX_CONTROLLER_CTOR = "bubble_controller_ctor#"
        private const val HOOK_PREFIX_CONTROLLER_INIT = "bubble_controller_on_init#"
        private const val HOOK_PREFIX_IBUBBLES_CTOR = "ibubbles_impl_ctor#"

        // Keys for classloader-neutral hot-reload state transfer
        private const val STATE_CONTROLLER = "bubbleController"
        private const val STATE_IBUBBLES = "iBubblesImpl"
        private const val STATE_CONTEXT = "systemUiContext"
        private const val STATE_GENERATION = "reloadGeneration"
    }

    @Volatile
    private var bubbleControllerRef: Any? = null

    @Volatile
    private var iBubblesImplRef: Any? = null

    @Volatile
    private var systemUiContextRef: Context? = null

    @Volatile
    private var reloadGeneration: Int = 0

    private val receiverLock = Any()
    private var registeredReceiver: BroadcastReceiver? = null
    private var registeredAppContext: Context? = null

    private val activeHandles = Collections.synchronizedList(mutableListOf<XposedInterface.HookHandle>())

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        log(
            Log.INFO,
            TAG,
            "Module loaded in ${param.processName} on $frameworkName $frameworkVersion " +
                "(libxposed API $apiVersion, Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})"
        )
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != BubbleProtocol.SYSTEMUI_PACKAGE || !param.isFirstPackage) return

        val classLoader = param.classLoader
        val controllerClass = loadClassOrNull(classLoader, BUBBLE_CONTROLLER_CLASS)
        if (controllerClass == null) {
            log(Log.ERROR, TAG, "$BUBBLE_CONTROLLER_CLASS not found in SystemUI!")
            return
        }

        // Hook all BubbleController constructors with named protective interceptors
        controllerClass.declaredConstructors.forEachIndexed { idx, ctor ->
            val handle = hook(ctor)
                .setId("$HOOK_PREFIX_CONTROLLER_CTOR$idx")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(bubbleControllerCtorHooker())
            activeHandles.add(handle)
        }

        // Hook BubbleController.onInit() if present
        controllerClass.declaredMethods
            .filter { it.name == "onInit" }
            .forEachIndexed { idx, method ->
                val handle = hook(method)
                    .setId("$HOOK_PREFIX_CONTROLLER_INIT$idx")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(bubbleControllerInitHooker())
                activeHandles.add(handle)
            }

        // Backup: hook BubbleController$IBubblesImpl constructors
        val ibubblesClass = loadClassOrNull(classLoader, IBUBBLES_IMPL_CLASS)
        ibubblesClass?.declaredConstructors?.forEachIndexed { idx, ctor ->
            val handle = hook(ctor)
                .setId("$HOOK_PREFIX_IBUBBLES_CTOR$idx")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(iBubblesImplCtorHooker())
            activeHandles.add(handle)
        }

        log(Log.INFO, TAG, "Installed ${activeHandles.size} protective API 102 hooks in SystemUI")
    }

    /**
     * API 102 Hot Reloading (outgoing generation):
     * Unregisters the old BroadcastReceiver (preventing ClassLoader/DEX leaks and duplicate
     * handling) and saves classloader-neutral SystemUI object references for the incoming generation.
     */
    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean {
        log(Log.INFO, TAG, "Hot reload requested (gen=$reloadGeneration); transferring state cleanly")
        unregisterBridgeReceiver()

        // All values belong to Android framework or SystemUI classloaders (classloader-neutral)
        val state = HashMap<String, Any?>(4).apply {
            put(STATE_CONTROLLER, bubbleControllerRef)
            put(STATE_IBUBBLES, iBubblesImplRef)
            put(STATE_CONTEXT, systemUiContextRef)
            put(STATE_GENERATION, reloadGeneration)
        }
        param.setSavedInstanceState(state)
        return true
    }

    /**
     * API 102 Hot Reloaded (incoming generation):
     * Restores the live BubbleController & Context immediately, re-registers the new BroadcastReceiver,
     * and atomically replaces every previous-generation hook via [XposedInterface.HookHandle.replaceHook].
     */
    override fun onHotReloaded(param: XposedModuleInterface.HotReloadedParam) {
        val state = param.savedInstanceState as? Map<*, *>
        if (state != null) {
            bubbleControllerRef = state[STATE_CONTROLLER]
            iBubblesImplRef = state[STATE_IBUBBLES]
            systemUiContextRef = state[STATE_CONTEXT] as? Context
            val prevGen = (state[STATE_GENERATION] as? Int) ?: 0
            reloadGeneration = prevGen + 1
        } else {
            reloadGeneration += 1
        }

        // Atomically replace old hooks with this generation's hookers using stable hook IDs
        var replaced = 0
        for (oldHandle in param.oldHookHandles) {
            val hooker = hookerForId(oldHandle.id)
            if (hooker != null) {
                try {
                    val newHandle = oldHandle.replaceHook(hooker)
                    activeHandles.add(newHandle)
                    replaced++
                } catch (t: Throwable) {
                    log(Log.WARN, TAG, "Failed to replace hook ${oldHandle.id}: ${t.message}", t)
                }
            } else {
                try {
                    oldHandle.unhook()
                } catch (_: Throwable) {
                }
            }
        }

        // Re-register our BroadcastReceiver immediately using the restored SystemUI Context
        systemUiContextRef?.let { registerBridgeReceiverIfNeeded(it) }

        log(
            Log.INFO,
            TAG,
            "Hot reload complete (gen=$reloadGeneration): replaced $replaced hooks, " +
                "controllerRestored=${bubbleControllerRef != null}, receiverActive=${registeredReceiver != null}"
        )
    }

    private fun hookerForId(id: String?): XposedInterface.Hooker? = when {
        id == null -> null
        id.startsWith(HOOK_PREFIX_CONTROLLER_CTOR) -> bubbleControllerCtorHooker()
        id.startsWith(HOOK_PREFIX_CONTROLLER_INIT) -> bubbleControllerInitHooker()
        id.startsWith(HOOK_PREFIX_IBUBBLES_CTOR) -> iBubblesImplCtorHooker()
        else -> null
    }

    private fun bubbleControllerCtorHooker() = XposedInterface.Hooker { chain ->
        val result = chain.proceed()
        val controller = chain.thisObject
        if (controller != null) {
            bubbleControllerRef = controller
            val ctx = extractContext(controller, chain.args)
            if (ctx != null) {
                systemUiContextRef = ctx
                registerBridgeReceiverIfNeeded(ctx)
            }
            log(Log.INFO, TAG, "Captured BubbleController: ${controller.javaClass.name}")
        }
        result
    }

    private fun bubbleControllerInitHooker() = XposedInterface.Hooker { chain ->
        val result = chain.proceed()
        val controller = chain.thisObject
        if (controller != null) {
            bubbleControllerRef = controller
            val ctx = systemUiContextRef ?: extractContext(controller, null)
            if (ctx != null) {
                systemUiContextRef = ctx
                registerBridgeReceiverIfNeeded(ctx)
            }
        }
        result
    }

    private fun iBubblesImplCtorHooker() = XposedInterface.Hooker { chain ->
        val result = chain.proceed()
        val impl = chain.thisObject
        if (impl != null) {
            iBubblesImplRef = impl
            if (bubbleControllerRef == null) {
                val controller = extractControllerFromImpl(impl, chain.args)
                if (controller != null) {
                    bubbleControllerRef = controller
                    val ctx = extractContext(controller, null)
                    if (ctx != null) {
                        systemUiContextRef = ctx
                        registerBridgeReceiverIfNeeded(ctx)
                    }
                }
            }
            log(Log.INFO, TAG, "Captured IBubblesImpl instance")
        }
        result
    }

    private fun registerBridgeReceiverIfNeeded(context: Context) {
        synchronized(receiverLock) {
            if (registeredReceiver != null) return

            val appContext = context.applicationContext ?: context
            val filter = IntentFilter().apply {
                addAction(BubbleProtocol.ACTION_BUBBLE_APP)
                addAction(BubbleProtocol.ACTION_GET_RECENT_TASKS)
                addAction(BubbleProtocol.ACTION_INSPECT)
            }

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    when (intent.action) {
                        BubbleProtocol.ACTION_BUBBLE_APP -> handleBubbleApp(ctx, intent)
                        BubbleProtocol.ACTION_GET_RECENT_TASKS -> handleGetRecentTasks(ctx, intent, this)
                        BubbleProtocol.ACTION_INSPECT -> handleInspect(intent)
                    }
                }
            }

            try {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                registeredReceiver = receiver
                registeredAppContext = appContext
                log(Log.INFO, TAG, "Registered BroadcastReceiver in SystemUI (gen=$reloadGeneration)")
            } catch (t: Throwable) {
                log(Log.ERROR, TAG, "Failed to register BroadcastReceiver: ${t.message}", t)
            }
        }
    }

    private fun unregisterBridgeReceiver() {
        synchronized(receiverLock) {
            val receiver = registeredReceiver ?: return
            val appCtx = registeredAppContext
            registeredReceiver = null
            registeredAppContext = null
            try {
                appCtx?.unregisterReceiver(receiver)
                log(Log.INFO, TAG, "Unregistered BroadcastReceiver before hot reload")
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "Error unregistering BroadcastReceiver: ${t.message}", t)
            }
        }
    }

    private fun handleBubbleApp(context: Context, intent: Intent) {
        val resultReceiver = intent.getParcelableExtra(
            BubbleProtocol.EXTRA_RESULT_RECEIVER,
            ResultReceiver::class.java
        )

        val controller = bubbleControllerRef
        if (controller == null) {
            sendError(resultReceiver, "BubbleController not captured yet")
            return
        }

        val rawPkg = intent.getStringExtra(BubbleProtocol.EXTRA_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() }
        val rawComponent = intent.getStringExtra(BubbleProtocol.EXTRA_COMPONENT)?.trim()?.takeIf { it.isNotEmpty() }
        val component = rawComponent?.let { ComponentName.unflattenFromString(it) }
        val packageName = rawPkg ?: component?.packageName

        if (packageName.isNullOrEmpty()) {
            sendError(resultReceiver, "Missing 'package' (or 'component') extra")
            return
        }

        val taskId = intent.getIntExtra(BubbleProtocol.EXTRA_TASK_ID, -1)
        val userId = intent.getIntExtra(BubbleProtocol.EXTRA_USER_ID, -1).let {
            if (it >= 0) it else getCurrentUserId()
        }

        // Prefer explicit intent extra, else fall back to API 102 RemotePreferences, else Auto
        val mode = intent.getStringExtra(BubbleProtocol.EXTRA_METHOD_OVERRIDE)
            ?.takeIf { it.isNotBlank() }
            ?: readRemoteMethodOverride()
            ?: BubbleProtocol.MODE_AUTO

        val userHandle = RecentTasksProvider.createUserHandle(userId)
        val launchIntent = buildLaunchIntent(context, packageName, component, userHandle)
        if (launchIntent == null) {
            sendError(resultReceiver, "Could not resolve launch intent for $packageName (user=$userId)")
            return
        }

        val appIcon = loadAppIcon(context, packageName, userHandle)
        val invCtx = BubbleMethodResolver.InvocationContext(
            intent = launchIntent,
            userHandle = userHandle,
            icon = appIcon,
            taskId = taskId,
            pendingIntentProvider = { buildPendingIntent(context, launchIntent, userHandle) },
            runningTaskProvider = { id ->
                RecentTasksProvider.findRunningTask(id) { msg -> log(Log.WARN, TAG, msg) }
            },
            bubbleBarLocationProvider = { readBubbleBarLocation(controller) }
        )

        val executor = findMainExecutor(controller)
        val work = Runnable {
            val result = BubbleMethodResolver.invokeAppBubble(
                controller = controller,
                ibubblesImpl = iBubblesImplRef,
                ctx = invCtx,
                mode = mode
            )
            if (result.success) {
                log(Log.INFO, TAG, "Bubbled $packageName via ${result.methodUsed} (mode=$mode)")
                resultReceiver?.send(
                    BubbleProtocol.RESULT_OK,
                    Bundle().apply {
                        putBoolean(BubbleProtocol.KEY_OK, true)
                        putString(BubbleProtocol.KEY_METHOD_USED, result.methodUsed)
                    }
                )
            } else {
                log(Log.WARN, TAG, "Failed to bubble $packageName: ${result.error}")
                sendError(resultReceiver, result.error ?: "Unknown BubbleController error")
            }
        }

        if (executor != null) {
            executor.execute(work)
        } else {
            Handler(Looper.getMainLooper()).post(work)
        }
    }

    private fun handleGetRecentTasks(context: Context, intent: Intent, receiver: BroadcastReceiver) {
        val resultReceiver = intent.getParcelableExtra(
            BubbleProtocol.EXTRA_RESULT_RECEIVER,
            ResultReceiver::class.java
        ) ?: return

        if (!isAuthorizedForRecentTasks(intent, receiver)) {
            sendError(resultReceiver, "Unauthorized caller for GET_RECENT_TASKS")
            return
        }

        val maxItems = intent.getIntExtra(BubbleProtocol.EXTRA_MAX_ITEMS, 20).coerceIn(1, 50)
        val skipCurrent = intent.getBooleanExtra(BubbleProtocol.EXTRA_SKIP_CURRENT, false)

        try {
            val items = RecentTasksProvider.getRecentApps(context, maxItems, skipCurrent) { msg ->
                log(Log.WARN, TAG, msg)
            }
            val bundle = Bundle().apply {
                putBoolean(BubbleProtocol.KEY_OK, true)
                putStringArrayList(BubbleProtocol.KEY_PACKAGES, ArrayList(items.map { it.packageName }))
                putStringArrayList(BubbleProtocol.KEY_COMPONENTS, ArrayList(items.map { it.componentName ?: "" }))
                putStringArrayList(BubbleProtocol.KEY_LABELS, ArrayList(items.map { it.label }))
                putIntegerArrayList(BubbleProtocol.KEY_TASK_IDS, ArrayList(items.map { it.taskId }))
                putIntegerArrayList(BubbleProtocol.KEY_USER_IDS, ArrayList(items.map { it.userId }))
            }
            resultReceiver.send(BubbleProtocol.RESULT_OK, bundle)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "handleGetRecentTasks failed: ${t.message}", t)
            sendError(resultReceiver, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun handleInspect(intent: Intent) {
        val resultReceiver = intent.getParcelableExtra(
            BubbleProtocol.EXTRA_RESULT_RECEIVER,
            ResultReceiver::class.java
        )
        val controller = bubbleControllerRef
        val diag = if (controller != null) {
            BubbleMethodResolver.describeAvailableMethods(controller, iBubblesImplRef)
        } else {
            "BubbleController not captured yet"
        }
        log(
            Log.INFO,
            TAG,
            "INSPECT -> hooked=${controller != null}, gen=$reloadGeneration, hooks=${activeHandles.size}"
        )
        resultReceiver?.send(
            if (controller != null) BubbleProtocol.RESULT_OK else BubbleProtocol.RESULT_ERROR,
            Bundle().apply {
                putBoolean(BubbleProtocol.KEY_OK, controller != null)
                putBoolean(BubbleProtocol.KEY_HOOKED, controller != null)
                putString(BubbleProtocol.KEY_ANDROID_RELEASE, Build.VERSION.RELEASE)
                putInt(BubbleProtocol.KEY_SDK_INT, Build.VERSION.SDK_INT)
                putString(BubbleProtocol.KEY_FRAMEWORK_NAME, frameworkName)
                putString(BubbleProtocol.KEY_FRAMEWORK_VERSION, frameworkVersion)
                putInt(BubbleProtocol.KEY_API_VERSION, apiVersion)
                putInt(BubbleProtocol.KEY_RELOAD_GENERATION, reloadGeneration)
                putInt(BubbleProtocol.KEY_ACTIVE_HOOKS, activeHandles.size)
                putString(BubbleProtocol.KEY_DIAGNOSTICS, diag)
            }
        )
    }

    private fun readRemoteMethodOverride(): String? {
        return try {
            getRemotePreferences(BubbleProtocol.REMOTE_PREFS_GROUP)
                .getString(BubbleProtocol.PREF_METHOD_OVERRIDE, null)
        } catch (_: Throwable) {
            null
        }
    }

    private fun isAuthorizedForRecentTasks(intent: Intent, receiver: BroadcastReceiver): Boolean {
        val allowedPackages = setOf(
            BubbleProtocol.MODULE_PACKAGE,
            BubbleProtocol.TASKER_PACKAGE,
            "com.android.shell"
        )

        if (Build.VERSION.SDK_INT >= 34) {
            try {
                val sentPkg = receiver.sentFromPackage
                if (sentPkg != null && sentPkg in allowedPackages) return true
                val sentUid = receiver.sentFromUid
                if (sentUid == 0 || sentUid == 1000 || sentUid == 2000) return true
            } catch (_: Throwable) {
            }
        }

        val token = intent.getParcelableExtra(
            BubbleProtocol.EXTRA_CALLER_TOKEN,
            PendingIntent::class.java
        )
        val creatorPkg = token?.creatorPackage
        return creatorPkg != null && creatorPkg in allowedPackages
    }

    private fun buildLaunchIntent(
        context: Context,
        packageName: String,
        preferredComponent: ComponentName?,
        userHandle: UserHandle
    ): Intent? {
        try {
            val launcherApps = context.getSystemService(LauncherApps::class.java)
            val activities = launcherApps?.getActivityList(packageName, userHandle)
            if (!activities.isNullOrEmpty()) {
                val chosen = preferredComponent?.let { pref ->
                    activities.firstOrNull { it.componentName == pref }
                } ?: activities[0]
                return Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = chosen.componentName
                    `package` = packageName
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
            }
        } catch (_: Throwable) {
        }

        try {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.`package` = packageName
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return launch
            }
        } catch (_: Throwable) {
        }

        if (preferredComponent != null) {
            return Intent(Intent.ACTION_MAIN).apply {
                component = preferredComponent
                `package` = packageName
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        return null
    }

    private fun buildPendingIntent(
        context: Context,
        launchIntent: Intent,
        userHandle: UserHandle
    ): PendingIntent? {
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return try {
            val method = PendingIntent::class.java.getMethod(
                "getActivityAsUser",
                Context::class.java,
                Int::class.javaPrimitiveType,
                Intent::class.java,
                Int::class.javaPrimitiveType,
                Bundle::class.java,
                UserHandle::class.java
            )
            method.invoke(null, context, 0, launchIntent, flags, null, userHandle) as? PendingIntent
        } catch (_: Throwable) {
            try {
                PendingIntent.getActivity(context, 0, launchIntent, flags)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun loadAppIcon(context: Context, packageName: String, userHandle: UserHandle): Icon? {
        val drawable: Drawable = try {
            val launcherApps = context.getSystemService(LauncherApps::class.java)
            val activities = launcherApps?.getActivityList(packageName, userHandle)
            if (!activities.isNullOrEmpty()) {
                activities[0].getIcon(0)
            } else {
                context.packageManager.getApplicationIcon(packageName)
            }
        } catch (_: Throwable) {
            return null
        }

        return try {
            val bitmap = drawableToBitmap(drawable)
            if (drawable is AdaptiveIconDrawable) {
                Icon.createWithAdaptiveBitmap(bitmap)
            } else {
                Icon.createWithBitmap(bitmap)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 128
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 128
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun loadClassOrNull(classLoader: ClassLoader, name: String): Class<*>? {
        return try {
            classLoader.loadClass(name)
        } catch (_: ClassNotFoundException) {
            null
        }
    }

    private fun readFieldValue(obj: Any, fieldName: String): Any? {
        var clazz: Class<*>? = obj.javaClass
        while (clazz != null) {
            try {
                val f = clazz.getDeclaredField(fieldName)
                f.isAccessible = true
                return f.get(obj)
            } catch (_: NoSuchFieldException) {
            } catch (_: Throwable) {
                return null
            }
            clazz = clazz.superclass
        }
        return null
    }

    private fun extractContext(controller: Any, ctorArgs: List<Any?>?): Context? {
        (readFieldValue(controller, "mContext") as? Context)?.let { return it }
        ctorArgs?.firstOrNull { it is Context }?.let { return it as Context }

        var clazz: Class<*>? = controller.javaClass
        while (clazz != null) {
            for (field in clazz.declaredFields) {
                if (Context::class.java.isAssignableFrom(field.type)) {
                    try {
                        field.isAccessible = true
                        val value = field.get(controller)
                        if (value is Context) return value
                    } catch (_: Throwable) {
                    }
                }
            }
            clazz = clazz.superclass
        }
        return null
    }

    private fun extractControllerFromImpl(impl: Any, ctorArgs: List<Any?>?): Any? {
        for (fieldName in listOf("mController", "this\$0")) {
            val obj = readFieldValue(impl, fieldName)
            if (obj != null && obj.javaClass.name == BUBBLE_CONTROLLER_CLASS) return obj
        }
        return ctorArgs?.firstOrNull { it != null && it.javaClass.name == BUBBLE_CONTROLLER_CLASS }
    }

    private fun findMainExecutor(controller: Any): Executor? {
        for (fieldName in listOf("mMainExecutor", "mainExecutor")) {
            (readFieldValue(controller, fieldName) as? Executor)?.let { return it }
        }
        return null
    }

    private fun readBubbleBarLocation(controller: Any): Any? {
        return try {
            val m = BubbleMethodResolver.collectAllMethods(controller.javaClass)
                .firstOrNull { it.name == "getBubbleBarLocation" && it.parameterTypes.isEmpty() }
            m?.apply { isAccessible = true }?.invoke(controller)
        } catch (_: Throwable) {
            null
        }
    }

    private fun getCurrentUserId(): Int {
        return try {
            val m = ActivityManager::class.java.getDeclaredMethod("getCurrentUser")
            m.invoke(null) as Int
        } catch (_: Throwable) {
            0
        }
    }

    private fun sendError(receiver: ResultReceiver?, message: String) {
        receiver?.send(
            BubbleProtocol.RESULT_ERROR,
            Bundle().apply {
                putBoolean(BubbleProtocol.KEY_OK, false)
                putString(BubbleProtocol.KEY_ERROR, message)
            }
        )
    }
}

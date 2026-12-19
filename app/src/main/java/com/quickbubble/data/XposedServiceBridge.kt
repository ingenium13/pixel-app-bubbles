package com.quickbubble.data

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.quickbubble.common.BubbleProtocol
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.HotReloadResult
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages the libxposed API 102 [XposedService] binder connection for:
 * - Framework/API status & running [HookedTarget] inspection
 * - One-tap live Hot Reload (`XposedService.hotReloadModule`)
 * - Scope inspection & `requestScope`
 * - RemotePreferences sync (`XposedService.getRemotePreferences`)
 */
object XposedServiceBridge {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initialized = AtomicBoolean(false)
    private val listeners = CopyOnWriteArraySet<(XposedService?) -> Unit>()

    @Volatile
    var currentService: XposedService? = null
        private set

    fun ensureRegistered() {
        if (!initialized.compareAndSet(false, true)) return
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                currentService = service
                notifyListeners(service)
            }

            override fun onServiceDied(service: XposedService) {
                if (currentService === service) {
                    currentService = null
                }
                notifyListeners(null)
            }
        })
    }

    fun addListener(listener: (XposedService?) -> Unit) {
        ensureRegistered()
        listeners.add(listener)
        listener(currentService)
    }

    fun removeListener(listener: (XposedService?) -> Unit) {
        listeners.remove(listener)
    }

    fun syncRemoteMethodOverride(mode: String): Boolean {
        val service = currentService ?: return false
        return try {
            service.getRemotePreferences(BubbleProtocol.REMOTE_PREFS_GROUP)
                .edit()
                .putString(BubbleProtocol.PREF_METHOD_OVERRIDE, mode)
                .apply()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun requestSystemUiScope(callback: (approved: Boolean, message: String) -> Unit) {
        val service = currentService
        if (service == null) {
            callback(false, "XposedService not connected")
            return
        }
        try {
            service.requestScope(
                listOf(BubbleProtocol.SYSTEMUI_PACKAGE),
                object : XposedService.OnScopeEventListener {
                    override fun onScopeRequestApproved(approved: List<String>) {
                        mainHandler.post {
                            callback(true, "Approved scope: ${approved.joinToString(", ")}")
                        }
                    }

                    override fun onScopeRequestFailed(message: String) {
                        mainHandler.post {
                            callback(false, message)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            callback(false, t.message ?: t.javaClass.simpleName)
        }
    }

    fun hotReloadRunningTargets(callback: (succeeded: Boolean, summary: String) -> Unit) {
        val service = currentService
        if (service == null) {
            callback(false, "XposedService not connected. Enable QuickBubble in LSPosed Manager.")
            return
        }
        val targets: List<HookedTarget> = try {
            service.runningTargets
        } catch (t: Throwable) {
            callback(false, "Failed to query running targets: ${t.message}")
            return
        }

        if (targets.isEmpty()) {
            callback(false, "No running hooked targets found yet (reboot once after initial enable).")
            return
        }

        val target = targets.firstOrNull { it.processName == BubbleProtocol.SYSTEMUI_PACKAGE }
            ?: targets.first()

        try {
            val extras = Bundle().apply {
                putString("trigger", "manual_settings")
            }
            service.hotReloadModule(target, extras) { reloadedTarget, result ->
                val ok = result.status() == HotReloadResult.Status.SUCCEEDED
                val msg = buildString {
                    append("${reloadedTarget.processName} (pid ${reloadedTarget.pid}): ${result.status()}")
                    if (!result.message().isNullOrBlank()) {
                        append(" — ${result.message()}")
                    }
                }
                mainHandler.post { callback(ok, msg) }
            }
        } catch (t: Throwable) {
            callback(false, "Hot reload call failed: ${t.message}")
        }
    }

    fun formatServiceSummary(service: XposedService?): String {
        if (service == null) {
            return "XposedService: Not bound (enable module in LSPosed API 102+ manager)"
        }
        val inScope = try {
            BubbleProtocol.SYSTEMUI_PACKAGE in service.scope
        } catch (_: Throwable) {
            false
        }
        val targets = try {
            service.runningTargets
        } catch (_: Throwable) {
            emptyList()
        }
        val targetLines = if (targets.isEmpty()) {
            "none (reboot once after initial install)"
        } else {
            targets.joinToString("; ") { t ->
                "${t.processName}[pid=${t.pid}, state=${t.state}, v${t.loadedVersionCode}]"
            }
        }
        return "${service.frameworkName} ${service.frameworkVersion} (API ${service.apiVersion})\n" +
            "SystemUI in scope: $inScope\n" +
            "Targets: $targetLines"
    }

    private fun notifyListeners(service: XposedService?) {
        mainHandler.post {
            for (l in listeners) {
                l(service)
            }
        }
    }
}

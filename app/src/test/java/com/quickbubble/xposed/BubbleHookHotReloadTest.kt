package com.quickbubble.xposed

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.ParcelFileDescriptor
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method

class BubbleHookHotReloadTest {

    private class FakeHookHandle(
        private val hookId: String,
        private val exec: Executable
    ) : XposedInterface.HookHandle {
        var replacedWith: XposedInterface.Hooker? = null
        var unhooked = false

        override fun getExecutable(): Executable = exec
        override fun getId(): String = hookId
        override fun unhook() {
            unhooked = true
        }

        override fun replaceHook(hooker: XposedInterface.Hooker): XposedInterface.HookHandle {
            replacedWith = hooker
            return FakeHookHandle(hookId, exec)
        }
    }

    private class FakeFramework : XposedInterface {
        override fun getApiVersion(): Int = XposedInterface.API_102
        override fun getFrameworkName(): String = "LSPosed"
        override fun getFrameworkVersion(): String = "1.10.2"
        override fun getFrameworkVersionCode(): Long = 10200L
        override fun getFrameworkProperties(): Long = 0L
        override fun hook(origin: Executable): XposedInterface.HookBuilder =
            throw UnsupportedOperationException()
        override fun hookClassInitializer(origin: Class<*>): XposedInterface.HookBuilder =
            throw UnsupportedOperationException()
        override fun deoptimize(executable: Executable): Boolean = true
        override fun getInvoker(method: Method): XposedInterface.Invoker<*, Method> =
            throw UnsupportedOperationException()
        override fun <T : Any?> getInvoker(constructor: Constructor<T>): XposedInterface.CtorInvoker<T> =
            throw UnsupportedOperationException()
        override fun log(priority: Int, tag: String?, msg: String) {}
        override fun log(priority: Int, tag: String?, msg: String, tr: Throwable?) {}
        override fun getModuleApplicationInfo(): ApplicationInfo = ApplicationInfo()
        override fun getRemotePreferences(group: String): SharedPreferences =
            throw UnsupportedOperationException()
        override fun listRemoteFiles(): Array<String> = emptyArray()
        override fun openRemoteFile(name: String): ParcelFileDescriptor =
            throw UnsupportedOperationException()
    }

    @Test
    fun hotReloadTransfersCapturedControllerAndAtomicallyReplacesHooks() {
        val fakeFramework = FakeFramework()
        val oldGen = BubbleHookEntry().apply { attachFramework(fakeFramework) {} }
        val fakeController = Any()

        // Simulate captured BubbleController in generation 0
        val controllerField = BubbleHookEntry::class.java.getDeclaredField("bubbleControllerRef").apply {
            isAccessible = true
        }
        controllerField.set(oldGen, fakeController)

        var savedState: Any? = null
        val reloadingParam = object : XposedModuleInterface.HotReloadingParam {
            override fun getExtras(): Bundle = Bundle()
            override fun setSavedInstanceState(state: Any?) {
                savedState = state
            }
        }

        val approved = oldGen.onHotReloading(reloadingParam)
        assertTrue("onHotReloading should approve reload", approved)
        assertNotNull("savedState should be populated", savedState)

        // Incoming generation 1
        val newGen = BubbleHookEntry().apply { attachFramework(fakeFramework) {} }
        val sampleExec: Executable = Any::class.java.getDeclaredConstructor()
        val ctorHandle = FakeHookHandle("bubble_controller_ctor#0", sampleExec)
        val initHandle = FakeHookHandle("bubble_controller_on_init#0", sampleExec)
        val unknownHandle = FakeHookHandle("legacy_obsolete_hook", sampleExec)

        val reloadedParam = object : XposedModuleInterface.HotReloadedParam {
            override fun isSystemServer(): Boolean = false
            override fun getProcessName(): String = "com.android.systemui"
            override fun getExtras(): Bundle = Bundle()
            override fun getSavedInstanceState(): Any? = savedState
            override fun getOldHookHandles(): List<XposedInterface.HookHandle> =
                listOf(ctorHandle, initHandle, unknownHandle)
        }

        newGen.onHotReloaded(reloadedParam)

        // Verify live BubbleController reference survived hot reload intact
        assertSame(fakeController, controllerField.get(newGen))

        // Verify reloadGeneration incremented to 1
        val genField = BubbleHookEntry::class.java.getDeclaredField("reloadGeneration").apply {
            isAccessible = true
        }
        assertEquals(1, genField.getInt(newGen))

        // Verify known hook handles were atomically replaced and unknown handle unhooked
        assertNotNull("ctor hook should be replaced", ctorHandle.replacedWith)
        assertNotNull("onInit hook should be replaced", initHandle.replacedWith)
        assertTrue("unknown hook should be unhooked", unknownHandle.unhooked)
    }
}

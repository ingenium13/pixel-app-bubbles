package com.quickbubble.xposed

import android.content.Intent
import android.graphics.drawable.Icon
import android.os.UserHandle
import com.quickbubble.common.BubbleProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleMethodResolverTest {

    enum class FakeEntryPoint { UNKNOWN, NOTIFICATION, LAUNCHER, TASKBAR }
    enum class FakeBubbleBarLocation { DEFAULT, LEFT, RIGHT }

    class FakeAndroid18BubbleController {
        var lastIntent: Intent? = null
        var lastUser: UserHandle? = null
        var lastEntryPoint: FakeEntryPoint? = null
        var lastLocation: FakeBubbleBarLocation? = null
        var lastMethod: String? = null

        fun getBubbleBarLocation(): FakeBubbleBarLocation = FakeBubbleBarLocation.RIGHT

        fun showAppBubble(
            intent: Intent,
            user: UserHandle,
            entryPoint: FakeEntryPoint,
            location: FakeBubbleBarLocation?
        ) {
            lastIntent = intent
            lastUser = user
            lastEntryPoint = entryPoint
            lastLocation = location
            lastMethod = "showAppBubble4"
        }

        fun showOrHideAppBubble(intent: Intent, user: UserHandle, icon: Icon?) {
            lastIntent = intent
            lastUser = user
            lastMethod = "showOrHideAppBubble3"
        }
    }

    class FakeLegacyBubbleController {
        var called = false

        fun showOrHideAppBubble(intent: Intent, user: UserHandle, icon: Icon?) {
            called = true
        }
    }

    class FakeIBubblesDelegate {
        var calledIntent: Intent? = null

        fun showAppBubble(intent: Intent, user: UserHandle) {
            calledIntent = intent
        }
    }

    class FakeTaskBubbleController {
        var movedTaskId: Int = -1

        fun moveTaskToBubble(taskId: Int) {
            movedTaskId = taskId
        }
    }

    private fun makeContext(taskId: Int = 42, location: Any? = null): BubbleMethodResolver.InvocationContext {
        val intent = Intent(Intent.ACTION_MAIN)
        val user = UserHandle(null)
        return BubbleMethodResolver.InvocationContext(
            intent = intent,
            userHandle = user,
            icon = null,
            taskId = taskId,
            pendingIntentProvider = { null },
            runningTaskProvider = { null },
            bubbleBarLocationProvider = { location }
        )
    }

    @Test
    fun prefersShowAppBubbleWithEntryPointAndLocationOnModernAndroid() {
        val controller = FakeAndroid18BubbleController()
        val ctx = makeContext(location = FakeBubbleBarLocation.RIGHT)

        val result = BubbleMethodResolver.invokeAppBubble(
            controller = controller,
            ibubblesImpl = null,
            ctx = ctx,
            mode = BubbleProtocol.MODE_AUTO
        )

        assertTrue("Expected success, got error: ${result.error}", result.success)
        assertEquals("showAppBubble4", controller.lastMethod)
        assertEquals(FakeEntryPoint.LAUNCHER, controller.lastEntryPoint)
        assertEquals(FakeBubbleBarLocation.RIGHT, controller.lastLocation)
        assertNotNull(result.methodUsed)
    }

    @Test
    fun respectsShowOrHideAppBubbleOverride() {
        val controller = FakeAndroid18BubbleController()
        val ctx = makeContext()

        val result = BubbleMethodResolver.invokeAppBubble(
            controller = controller,
            ibubblesImpl = null,
            ctx = ctx,
            mode = BubbleProtocol.MODE_SHOW_OR_HIDE_APP_BUBBLE
        )

        assertTrue(result.success)
        assertEquals("showOrHideAppBubble3", controller.lastMethod)
    }

    @Test
    fun fallsBackToLegacyShowOrHideAppBubble() {
        val controller = FakeLegacyBubbleController()
        val ctx = makeContext()

        val result = BubbleMethodResolver.invokeAppBubble(
            controller = controller,
            ibubblesImpl = null,
            ctx = ctx
        )

        assertTrue(result.success)
        assertTrue(controller.called)
    }

    @Test
    fun delegatesToIBubblesImplWhenMethodLivesOnBinderStub() {
        val controller = Any()
        val delegate = FakeIBubblesDelegate()
        val ctx = makeContext()

        val result = BubbleMethodResolver.invokeAppBubble(
            controller = controller,
            ibubblesImpl = delegate,
            ctx = ctx
        )

        assertTrue(result.success)
        assertEquals(ctx.intent, delegate.calledIntent)
    }

    @Test
    fun invokesTaskToBubbleMethodInTaskMode() {
        val controller = FakeTaskBubbleController()
        val ctx = makeContext(taskId = 777)

        val result = BubbleMethodResolver.invokeAppBubble(
            controller = controller,
            ibubblesImpl = null,
            ctx = ctx,
            mode = BubbleProtocol.MODE_TASK
        )

        assertTrue(result.success)
        assertEquals(777, controller.movedTaskId)
    }

    @Test
    fun describesAvailableBubbleMethodsForDiagnostics() {
        val controller = FakeAndroid18BubbleController()
        val diag = BubbleMethodResolver.describeAvailableMethods(controller)
        assertTrue(diag.contains("showAppBubble("))
        assertTrue(diag.contains("showOrHideAppBubble("))
    }
}

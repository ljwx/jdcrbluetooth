package com.jdcr.jdcrbleserver

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jdcr.jdcrble.config.BleCommunicateConfig
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorAction
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorImpl
import com.jdcr.jdcrble.core.communicator.NotificationData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class JdcrBleNotificationCompatibilityTest {
    private lateinit var scope: CoroutineScope
    private lateinit var communicator: JdcrBleCommunicatorImpl
    private val received = mutableListOf<NotificationData>()
    private val data = NotificationData("00:11:22:33:44:55", UUID.randomUUID(), UUID.randomUUID(), byteArrayOf(1, 2, 3))

    @Before fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        communicator = JdcrBleCommunicatorImpl(
            InstrumentationRegistry.getInstrumentation().targetContext, BleCommunicateConfig(), scope
        )
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            communicator.getNotificationDataFlow().collect { received.add(it) }
        }
    }

    @After fun tearDown() {
        communicator.release()
        scope.cancel()
    }

    @Test fun unsetListenerPreservesOriginalFlow() {
        notify(data)
        notify(data)
        assertEquals(2, received.size)
        assertSame(data, received[0])
        assertSame(data, received[1])
    }

    @Test fun listenerRunsBeforeFlowAndCannotMutateOriginalPayload() {
        var calls = 0
        var delivered: NotificationData? = null
        var flowCountAtCallback = -1
        communicator.setNotificationListener {
            calls++
            delivered = it
            flowCountAtCallback = received.size
            it.value!![0] = 9
        }
        notify(data)
        assertEquals(1, calls)
        assertEquals(0, flowCountAtCallback)
        assertNotSame(data, delivered)
        assertNotSame(data.value, delivered?.value)
        assertEquals(1, received.size)
        assertArrayEquals(byteArrayOf(1, 2, 3), received.single().value)
    }

    @Test fun listenerExceptionDoesNotInterruptOriginalFlow() {
        communicator.setNotificationListener { throw IllegalStateException("test listener failure") }
        notify(data)
        assertSame(data, received.single())
    }

    @Test fun clearingListenerPreservesOriginalFlow() {
        var calls = 0
        communicator.setNotificationListener { calls++ }
        notify(data)
        communicator.setNotificationListener(null)
        notify(data)
        assertEquals(1, calls)
        assertEquals(2, received.size)
    }

    @Test fun releaseClearsListener() {
        var calls = 0
        communicator.setNotificationListener { calls++ }
        communicator.release()
        notify(data)
        assertEquals(0, calls)
    }

    @Test fun originalThrottleStillAppliesOnlyToFlow() {
        val action = JdcrBleCommunicatorAction.EnableNotification(
            data.address, checkNotNull(data.serviceUuid), data.characterUuid, true, throttle = 60000
        )
        val field = JdcrBleCommunicatorImpl::class.java.getDeclaredField("notifyThrottleMap").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val throttles = field.get(communicator) as MutableMap<String, JdcrBleCommunicatorAction.EnableNotification>
        throttles["${data.address}_${data.serviceUuid}_${data.characterUuid}"] = action
        var calls = 0
        communicator.setNotificationListener { calls++ }
        notify(data)
        notify(data)
        assertEquals(2, calls)
        assertEquals(1, received.size)
    }

    // 通过反射注入内部 GATT 回调，避免为测试额外暴露公开接口。
    private fun notify(value: NotificationData) {
        JdcrBleCommunicatorImpl::class.java.declaredMethods.single {
            it.name.startsWith("onNotification") && it.parameterTypes.contentEquals(arrayOf(NotificationData::class.java))
        }.invoke(communicator, value)
    }
}

package com.jdcr.jdcrbleserver

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jdcr.jdcrbleserver.state.JdcrBleClientState
import com.jdcr.jdcrbleserver.state.JdcrBleServerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JdcrBleLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before fun grantPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= 31) arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_SCAN
        ) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
    }

    @Test fun startsAdvertisingStopsRestartsAndReleases() = runBlocking {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        assumeTrue(adapter != null && adapter.isEnabled && adapter.isMultipleAdvertisementSupported)
        val server = JdcrBleServerHelper(context)
        try {
            assertTrue(server.getMissingPermissions().isEmpty())
            repeat(2) {
                server.start().getOrThrow()
                withTimeout(12000) {
                    val state = server.getStateFlow().first { it is JdcrBleServerState.Running || it is JdcrBleServerState.Failed }
                    if (state is JdcrBleServerState.Failed) throw state.cause
                }
                server.start().getOrThrow()
                assertTrue(server.getClientsFlow().value.isEmpty())
                server.stop()
                server.stop()
                assertEquals(JdcrBleServerState.Stopped, server.getStateFlow().value)
            }
        } finally {
            server.release()
        }
        server.release()
        assertEquals(JdcrBleServerState.Released, server.getStateFlow().value)
        assertTrue(server.start().isFailure)
    }

    @Test fun rejectsSendsWithoutConnectionAndDeliversMainThreadCallbackAfterRelease() = runBlocking {
        val client = JdcrBleClientHelper(context)
        val callback = CompletableDeferred<Result<Unit>>()
        client.release()
        client.send(byteArrayOf(1), onMainThread = true) {
            if (Looper.myLooper() != Looper.getMainLooper()) callback.completeExceptionally(AssertionError("Expected main thread"))
            else callback.complete(it)
        }
        assertTrue(withTimeout(3000) { callback.await() }.isFailure)
        assertEquals(JdcrBleClientState.Released, client.getStateFlow().value)
        assertTrue(client.connect("00:11:22:33:44:55").isFailure)
        assertTrue(client.startScan().isFailure)
    }

    @Test fun invalidAddressLeavesClientDisconnected() {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        assumeTrue(adapter != null && adapter.isEnabled)
        val client = JdcrBleClientHelper(context)
        try {
            assertTrue(client.connect("invalid-address").isFailure)
            assertTrue(client.getStateFlow().value is JdcrBleClientState.Disconnected)
            client.disconnect()
        } finally {
            client.release()
        }
    }

    @Test fun startsStopsAndRestartsScanning() {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        assumeTrue(adapter != null && adapter.isEnabled)
        val client = JdcrBleClientHelper(context)
        try {
            client.startScan().getOrThrow()
            client.stopScan()
            client.startScan().getOrThrow()
            client.stopScan()
        } finally {
            client.release()
        }
        assertEquals(JdcrBleClientState.Released, client.getStateFlow().value)
    }
}

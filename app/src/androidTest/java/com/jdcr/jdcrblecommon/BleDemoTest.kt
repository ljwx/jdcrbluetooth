package com.jdcr.jdcrblecommon

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.jdcr.jdcrblecommon.demo.BleDemoViewModel
import com.jdcr.jdcrblecommon.demo.DemoRole
import com.jdcr.jdcrble.state.JdcrBleAvailableState
import com.jdcr.jdcrblecommon.selftest.BluetoothDeviceTest
import com.jdcr.jdcrblecommon.selftest.DeviceDemoKind
import com.jdcr.jdcrblecommon.selftest.DeviceDemoViewModel
import com.jdcr.jdcrbleserver.state.JdcrBleServerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BleDemoTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(*if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    })

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun draftAndRoleSurviveActivityRecreation() {
        compose.onNodeWithText("客户端").performClick()
        compose.onNodeWithTag("messageInput").performTextReplacement("中文\nBLE 123")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("客户端").assertIsSelected()
        compose.onNodeWithTag("messageInput").assertTextContains("中文\nBLE 123")
        compose.onNodeWithText("发送").assertIsNotEnabled()
    }

    @Test
    fun serverSurvivesRecreationAndStopsOnRoleSwitch() {
        lateinit var model: BleDemoViewModel
        compose.runOnIdle {
            model = ViewModelProvider(compose.activity)[BleDemoViewModel::class.java]
            assumeTrue(model.state.value.available)
            model.startServer()
        }
        compose.waitUntil(15000) {
            model.state.value.serverState is JdcrBleServerState.Running || model.state.value.serverState is JdcrBleServerState.Failed
        }
        assertEquals(JdcrBleServerState.Running, model.state.value.serverState)
        compose.activityRule.scenario.recreate()
        compose.runOnIdle {
            assertSame(model, ViewModelProvider(compose.activity)[BleDemoViewModel::class.java])
            assertEquals(JdcrBleServerState.Running, model.state.value.serverState)
        }
        compose.onNodeWithText("客户端").performClick()
        compose.runOnIdle {
            assertEquals(JdcrBleServerState.Stopped, model.state.value.serverState)
            assertEquals(DemoRole.CLIENT, model.state.value.role)
            assertFalse(model.state.value.scanning)
        }
    }

    @Test
    fun changingRoleStopsScan() {
        lateinit var model: BleDemoViewModel
        compose.onNodeWithText("客户端").performClick()
        compose.runOnIdle {
            model = ViewModelProvider(compose.activity)[BleDemoViewModel::class.java]
            assumeTrue(model.state.value.available && model.state.value.locationEnabled)
            model.startScan()
        }
        compose.onNodeWithText("停止扫描").assertExists()
        compose.onNodeWithText("服务端").performClick()
        compose.runOnIdle {
            assertFalse(model.state.value.scanning)
            assertEquals(DemoRole.SERVER, model.state.value.role)
        }
    }

    @Test
    fun switchingDemoStopsServerAndPreservesBleDraft() {
        lateinit var model: BleDemoViewModel
        compose.runOnIdle {
            model = ViewModelProvider(compose.activity)[BleDemoViewModel::class.java]
            assumeTrue(model.state.value.available)
            model.setText("双机验证草稿")
            model.startServer()
        }
        compose.waitUntil(15000) {
            model.state.value.serverState is JdcrBleServerState.Running || model.state.value.serverState is JdcrBleServerState.Failed
        }
        assertEquals(JdcrBleServerState.Running, model.state.value.serverState)
        compose.onNodeWithTag("tab-MICROBIT").performClick()
        compose.runOnIdle { assertEquals(JdcrBleServerState.Stopped, model.state.value.serverState) }
        compose.onNodeWithTag("tab-BLE").performClick()
        compose.onNodeWithTag("messageInput").assertTextContains("双机验证草稿")
    }

    @Test
    fun deviceTabsKeepSeparateDraftsAndReuseHelperOnlyOnRecreation() {
        compose.onNodeWithTag("tab-MICROBIT").performClick()
        val firstHelper = BluetoothDeviceTest.getHelper()
        compose.onNodeWithTag("deviceAddress").performTextReplacement("AA:BB:CC:DD:EE:01")
        compose.onNodeWithTag("tab-TUDAO").performClick()
        compose.onNodeWithTag("deviceAddress").performTextReplacement("AA:BB:CC:DD:EE:02")
        compose.onNodeWithTag("tab-MICROBIT").performClick()
        compose.onNodeWithTag("deviceAddress").assertTextContains("AA:BB:CC:DD:EE:01")
        val secondHelper = BluetoothDeviceTest.getHelper()
        assertNotSame(firstHelper, secondHelper)
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("tab-MICROBIT").assertIsSelected()
        compose.onNodeWithTag("deviceAddress").assertTextContains("AA:BB:CC:DD:EE:01")
        assertSame(secondHelper, BluetoothDeviceTest.getHelper())
        compose.onNodeWithTag("tab-TUDAO").performClick()
        compose.onNodeWithTag("deviceAddress").assertTextContains("AA:BB:CC:DD:EE:02")
    }

    @Test
    fun changingDeviceTabStopsScanAndKeepsCommandsDisabled() {
        lateinit var model: DeviceDemoViewModel
        compose.onNodeWithTag("tab-MICROBIT").performClick()
        compose.runOnIdle {
            model = ViewModelProvider(compose.activity)[DeviceDemoViewModel::class.java]
            assumeTrue(model.state.value.available is JdcrBleAvailableState.Ready)
            model.startScan()
        }
        compose.onNodeWithText("停止扫描").assertExists()
        compose.onNodeWithTag("tab-TUDAO").performClick()
        compose.runOnIdle {
            assertEquals(DeviceDemoKind.TUDAO, model.state.value.kind)
            assertFalse(model.state.value.scanning)
            assertFalse(model.state.value.ready)
        }
        compose.onNodeWithText("订阅通知").assertIsNotEnabled()
    }
}

package com.jdcr.jdcrblecommon

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.jdcr.jdcrblecommon.demo.BleDemoScreen
import com.jdcr.jdcrblecommon.demo.BleDemoViewModel
import com.jdcr.jdcrblecommon.selftest.DeviceDemoKind
import com.jdcr.jdcrblecommon.selftest.DeviceDemoScreen
import com.jdcr.jdcrblecommon.selftest.DeviceDemoViewModel
import com.jdcr.jdcrblecommon.ui.theme.JdcrBleCommonTheme
import com.jdcr.jdcrlog.JdcrLog
import kotlinx.coroutines.launch

enum class DemoTab(val title: String, val device: DeviceDemoKind? = null) {
    BLE("双机验证"), MICROBIT("Microbit", DeviceDemoKind.MICROBIT), TUDAO("涂道", DeviceDemoKind.TUDAO)
}

class MainActivity : FragmentActivity() {
    private val model by lazy { ViewModelProvider(this)[BleDemoViewModel::class.java] }
    private val deviceModel by lazy { ViewModelProvider(this)[DeviceDemoViewModel::class.java] }
    private var selectedTab by mutableStateOf(DemoTab.BLE)
    private var switching by mutableStateOf(false)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshEnvironment()
        if (missingPermissions().isNotEmpty()) showError("权限未授予，可在应用设置中授权")
    }
    private val settings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshEnvironment()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        JdcrLog.enable(true)
        selectedTab = DemoTab.values().firstOrNull { it.name == savedInstanceState?.getString("demoTab") } ?: DemoTab.BLE
        selectedTab.device?.let { deviceModel.activate(it) }
        setContent {
            JdcrBleCommonTheme {
                Scaffold(topBar = {
                    Column(Modifier.statusBarsPadding()) {
                        TabRow(selectedTabIndex = selectedTab.ordinal) {
                            DemoTab.values().forEach { tab ->
                                Tab(selected = selectedTab == tab, enabled = !switching,
                                    onClick = { selectTab(tab) }, text = { Text(tab.title) },
                                    modifier = Modifier.testTag("tab-${tab.name}"))
                            }
                        }
                    }
                }) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                        if (selectedTab == DemoTab.BLE) {
                            BleDemoScreen(model, ::requestPermissions, ::enableBluetooth, ::enableLocation, ::appSettings)
                        } else {
                            DeviceDemoScreen(deviceModel, ::requestPermissions, ::enableBluetooth, ::enableLocation, ::appSettings)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshEnvironment()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("demoTab", selectedTab.name)
        super.onSaveInstanceState(outState)
    }

    private fun selectTab(tab: DemoTab) {
        if (switching || selectedTab == tab) return
        switching = true
        lifecycleScope.launch {
            try {
                if (selectedTab == DemoTab.BLE) model.stopSession() else deviceModel.deactivate()?.join()
                selectedTab = tab
                tab.device?.let { deviceModel.activate(it) }
                refreshEnvironment()
            } finally {
                switching = false
            }
        }
    }

    private fun refreshEnvironment() {
        if (selectedTab == DemoTab.BLE) model.refreshEnvironment() else deviceModel.refreshEnvironment()
    }

    private fun missingPermissions() = if (selectedTab == DemoTab.BLE) model.missingPermissions() else deviceModel.missingPermissions()
    private fun requestPermissions() = permissions.launch(missingPermissions())
    private fun enableBluetooth() = openSetting(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    private fun enableLocation() = openSetting(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    private fun appSettings() = openSetting(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    private fun showError(message: String) {
        if (selectedTab == DemoTab.BLE) model.showError(message) else deviceModel.showError(message)
    }

    private fun openSetting(intent: Intent) {
        runCatching { settings.launch(intent) }.onFailure { showError(it.message ?: "无法打开系统设置") }
    }
}

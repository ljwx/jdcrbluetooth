package com.jdcr.jdcrblecommon.selftest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jdcr.jdcrble.state.JdcrBleAvailableState
import com.jdcr.jdcrble.state.JdcrBleConnectState
import com.jdcr.jdcrblecommon.demo.ToolButton
import kotlin.math.roundToInt

@Composable
fun DeviceDemoScreen(
    model: DeviceDemoViewModel,
    onRequestPermissions: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onEnableLocation: () -> Unit,
    onAppSettings: () -> Unit
) {
    val state by model.state.collectAsState()
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("deviceDemoList"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${state.kind.title} 设备", style = MaterialTheme.typography.titleLarge)
                        DeviceDetail("jdcrble")
                    }
                    ToolButton(Icons.Default.Settings, "应用设置", onClick = onAppSettings)
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when (state.available) {
                        JdcrBleAvailableState.BleUnSupport -> "设备不支持蓝牙"
                        is JdcrBleAvailableState.MissPermission -> "权限未授予"
                        JdcrBleAvailableState.BleDisable -> "蓝牙已关闭"
                        JdcrBleAvailableState.LocationDisable -> "系统定位已关闭"
                        JdcrBleAvailableState.Ready -> "蓝牙可用"
                    }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    when (state.available) {
                        is JdcrBleAvailableState.MissPermission -> TextButton(onRequestPermissions) { Text("授权") }
                        JdcrBleAvailableState.BleDisable -> TextButton(onEnableBluetooth) { Text("开启蓝牙") }
                        JdcrBleAvailableState.LocationDisable -> TextButton(onEnableLocation) { Text("开启定位") }
                        else -> Unit
                    }
                }
            }
            state.error?.let { error ->
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium)
                        ToolButton(Icons.Default.Close, "关闭错误提示", onClick = model::clearError)
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = state.address, onValueChange = model::setAddress,
                        label = { Text("设备地址") }, singleLine = true, enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrect = false),
                        modifier = Modifier.fillMaxWidth().testTag("deviceAddress"))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { if (state.scanning) model.stopScan() else model.startScan() },
                            enabled = state.scanning || (!state.busy && state.available is JdcrBleAvailableState.Ready),
                            modifier = Modifier.weight(1f)) {
                            Text(if (state.scanning) "停止扫描" else "扫描设备")
                        }
                        Button(onClick = { focus.clearFocus(); if (state.busy) model.disconnect() else model.connect() },
                            enabled = state.busy || state.available is JdcrBleAvailableState.Ready,
                            modifier = Modifier.weight(1f)) {
                            Text(if (state.busy) "断开连接" else "连接设备")
                        }
                    }
                    Text(when (val connection = state.connection) {
                        JdcrBleConnectState.Void -> "未连接"
                        is JdcrBleConnectState.Connecting -> "连接中"
                        is JdcrBleConnectState.Connected -> "已连接，等待服务"
                        is JdcrBleConnectState.DiscoveredServices -> "服务已发现"
                        is JdcrBleConnectState.ModifyMtu -> "协商 MTU 中"
                        is JdcrBleConnectState.Ready -> "已就绪 · MTU ${connection.mtu ?: 23}"
                        is JdcrBleConnectState.Disconnecting -> "断开中"
                        is JdcrBleConnectState.Disconnected -> "已断开 · ${connection.reason.desc}"
                    }, style = MaterialTheme.typography.titleMedium)
                    state.rssi?.let { DeviceDetail("扫描信号：$it dBm") }
                }
            }
            if (state.scanning && state.devices.isEmpty()) item { DeviceDetail("扫描中，暂无设备") }
            items(state.devices, key = { it.address }) { device ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        DeviceDetail("${device.address} · ${device.rssi} dBm")
                    }
                    TextButton({ focus.clearFocus(); model.connect(device.address) },
                        enabled = !state.busy && state.available is JdcrBleAvailableState.Ready) { Text("连接") }
                }
            }
            item { HorizontalDivider() }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("设备操作", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(model::subscribe, enabled = state.ready, modifier = Modifier.weight(1f)) { Text("订阅通知") }
                        OutlinedButton(model::unsubscribe, enabled = state.ready, modifier = Modifier.weight(1f)) { Text("关闭通知") }
                    }
                    if (state.kind == DeviceDemoKind.MICROBIT) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(model::readTemperature, enabled = state.ready, modifier = Modifier.weight(1f)) { Text("读取温度") }
                            Button(model::writeLed, enabled = state.ready, modifier = Modifier.weight(1f)) { Text("写入 LED") }
                        }
                    } else {
                        Text("电机速度：${state.speed}", style = MaterialTheme.typography.bodyMedium)
                        Slider(value = state.speed.toFloat(), onValueChange = { model.setSpeed(it.roundToInt()) },
                            valueRange = 0f..11f, steps = 10)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(model::motorForward, enabled = state.ready, modifier = Modifier.weight(1f)) { Text("M1 正转") }
                            Button(model::motorDualForward, enabled = state.ready, modifier = Modifier.weight(1f)) { Text("双轮前进") }
                        }
                        OutlinedButton(model::stopMotor, enabled = state.ready, modifier = Modifier.fillMaxWidth()) { Text("停止电机") }
                    }
                    TextButton(model::showRssi) { Text("查看扫描信号") }
                }
            }
            item { HorizontalDivider() }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("最近通知", style = MaterialTheme.typography.titleMedium)
                    SelectionContainer {
                        Text(state.notification ?: "暂无通知", fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

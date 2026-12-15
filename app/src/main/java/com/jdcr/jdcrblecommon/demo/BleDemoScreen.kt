package com.jdcr.jdcrblecommon.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jdcr.jdcrbleserver.state.JdcrBleClientState
import com.jdcr.jdcrbleserver.state.JdcrBleServerState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BleDemoScreen(
    model: BleDemoViewModel,
    onRequestPermissions: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onEnableLocation: () -> Unit,
    onAppSettings: () -> Unit
) {
    val state by model.state.collectAsState()
    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("demoList"),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("BLE 验证", style = MaterialTheme.typography.titleLarge)
                            Detail("jdcrbleserver")
                        }
                        ToolButton(Icons.Default.Settings, "应用设置", onClick = onAppSettings)
                    }
                }
                item {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        DemoRole.values().forEachIndexed { index, role ->
                            SegmentedButton(
                                selected = state.role == role,
                                onClick = { model.selectRole(role) },
                                shape = SegmentedButtonDefaults.itemShape(index, DemoRole.values().size)
                            ) { Text(role.label) }
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                !state.hasBle -> "设备不支持 BLE"
                                !state.permissionGranted -> "蓝牙权限未授予"
                                !state.bluetoothEnabled -> "蓝牙已关闭"
                                state.role == DemoRole.CLIENT && !state.locationEnabled -> "系统定位已关闭"
                                else -> "蓝牙已开启"
                            },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        when {
                            !state.hasBle -> Unit
                            !state.permissionGranted -> TextButton(onRequestPermissions) { Text("授权") }
                            !state.bluetoothEnabled -> TextButton(onEnableBluetooth) { Text("开启蓝牙") }
                            state.role == DemoRole.CLIENT && !state.locationEnabled -> TextButton(onEnableLocation) { Text("开启定位") }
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
                    if (state.role == DemoRole.SERVER) ServerControls(state, model) else ClientControls(state, model)
                }
                if (state.role == DemoRole.SERVER) {
                    items(state.peers, key = { "peer-${it.address}" }) { peer ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = peer.address == state.selectedPeer, enabled = peer.ready,
                                onClick = { model.selectPeer(peer.address) })
                            Column(Modifier.weight(1f)) {
                                Address(peer.address)
                                Detail("${if (peer.ready) "已就绪" else "等待订阅"} · MTU ${peer.mtu}")
                            }
                            TextButton({ model.disconnectPeer(peer.address) }) { Text("断开") }
                        }
                    }
                } else {
                    items(state.devices, key = { "device-${it.address}" }) { device ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Address(device.address)
                                Detail("${device.rssi} dBm")
                            }
                            TextButton({ model.connect(device.address) }, enabled = state.available && !state.clientBusy) {
                                Text("连接")
                            }
                        }
                    }
                }
                item { HorizontalDivider() }
                item { SendControls(state, model) }
                item { HorizontalDivider() }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("收发记录 · ${state.records.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        ToolButton(Icons.Default.Delete, "清空记录", enabled = state.records.isNotEmpty() && !state.sending,
                            onClick = model::clearRecords)
                    }
                    if (state.records.isEmpty()) Detail("暂无收发记录")
                }
                items(state.records, key = { it.id }) { record -> TransferRow(record) }
            }
        }
    }
}

@Composable
private fun ServerControls(state: BleDemoState, model: BleDemoViewModel) {
    val active = state.serverState is JdcrBleServerState.Starting || state.serverState is JdcrBleServerState.Running
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(when (state.serverState) {
                    JdcrBleServerState.Stopped -> "服务端未启动"
                    JdcrBleServerState.Starting -> "服务端启动中"
                    JdcrBleServerState.Running -> "广播中"
                    is JdcrBleServerState.Failed -> "服务端启动失败"
                    JdcrBleServerState.Released -> "服务端已释放"
                }, style = MaterialTheme.typography.titleMedium)
                Detail("已连接 ${state.peers.size} 台")
            }
            Button(onClick = { if (active) model.stopServer() else model.startServer() }, enabled = active || state.available) {
                Text(if (active) "停止服务端" else "启动服务端")
            }
        }
        if (state.peers.isEmpty()) Detail("暂无客户端连接")
    }
}

@Composable
private fun ClientControls(state: BleDemoState, model: BleDemoViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(when (val connection = state.clientState) {
                    is JdcrBleClientState.Disconnected -> if (state.scanning) "扫描中" else "未连接"
                    is JdcrBleClientState.Connecting -> "连接中"
                    is JdcrBleClientState.Configuring -> "配置数据通道中"
                    is JdcrBleClientState.Ready -> "已就绪 · MTU ${connection.mtu}"
                    JdcrBleClientState.Released -> "客户端已释放"
                }, style = MaterialTheme.typography.titleMedium)
                val address = when (val connection = state.clientState) {
                    is JdcrBleClientState.Connecting -> connection.address
                    is JdcrBleClientState.Configuring -> connection.address
                    is JdcrBleClientState.Ready -> connection.address
                    else -> null
                }
                address?.let { Address(it) }
            }
            if (state.clientBusy) {
                Button(model::disconnectClient) { Text("断开连接") }
            } else {
                Button(onClick = { if (state.scanning) model.stopScan() else model.startScan() },
                    enabled = state.scanning || (state.available && state.locationEnabled)) {
                    Text(if (state.scanning) "停止扫描" else "扫描设备")
                }
            }
        }
        if (state.devices.isEmpty() && !state.clientBusy) Detail("未发现服务端")
    }
}

@Composable
private fun SendControls(state: BleDemoState, model: BleDemoViewModel) {
    val bytes = remember(state.text) { state.text.toByteArray(Charsets.UTF_8).size }
    val oversize = bytes > BleDemoViewModel.MAX_DATA_BYTES
    var presets by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("发送文本", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Box {
                ToolButton(Icons.Default.MoreVert, "测试文本", onClick = { presets = true })
                DropdownMenu(expanded = presets, onDismissRequest = { presets = false }) {
                    DropdownMenuItem(text = { Text("填充短文本") }, onClick = { model.setText("你好，BLE！"); presets = false })
                    listOf(4096, 32768).forEach { size ->
                        DropdownMenuItem(text = { Text("填充 ${size / 1024} KB 文本") }, onClick = {
                            model.setText(BleDemoViewModel.testText(size))
                            presets = false
                        })
                    }
                    DropdownMenuItem(text = { Text("清空文本") }, onClick = { model.setText(""); presets = false })
                }
            }
        }
        state.target?.let { Address("目标：$it") } ?: Detail("连接尚未就绪")
        OutlinedTextField(
            value = state.text,
            onValueChange = model::setText,
            modifier = Modifier.fillMaxWidth().testTag("messageInput"),
            label = { Text("文本内容") },
            minLines = 3,
            maxLines = 5,
            isError = oversize
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (oversize) "$bytes 字节，超过 1 MiB" else "$bytes 字节 · UTF-8",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = if (oversize) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.role == DemoRole.SERVER) {
                TextButton(onClick = { focus.clearFocus(); model.broadcast() },
                    enabled = state.available && state.peers.isNotEmpty() && !state.sending && bytes > 0 && !oversize) {
                    Text("广播")
                }
            }
            Button(onClick = { focus.clearFocus(); model.send() },
                enabled = state.available && state.target != null && !state.sending && bytes > 0 && !oversize) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(if (state.sending) "发送中" else "发送", Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun TransferRow(record: TransferRecord) {
    val clipboard = LocalClipboardManager.current
    val time = remember(record.time) { SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date(record.time)) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${if (record.outgoing) "发送" else "接收"} · ${record.role.label} · $time",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton({ clipboard.setText(AnnotatedString(record.text)) }) { Text("复制") }
        }
        Address(record.address)
        SelectionContainer { Text(record.text.take(240), maxLines = 4, overflow = TextOverflow.Ellipsis) }
        Detail("${record.bytes} 字节 · CRC32 ${record.checksum}")
        Text(record.result, style = MaterialTheme.typography.bodySmall,
            color = if (record.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        HorizontalDivider(Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Address(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = label) }
    }
}

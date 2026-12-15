package com.jdcr.jdcrblecommon.demo

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jdcr.jdcrble.core.scanner.ScanResultWrapper
import com.jdcr.jdcrble.state.JdcrBleScanResult
import com.jdcr.jdcrbleserver.JdcrBleClientHelper
import com.jdcr.jdcrbleserver.JdcrBleServerHelper
import com.jdcr.jdcrbleserver.config.JdcrBleAdvertiseConfig
import com.jdcr.jdcrbleserver.config.JdcrBleServerConfig
import com.jdcr.jdcrbleserver.core.JdcrBluetoothCommunicator
import com.jdcr.jdcrbleserver.data.JdcrBlePeerInfo
import com.jdcr.jdcrbleserver.state.JdcrBleClientState
import com.jdcr.jdcrbleserver.state.JdcrBleServerState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.zip.CRC32

enum class DemoRole(val label: String) { SERVER("服务端"), CLIENT("客户端") }

data class DemoDevice(val address: String, val name: String, val rssi: Int)

data class TransferRecord(
    val id: Long,
    val role: DemoRole,
    val address: String,
    val outgoing: Boolean,
    val text: String,
    val bytes: Int,
    val checksum: String,
    val time: Long = System.currentTimeMillis(),
    val result: String,
    val failed: Boolean = false
)

data class BleDemoState(
    val role: DemoRole = DemoRole.SERVER,
    val hasBle: Boolean = true,
    val permissionGranted: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val locationEnabled: Boolean = true,
    val serverState: JdcrBleServerState = JdcrBleServerState.Stopped,
    val clientState: JdcrBleClientState = JdcrBleClientState.Disconnected(),
    val peers: List<JdcrBlePeerInfo> = emptyList(),
    val selectedPeer: String? = null,
    val scanning: Boolean = false,
    val devices: List<DemoDevice> = emptyList(),
    val text: String = "你好，BLE！",
    val sending: Boolean = false,
    val records: List<TransferRecord> = emptyList(),
    val error: String? = null
) {
    val available: Boolean get() = hasBle && permissionGranted && bluetoothEnabled
    val target: String? get() = when (role) {
        DemoRole.SERVER -> peers.firstOrNull { it.address == selectedPeer && it.ready }?.address
        DemoRole.CLIENT -> (clientState as? JdcrBleClientState.Ready)?.address
    }
    val clientBusy: Boolean get() = clientState !is JdcrBleClientState.Disconnected && clientState !is JdcrBleClientState.Released
}

class BleDemoViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    private val server = JdcrBleServerHelper(context, JdcrBleServerConfig(
        advertise = JdcrBleAdvertiseConfig(includeDeviceName = true)
    ))
    private val client = JdcrBleClientHelper(context)
    private val mutableState = MutableStateFlow(BleDemoState())
    val state = mutableState.asStateFlow()
    private var scanJob: Job? = null
    private var nextId = 0L
    private var closed = false
    private val environmentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshEnvironment()
    }

    init {
        ContextCompat.registerReceiver(context, environmentReceiver, IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }, ContextCompat.RECEIVER_EXPORTED)
        viewModelScope.launch { server.getStateFlow().collect { value -> update { copy(serverState = value) } } }
        viewModelScope.launch { client.getStateFlow().collect { value -> update { copy(clientState = value) } } }
        viewModelScope.launch {
            server.getClientsFlow().collect { peers ->
                update {
                    val selected = selectedPeer?.takeIf { address -> peers.any { it.address == address && it.ready } }
                        ?: peers.firstOrNull { it.ready }?.address
                    copy(peers = peers, selectedPeer = selected)
                }
            }
        }
        observe(server, DemoRole.SERVER)
        observe(client, DemoRole.CLIENT)
        refreshEnvironment()
    }

    private fun observe(helper: JdcrBluetoothCommunicator, role: DemoRole) {
        viewModelScope.launch {
            helper.getReceiveDataFlow().collect { data ->
                addRecord(TransferRecord(++nextId, role, data.address, false, data.value.toString(Charsets.UTF_8),
                    data.value.size, checksum(data.value), result = "接收完成"))
            }
        }
        viewModelScope.launch {
            helper.getErrorFlow().collect { error ->
                if (state.value.role == role) showError(error.cause.message ?: "蓝牙操作失败")
            }
        }
    }

    fun missingPermissions(): Array<String> = when (state.value.role) {
        DemoRole.SERVER -> server.getMissingPermissions()
        DemoRole.CLIENT -> client.getMissingPermissions()
    }

    @SuppressLint("MissingPermission")
    fun refreshEnvironment() {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val location = context.getSystemService(LocationManager::class.java)
        update {
            copy(
                hasBle = adapter != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE),
                permissionGranted = missingPermissions().isEmpty(),
                bluetoothEnabled = runCatching { adapter?.isEnabled == true }.getOrDefault(false),
                locationEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ||
                    (location != null && LocationManagerCompat.isLocationEnabled(location))
            )
        }
        if (state.value.scanning && (!state.value.available || !state.value.locationEnabled)) stopScan()
    }

    fun selectRole(role: DemoRole) {
        if (role == state.value.role) return
        // 切换角色先关闭当前链路，避免残留广播或扫描任务。
        stopSession()
        update { copy(role = role, devices = emptyList(), selectedPeer = null, error = null) }
        refreshEnvironment()
    }

    fun stopSession() {
        stopScan()
        client.disconnect()
        server.stop()
    }

    fun startServer() {
        refreshEnvironment()
        update { copy(error = null) }
        server.start().onFailure { showError(it.message ?: "服务端启动失败") }
    }

    fun stopServer() = server.stop()
    fun selectPeer(address: String) = update { copy(selectedPeer = address) }
    fun disconnectPeer(address: String) = server.disconnect(address)
    fun disconnectClient() = client.disconnect()
    fun clearError() = update { copy(error = null) }
    fun showError(message: String) = update { copy(error = message) }
    fun setText(text: String) = update { copy(text = text) }
    fun clearRecords() = update { copy(records = emptyList()) }

    fun startScan() {
        if (state.value.scanning || state.value.clientBusy) return
        refreshEnvironment()
        if (!state.value.locationEnabled) return showError("系统定位开关未开启")
        update { copy(devices = emptyList(), error = null) }
        val flow = client.startScan().getOrElse {
            showError(it.message ?: "扫描启动失败")
            return
        }
        update { copy(scanning = true) }
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            flow.collect { result ->
                when (result) {
                    is JdcrBleScanResult.ScanningList -> update { copy(devices = result.results.map { it.toDevice() }) }
                    is JdcrBleScanResult.ScanningSingle -> update {
                        val device = result.result.toDevice()
                        copy(devices = (devices.filterNot { it.address == device.address } + device).sortedByDescending { it.rssi })
                    }
                    is JdcrBleScanResult.Finish -> update { copy(scanning = false) }
                    is JdcrBleScanResult.Failure -> update {
                        copy(scanning = false, error = result.t?.message ?: "扫描失败，错误码：${result.errorCode ?: result.reason}")
                    }
                }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        client.stopScan()
        update { copy(scanning = false) }
    }

    fun connect(address: String) {
        stopScan()
        update { copy(error = null) }
        client.connect(address).onFailure { showError(it.message ?: "连接失败") }
    }

    fun broadcast() {
        val current = state.value
        if (current.sending || current.role != DemoRole.SERVER) return
        val bytes = current.text.encodeToByteArray()
        if (bytes.size !in 1..MAX_DATA_BYTES) return showError("请选择有效的消息长度")
        update { copy(sending = true, error = null) }
        server.broadcast(bytes, onMainThread = true) { results ->
            update { copy(sending = false) }
            if (results.isEmpty()) showError("没有已连接设备")
            results.forEach { (address, result) ->
                addRecord(TransferRecord(++nextId, current.role, address, true, current.text,
                    bytes.size, checksum(bytes), result = result.exceptionOrNull()?.message ?: "广播完成",
                    failed = result.isFailure))
            }
        }
    }

    fun send() {
        val current = state.value
        if (current.sending) return
        val address = current.target ?: return showError("连接尚未就绪")
        val bytes = current.text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_DATA_BYTES) return showError("文本长度必须在 1 字节至 1 MiB 之间")
        val record = TransferRecord(++nextId, current.role, address, true, current.text, bytes.size,
            checksum(bytes), result = "发送中")
        val started = SystemClock.elapsedRealtime()
        addRecord(record)
        update { copy(sending = true, error = null) }
        val helper: JdcrBluetoothCommunicator = if (current.role == DemoRole.SERVER) server else client
        helper.send(address, bytes, onMainThread = true) { result ->
            val elapsed = SystemClock.elapsedRealtime() - started
            update {
                copy(sending = false, records = records.map {
                    if (it.id != record.id) it else it.copy(
                        result = if (result.isSuccess) "发送完成 · ${elapsed} ms" else "发送失败：${result.exceptionOrNull()?.message}",
                        failed = result.isFailure
                    )
                })
            }
        }
    }

    private fun addRecord(record: TransferRecord) {
        // 限制记录数量和总数据量，长文本反复测试时也不无限占用内存。
        var bytes = 0
        update {
            copy(records = (listOf(record) + records).take(30).takeWhile {
                bytes += it.bytes
                bytes <= 4 * MAX_DATA_BYTES
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun ScanResultWrapper.toDevice() = DemoDevice(
        result.device.address,
        result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
            ?: deviceName?.takeIf { it.isNotBlank() }
            ?: "未命名设备",
        result.rssi
    )

    private fun update(block: BleDemoState.() -> BleDemoState) {
        if (!closed) mutableState.value = state.value.block()
    }

    override fun onCleared() {
        closed = true
        scanJob?.cancel()
        context.unregisterReceiver(environmentReceiver)
        client.release()
        server.release()
        super.onCleared()
    }

    companion object {
        const val MAX_DATA_BYTES = 1024 * 1024

        fun testText(bytes: Int): String {
            val line = "BLE 测试文本 / 0123456789\n"
            val size = line.toByteArray(Charsets.UTF_8).size
            return line.repeat(bytes / size) + "x".repeat(bytes % size)
        }

        private fun checksum(bytes: ByteArray): String = CRC32().apply { update(bytes) }.value.toString(16).padStart(8, '0')
    }
}

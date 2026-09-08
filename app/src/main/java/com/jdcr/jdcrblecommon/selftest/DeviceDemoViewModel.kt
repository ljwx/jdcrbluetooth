package com.jdcr.jdcrblecommon.selftest

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jdcr.jdcrble.JdcrBleHelper
import com.jdcr.jdcrble.config.JdcrBleScanConfig
import com.jdcr.jdcrble.state.JdcrBleAvailableState
import com.jdcr.jdcrble.state.JdcrBleConnectState
import com.jdcr.jdcrble.state.JdcrBleScanResult
import com.jdcr.jdcrble.util.JdcrBleHexUtils.toHexString
import com.jdcr.jdcrblecommon.demo.DemoDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import java.util.Locale

enum class DeviceDemoKind(val title: String, val defaultAddress: String) {
    MICROBIT("Microbit", MicrobitConstants.TEST_ADDRESS_2),
    TUDAO("涂道", TudaoConstants.TEST_ADDRESS)
}

data class DeviceDemoState(
    val kind: DeviceDemoKind = DeviceDemoKind.MICROBIT,
    val address: String = kind.defaultAddress,
    val available: JdcrBleAvailableState = JdcrBleAvailableState.BleDisable,
    val connection: JdcrBleConnectState = JdcrBleConnectState.Void,
    val connectedAddress: String? = null,
    val scanning: Boolean = false,
    val devices: List<DemoDevice> = emptyList(),
    val speed: Int = 5,
    val notification: String? = null,
    val rssi: Int? = null,
    val error: String? = null
) {
    val busy: Boolean get() = connection !is JdcrBleConnectState.Void && connection !is JdcrBleConnectState.Disconnected
    val ready: Boolean get() = connection is JdcrBleConnectState.Ready
}

@SuppressLint("MissingPermission")
class DeviceDemoViewModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(DeviceDemoState())
    val state = mutableState.asStateFlow()
    private val drafts = mutableMapOf<DeviceDemoKind, DeviceDemoState>()
    private var helper: JdcrBleHelper? = null
    private var sessionScope: CoroutineScope? = null
    private var scanJob: Job? = null
    private var connectionJob: Job? = null

    @OptIn(FlowPreview::class)
    fun activate(kind: DeviceDemoKind) {
        if (helper != null && state.value.kind == kind) return
        check(helper == null) { "请先关闭当前设备 Demo" }
        val context = getApplication<Application>()
        val current = when (kind) {
            DeviceDemoKind.MICROBIT -> { BluetoothDeviceTest.init(context); BluetoothDeviceTest.getHelper() }
            DeviceDemoKind.TUDAO -> { BluetoothDeviceTudaoTest.init(context); BluetoothDeviceTudaoTest.getHelper() }
        }
        helper = current
        mutableState.value = drafts[kind] ?: DeviceDemoState(kind)
        val scope = CoroutineScope(SupervisorJob(viewModelScope.coroutineContext[Job]) + Dispatchers.Main.immediate)
        sessionScope = scope
        scope.launch {
            current.getAvailableStateFlow().collect { available ->
                update { copy(available = available) }
                if (available !is JdcrBleAvailableState.Ready && state.value.scanning) stopScan()
            }
        }
        scope.launch {
            // 页面只显示最新通知，避免传感器高频数据持续刷新界面。
            current.getNotificationDataFlow().sample(300).collect { data ->
                val bytes = data.value ?: return@collect
                update { copy(notification = "${data.characterUuid}\n${bytes.size} 字节 · ${bytes.take(32).toByteArray().toHexString()}") }
            }
        }
    }

    fun deactivate(): Job? {
        if (helper == null) return null
        sessionScope?.cancel()
        sessionScope = null
        scanJob = null
        connectionJob = null
        helper = null
        update { copy(connection = JdcrBleConnectState.Void, connectedAddress = null,
            scanning = false, devices = emptyList(), rssi = null, error = null) }
        drafts[state.value.kind] = state.value
        return when (state.value.kind) {
            DeviceDemoKind.MICROBIT -> { BluetoothDeviceTest.release(); null }
            DeviceDemoKind.TUDAO -> BluetoothDeviceTudaoTest.release()
        }
    }

    fun refreshEnvironment() { helper?.changeAvailableState() }

    fun missingPermissions(): Array<String> {
        refreshEnvironment()
        return (helper?.getAvailableState() as? JdcrBleAvailableState.MissPermission)?.permission ?: emptyArray()
    }

    fun setAddress(address: String) = update { copy(address = address) }
    fun setSpeed(speed: Int) = update { copy(speed = speed.coerceIn(0, 11)) }
    fun showError(error: String) = update { copy(error = error) }
    fun clearError() = update { copy(error = null) }

    fun startScan() {
        val current = helper ?: return
        if (state.value.scanning || state.value.busy) return
        update { copy(error = null, devices = emptyList()) }
        val flow = current.startScan(JdcrBleScanConfig(filterNullName = false)).getOrElse {
            return showError(it.message ?: "扫描失败")
        }
        update { copy(scanning = true) }
        scanJob?.cancel()
        scanJob = sessionScope?.launch {
            flow.collect { result ->
                when (result) {
                    is JdcrBleScanResult.ScanningList -> update { copy(devices = result.results.map {
                        DemoDevice(it.result.device.address, it.deviceName ?: "未命名设备", it.result.rssi)
                    }) }
                    is JdcrBleScanResult.ScanningSingle -> Unit
                    is JdcrBleScanResult.Finish -> update { copy(scanning = false) }
                    is JdcrBleScanResult.Failure -> update { copy(scanning = false,
                        error = result.t?.message ?: "扫描失败：${result.errorCode ?: result.reason}") }
                }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        helper?.stopScan()
        update { copy(scanning = false) }
    }

    fun connect(address: String = state.value.address) {
        val current = helper ?: return
        if (state.value.busy) return
        val target = address.trim().uppercase(Locale.ROOT)
        if (!BluetoothAdapter.checkBluetoothAddress(target)) return showError("蓝牙地址格式不正确")
        if (current.getAvailableState() !is JdcrBleAvailableState.Ready) return showError("蓝牙尚不可用")
        val rssi = state.value.devices.firstOrNull { it.address == target }?.rssi
        stopScan()
        update { copy(address = target, connectedAddress = target, error = null, rssi = rssi) }
        val result = when (state.value.kind) {
            DeviceDemoKind.MICROBIT -> BluetoothDeviceTest.connect(target)
            DeviceDemoKind.TUDAO -> BluetoothDeviceTudaoTest.connect(target)
        }
        val flow = result.getOrElse {
            update { copy(connectedAddress = null, error = it.message ?: "连接失败") }
            return
        } ?: return showError("无法获取连接状态")
        connectionJob?.cancel()
        connectionJob = sessionScope?.launch {
            flow.collect { connection -> update { copy(connection = connection) } }
        }
    }

    fun disconnect() {
        val address = state.value.connectedAddress ?: return
        when (state.value.kind) {
            DeviceDemoKind.MICROBIT -> BluetoothDeviceTest.disconnect(address)
            DeviceDemoKind.TUDAO -> BluetoothDeviceTudaoTest.disconnect(address)
        }
    }

    fun subscribe() = command { address ->
        when (state.value.kind) {
            DeviceDemoKind.MICROBIT -> {
                BluetoothDeviceTest.registerTemperature(address)
                BluetoothDeviceTest.registerAccelerometer(address)
                BluetoothDeviceTest.registerMagnetometer(address)
                BluetoothDeviceTest.registerIO(address)
                BluetoothDeviceTest.registerButton(address)
            }
            DeviceDemoKind.TUDAO -> BluetoothDeviceTudaoTest.registerNotification(address)
        }
    }

    fun unsubscribe() = command { helper?.stopAllNotify(it) }
    fun readTemperature() = command { BluetoothDeviceTest.readTemperature(it) }
    fun writeLed() = command { BluetoothDeviceTest.writeTextToLed(it) }
    fun motorForward() = command { BluetoothDeviceTudaoTest.motorForward(it, state.value.speed) }
    fun motorDualForward() = command { BluetoothDeviceTudaoTest.motorDualForward(it, state.value.speed) }
    fun stopMotor() = command { BluetoothDeviceTudaoTest.stopMotor(it) }

    fun showRssi() {
        val address = state.value.connectedAddress ?: state.value.address
        val rssi = helper?.getScanResult(address)?.result?.rssi
        if (rssi == null) showError("暂无该设备的扫描信号记录") else update { copy(rssi = rssi) }
    }

    private fun command(block: (String) -> Unit) {
        val target = state.value.connectedAddress?.takeIf { state.value.ready } ?: return showError("连接尚未就绪")
        runCatching { block(target) }.onFailure { showError(it.message ?: "操作失败") }
    }

    private fun update(block: DeviceDemoState.() -> DeviceDemoState) { mutableState.value = state.value.block() }

    override fun onCleared() {
        deactivate()
        super.onCleared()
    }
}

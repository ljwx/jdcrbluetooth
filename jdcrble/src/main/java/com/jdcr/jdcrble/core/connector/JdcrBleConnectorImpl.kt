package com.jdcr.jdcrble.core.connector

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresPermission
import com.jdcr.jdcrble.config.JdcrBleConfig
import com.jdcr.jdcrble.config.JdcrBleConnectConfig
import com.jdcr.jdcrble.config.MTU_DEFAULT_SIZE
import com.jdcr.jdcrble.config.MTU_PLACEHOLDER
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorAction
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorActionResult
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorImpl
import com.jdcr.jdcrble.core.communicator.NotificationData
import com.jdcr.jdcrble.data.JdcrBleCharacterInfo
import com.jdcr.jdcrble.data.JdcrBleServiceInfo
import com.jdcr.jdcrble.exception.JdcrBleConnectException
import com.jdcr.jdcrble.state.JdcrBleConnectState
import com.jdcr.jdcrble.util.JdcrBleLog
import com.jdcr.jdcrble.util.JdcrBlePermissionUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

open class JdcrBleConnectorImpl(
    private val context: Context,
    private val bleAdapter: BluetoothAdapter,
    private val bleConfig: JdcrBleConfig,
    private val action: JdcrBleCommunicatorImpl,
    private val coroutine: CoroutineScope,
) : JdcrBleConnector {

    private val connectConfigMap = ConcurrentHashMap<String, JdcrBleConnectConfig>()
    private val connections = ConnectionRegistry(bleConfig.maxConnectDevice)
    private val currentMtuMap = ConcurrentHashMap<String, Int>()
    private val connectTimeouts = ConnectionTimeouts(coroutine, bleConfig.connectTimeoutMs)
    private val disconnectTimeouts = ConnectionTimeouts(coroutine, bleConfig.disconnectTimeoutMs)
    private val activeDisconnectingSet = ConcurrentHashMap.newKeySet<String>()

    private fun getGattCallback(address: String, owner: StateFlow<JdcrBleConnectState>) =
        object : BluetoothGattCallback() {

            override fun onReadRemoteRssi(gatt: BluetoothGatt?, rssi: Int, status: Int) {
                connections.ifCurrent(address, owner) {
                    super.onReadRemoteRssi(gatt, rssi, status)
                    JdcrBleLog.i("读取的信号强度:$rssi")
                }
            }

            override fun onConnectionStateChange(
                gatt: BluetoothGatt?,
                status: Int,
                newState: Int
            ) {
                connections.ifCurrent(address, owner) {
                    super.onConnectionStateChange(gatt, status, newState)
                    gatt?.device ?: return
                    val device = gatt.device
                    val address = device.address

                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        if (JdcrBlePermissionUtils.checkConnectPermission(context.applicationContext)) {
                            serverExceptionAndGattDisconnect(device, gatt, status)
                        }
                        return
                    }

                    when (newState) {

                        BluetoothProfile.STATE_CONNECTING -> {
                            changeDeviceState(
                                address,
                                JdcrBleConnectState.Connecting(address),
                                gatt
                            )
                        }

                        BluetoothProfile.STATE_CONNECTED -> {
                            changeDeviceState(address, JdcrBleConnectState.Connected(address), gatt)
                            gatt.discoverServices()
                        }

                        BluetoothProfile.STATE_DISCONNECTING -> {
                            changeDeviceState(
                                address,
                                JdcrBleConnectState.Disconnecting(address),
                                gatt
                            )
                        }

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            val reason = if (activeDisconnectingSet.remove(address)) {
                                JdcrBleConnectState.DisconnectReason.Active
                            } else {
                                JdcrBleConnectState.DisconnectReason.Remote(
                                    status
                                )
                            }
                            changeDeviceState(
                                address,
                                JdcrBleConnectState.Disconnected(address, status, reason),
                                gatt
                            )
                        }
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
                connections.ifCurrent(address, owner) {
                    super.onServicesDiscovered(gatt, status)
                    gatt?.device ?: return
                    val device = gatt.device
                    val address = device.address
                    JdcrBleLog.i("onServicesDiscovered:$address")
                    changeDeviceState(
                        address,
                        JdcrBleConnectState.DiscoveredServices(address),
                        gatt
                    )
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        val mtu = connectConfigMap[address]?.mtu
                        val permission =
                            JdcrBlePermissionUtils.checkConnectPermission(context.applicationContext)
                        if (permission && mtu != null) {
                            changeDeviceState(
                                address,
                                JdcrBleConnectState.ModifyMtu(address, mtu),
                                gatt
                            )
                            val result = gatt.requestMtu(mtu)
                            if (!result) {
                                changeDeviceState(
                                    address,
                                    JdcrBleConnectState.Ready(address, MTU_DEFAULT_SIZE),
                                    gatt
                                )
                            }
                            JdcrBleLog.i("请求修改mtu大小:$result,$mtu")
                        } else {
                            changeDeviceState(
                                address,
                                JdcrBleConnectState.Ready(address, MTU_DEFAULT_SIZE),
                                gatt
                            )
                        }
                    } else {
                        JdcrBleLog.w("onServicesDiscovered失败")
                        serverExceptionAndGattDisconnect(device, gatt, status)
                    }
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt?,
                descriptor: BluetoothGattDescriptor?,
                status: Int
            ) {
                connections.ifCurrent(address, owner) {
                    super.onDescriptorWrite(gatt, descriptor, status)
                    gatt ?: return
                    val characteristic = descriptor?.characteristic
                    characteristic ?: return

                    val uuid = characteristic.uuid
                    val success = status == BluetoothGatt.GATT_SUCCESS
                    val descriptorUUID = descriptor.uuid
                    val address = gatt.device?.address ?: return
                    val currentAction = action.getCurrentAction(address)
                    if (currentAction is JdcrBleCommunicatorAction.EnableNotification && uuid == currentAction.characterUUID && descriptorUUID == currentAction.descriptorUUID) {
                        val service = characteristic.service?.uuid
                        val isEnable = currentAction.enable
                        val result = JdcrBleCommunicatorActionResult.Notification(
                            address,
                            service,
                            uuid,
                            descriptor.uuid,
                            isEnable,
                            currentAction.tag
                        )
                        action.onActionResult(success, currentAction.key, result)
                    }
                }
            }

            private fun onNotification(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                val uuid = characteristic.uuid
                JdcrBleLog.v("通知服务数据回调: $uuid")
                val address = gatt.device.address
                val service = characteristic.service?.uuid
                val result = NotificationData(address, service, uuid, value)
                action.onNotification(result)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt?,
                characteristic: BluetoothGattCharacteristic?
            ) {
                connections.ifCurrent(address, owner) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
                    gatt ?: return
                    characteristic ?: return
                    onNotification(gatt, characteristic, characteristic.value)
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                connections.ifCurrent(address, owner) {
                    onNotification(gatt, characteristic, value)
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt?,
                characteristic: BluetoothGattCharacteristic?,
                status: Int
            ) {
                connections.ifCurrent(address, owner) {
                    super.onCharacteristicWrite(gatt, characteristic, status)
                    JdcrBleLog.d("写数据原始结果:${status == BluetoothGatt.GATT_SUCCESS},${characteristic?.uuid}")
                    gatt ?: return
                    characteristic ?: return
                    val success = status == BluetoothGatt.GATT_SUCCESS
                    val uuid = characteristic.uuid
                    val address = gatt.device.address
                    val service = characteristic.service?.uuid
                    val key = JdcrBleCommunicatorAction.getWriteKey(address, service, uuid)
                    val result = JdcrBleCommunicatorActionResult.Write(
                        address,
                        service,
                        uuid,
                        action.getCurrentAction(address)?.tag
                    )
                    action.onActionResult(success, key, result)
                }
            }

            private fun characteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray?,
                status: Int
            ) {
                val uuid = characteristic.uuid
                val success = status == BluetoothGatt.GATT_SUCCESS
                val address = gatt.device.address
                val service = characteristic.service?.uuid
                val key = JdcrBleCommunicatorAction.getReadKey(address, service, uuid)
                val result = JdcrBleCommunicatorActionResult.Read(
                    address,
                    service,
                    uuid,
                    value,
                    action.getCurrentAction(address)?.tag
                )
                action.onActionResult(success, key, result)
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt?,
                characteristic: BluetoothGattCharacteristic?,
                status: Int
            ) {
                connections.ifCurrent(address, owner) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
                    gatt ?: return
                    characteristic ?: return
                    val value = characteristic?.value
                    characteristicRead(gatt, characteristic, value, status)
                }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                connections.ifCurrent(address, owner) {
                    characteristicRead(gatt, characteristic, value, status)
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt?, mtu: Int, status: Int) {
                connections.ifCurrent(address, owner) {
                    super.onMtuChanged(gatt, mtu, status)
                    gatt?.device ?: return
                    val device = gatt.device
                    val address = gatt.device.address
                    currentMtuMap[address] = mtu
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        JdcrBleLog.w("修改mtu失败:$status")
                    }
                    JdcrBleLog.i("实际mtu大小:$mtu")
                    action.setMaxDataSize(address, mtu - MTU_PLACEHOLDER)
                    changeDeviceState(address, JdcrBleConnectState.Ready(address, mtu = mtu), gatt)
                }
            }

        }

    override fun isConnect(address: String): Boolean = connections.isActive(address)

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun connect(
        address: String,
        config: JdcrBleConnectConfig?
    ): Result<StateFlow<JdcrBleConnectState>?> {
        val device: BluetoothDevice = try {
            bleAdapter.getRemoteDevice(address)
        } catch (e: Exception) {
            val log = "通过地址获取设备异常"
            JdcrBleLog.w(log, e)
            return Result.failure(JdcrBleConnectException(log))
        }
        return connect(device, config)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun connect(
        device: BluetoothDevice,
        config: JdcrBleConnectConfig?
    ): Result<StateFlow<JdcrBleConnectState>?> {
        val address = device.address
        JdcrBleLog.i("触发设备连接:${address}")
        val slot = connections.reserve(address)
        if (slot == null) {
            JdcrBleLog.w("连接已达上限,无法执行连接:$address")
            return Result.failure(JdcrBleConnectException("连接已达上限:$address"))
        }
        if (!slot.created) {
            JdcrBleLog.i("设备正在连接或已经连接:$address")
            return Result.success(slot.state)
        }
        val owner = slot.state
        connections.ifCurrent(address, owner) { config?.let { connectConfigMap[address] = it } }
        fun rollback() {
            connections.ifCurrent(address, owner) {
                connectConfigMap.remove(address)
                connections.remove(address, owner)
            }
        }
        val gatt = runCatching {
            device.connectGatt(
                context.applicationContext,
                config?.autoConnect ?: false,
                getGattCallback(address, owner),
                BluetoothDevice.TRANSPORT_LE,
            )
        }.getOrElse {
            rollback()
            JdcrBleLog.w("执行连接异常,${address}", it)
            return Result.failure(JdcrBleConnectException("执行连接异常:${it.message}"))
        }
        if (gatt == null) {
            "执行连接,gatt返回空,连接失败".let {
                JdcrBleLog.w(it)
                rollback()
                return Result.failure(JdcrBleConnectException(it))
            }
        }
        val attached = connections.ifCurrent(address, owner) {
            action.setGatt(address, gatt)
            if (owner.value !is JdcrBleConnectState.Ready) connectTimeout(address, gatt, owner)
        }
        if (!attached) {
            JdcrBleLog.d("连接已结束，释放迟到的 GATT")
            clearGattSource(address, gatt)
        }
        return Result.success(slot.state)
    }

    private fun getGatt(address: String): BluetoothGatt? {
        return action.getGatt(address)
    }

    private fun connectTimeout(address: String, gatt: BluetoothGatt, owner: StateFlow<JdcrBleConnectState>) {
        connectTimeouts.schedule(address) {
            connections.ifCurrent(address, owner) {
                if (owner.value is JdcrBleConnectState.Ready) return@ifCurrent
                changeDeviceState(
                    address,
                    JdcrBleConnectState.Disconnected(address, 0, JdcrBleConnectState.DisconnectReason.ConnectTimeout),
                    gatt
                )
            }
        }
    }

    override fun getDevice(address: String): BluetoothDevice? {
        return getGatt(address)?.device
    }

    override fun getConnectDevices(): List<BluetoothDevice>? {
        return action.getGattAll().map { it.device }
    }

    override fun getServiceStructure(address: String): List<JdcrBleServiceInfo>? {
        val state = connections.state(address) ?: return null
        if (state !is JdcrBleConnectState.Ready) return null
        return getGatt(address)?.services?.map { service ->
            JdcrBleServiceInfo(
                service.uuid,
                service.characteristics.map { character ->
                    JdcrBleCharacterInfo(
                        character.uuid,
                        character.properties,
                        character.descriptors.map {
                            it.uuid
                        }
                    )
                }
            )
        }
    }

    override fun getFinalMtu(address: String): Int? {
        return currentMtuMap[address]
    }

    @androidx.annotation.RequiresPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
    override fun disconnect(address: String) {
        JdcrBleLog.i("主动断开连接:$address")
        val owner = connections.owner(address) ?: return
        connections.ifCurrent(address, owner) {
            activeDisconnectingSet.add(address)
            disconnectTimeouts.schedule(address) {
                connections.ifCurrent(address, owner) {
                    JdcrBleLog.w("断开连接超时")
                    changeDeviceState(
                        address,
                        JdcrBleConnectState.Disconnected(address, 0, JdcrBleConnectState.DisconnectReason.DisconnectTimeout),
                        getGatt(address)
                    )
                }
            }
            getGatt(address)?.disconnect()
        }
    }

    @androidx.annotation.RequiresPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
    override fun disconnectAll() {
        JdcrBleLog.d("主动断开所有连接")
        connections.snapshot().forEach { (address, owner) ->
            connections.ifCurrent(address, owner) { disconnect(address) }
        }
    }

    @androidx.annotation.RequiresPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
    private fun clearGattSource(address: String, gatt: BluetoothGatt?) {
        runCatching {
            if (JdcrBlePermissionUtils.checkConnectPermission(context)) {
                gatt?.disconnect()
                gatt?.close()
            }
        }.onFailure {
            JdcrBleLog.w("主动关闭gatt失败:${address}", it)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun onBluetoothDisabled() {
        JdcrBleLog.w("检测到系统蓝牙关闭,强制断开连接")
        connections.snapshot().forEach { (address, owner) ->
            connections.ifCurrent(address, owner) {
                changeDeviceState(
                    address,
                    JdcrBleConnectState.Disconnected(
                        address,
                        0,
                        JdcrBleConnectState.DisconnectReason.BluetoothOff
                    ),
                    getGatt(address)
                )
            }
        }
    }


    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun serverExceptionAndGattDisconnect(
        device: BluetoothDevice,
        gatt: BluetoothGatt,
        status: Int
    ) {
        val address = device.address
        val state = connections.state(address)
        JdcrBleLog.d("蓝牙服务异常,上一个状态:${state?.desc}")
        changeDeviceState(
            address,
            JdcrBleConnectState.Disconnected(
                device.address,
                status,
                JdcrBleConnectState.DisconnectReason.Remote(status)
            ),
            gatt
        )
    }

    private fun changeDeviceState(
        address: String,
        status: JdcrBleConnectState,
        gatt: BluetoothGatt?
    ) {
        JdcrBleLog.i("触发连接状态变更:${status.desc},$address")
        connections.update(address, status)
        when (status) {
            is JdcrBleConnectState.Ready -> {
                connectTimeouts.cancel(address)
            }

            is JdcrBleConnectState.Disconnected -> {
                clearGattSource(address, gatt)
                clearDeviceSource(address)
            }

            else -> {

            }
        }
    }

    private fun clearDeviceSource(address: String) {
        action.removeGatt(address)
        currentMtuMap.remove(address)
        connectConfigMap.remove(address)
        connectTimeouts.cancel(address)
        disconnectTimeouts.cancel(address)
        activeDisconnectingSet.remove(address)
        try {
            action.deviceDisconnected(address)
        } finally {
            connections.remove(address)
        }
    }

    fun release() {
        connections.snapshot().forEach { (address, owner) ->
            connections.ifCurrent(address, owner) {
                changeDeviceState(
                    address,
                    JdcrBleConnectState.Disconnected(
                        address,
                        0,
                        JdcrBleConnectState.DisconnectReason.Active
                    ),
                    getGatt(address)
                )
            }
        }
    }

}
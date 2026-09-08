package com.jdcr.jdcrbleserver

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import com.jdcr.jdcrble.JdcrBleHelper
import com.jdcr.jdcrble.available.JdcrBleEnableReceiver
import com.jdcr.jdcrble.config.JdcrBleConnectConfig
import com.jdcr.jdcrble.config.JdcrBleScanConfig
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorAction
import com.jdcr.jdcrble.core.communicator.NotificationData
import com.jdcr.jdcrble.state.JdcrBleConnectState
import com.jdcr.jdcrble.state.JdcrBleScanResult
import com.jdcr.jdcrble.util.JdcrBleLog
import com.jdcr.jdcrble.util.JdcrBlePermissionUtils
import com.jdcr.jdcrble.util.JdcrBleUtils
import com.jdcr.jdcrbleserver.config.JdcrBleClientConfig
import com.jdcr.jdcrbleserver.config.JdcrBleProfile
import com.jdcr.jdcrbleserver.core.JdcrBleRuntime
import com.jdcr.jdcrbleserver.core.JdcrBluetoothCommunicator
import com.jdcr.jdcrbleserver.core.communicator.JdcrBleSendQueue
import com.jdcr.jdcrbleserver.core.protocol.JdcrBlePacketAssembler
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason
import com.jdcr.jdcrbleserver.state.JdcrBleClientState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 每个实例同一时间只连接一个服务端。 */
@SuppressLint("MissingPermission")
class JdcrBleClientHelper(context: Context, private val config: JdcrBleClientConfig = JdcrBleClientConfig()) : JdcrBluetoothCommunicator {
    private val context = context.applicationContext
    private val runtime = JdcrBleRuntime(config.transfer)
    private val lock = Any()
    private val state = MutableStateFlow<JdcrBleClientState>(JdcrBleClientState.Disconnected())
    private val enableReceiver = JdcrBleEnableReceiver(this.context)
    private var scanner: JdcrBleHelper? = null
    private var current: Connection? = null
    private var released = false

    private inner class Connection(val address: String) {
        val helper = JdcrBleHelper(context, config.ble)
        val assembler = JdcrBlePacketAssembler(config.transfer.maxDataBytes, config.transfer.receiveTimeoutMs)
        var mtu = 23
        var configuring = false
        var ready = false
        var states: Job? = null
        var timeout: Job? = null
        var expiry: Job? = null
        var sender: JdcrBleSendQueue? = null
    }

    fun getStateFlow() = state.asStateFlow()
    override fun getReceiveDataFlow() = runtime.inbox.flow
    override fun getErrorFlow() = runtime.errorFlow

    fun getMissingPermissions(): Array<String> = JdcrBlePermissionUtils.getMissPermission(context, config.ble.location)

    fun startScan(scanConfig: JdcrBleScanConfig? = null): Result<SharedFlow<JdcrBleScanResult>> = synchronized(lock) {
        runCatching {
            if (released) throw error(Reason.CLOSED, "客户端已释放")
            if (!JdcrBlePermissionUtils.checkScanPermission(context)) throw error(Reason.PERMISSION, "缺少蓝牙扫描权限")
            if (!JdcrBleUtils.isBluetoothEnable(context).getOrElse { false }) throw error(Reason.UNAVAILABLE, "蓝牙不可用")
            monitorBluetooth()
            val helper = scanner ?: JdcrBleHelper(context, config.ble).also { scanner = it }
            helper.startScan(scanConfig ?: JdcrBleScanConfig(
                filterNullName = false,
                scanFilters = JdcrBleScanConfig.getUUIDFilter(config.profile.serviceUuid)
            )).getOrThrow()
        }
    }

    fun stopScan() { synchronized(lock) { scanner?.stopScan() } }

    fun connect(address: String): Result<Unit> = synchronized(lock) {
        if (released) return Result.failure(error(Reason.CLOSED, "客户端已释放"))
        current?.let {
            return if (it.address == address) Result.success(Unit)
            else Result.failure(error(Reason.NOT_READY, "请先断开当前服务端"))
        }
        try {
            if (!JdcrBlePermissionUtils.checkConnectPermission(context)) throw error(Reason.PERMISSION, "缺少蓝牙连接权限")
            if (!JdcrBleUtils.isBluetoothEnable(context).getOrElse { false }) throw error(Reason.UNAVAILABLE, "蓝牙不可用")
            stopScan()
            val connection = Connection(address)
            current = connection
            state.value = JdcrBleClientState.Connecting(address)
            monitorBluetooth()
            if (current !== connection) throw error(Reason.UNAVAILABLE, "蓝牙不可用")
            connection.helper.setNotificationListener { receive(connection, it) }
            val flow = connection.helper.connect(address, JdcrBleConnectConfig(mtu = config.mtu)).getOrThrow()
                ?: throw error(Reason.GATT, "无法获取连接状态")
            connection.timeout = runtime.scope.launch {
                delay(config.readyTimeoutMs)
                synchronized(lock) { if (current === connection) close(connection, error(Reason.TIMEOUT, "连接初始化超时")) }
            }
            connection.expiry = runtime.scope.launch {
                while (isActive) {
                    delay(minOf(config.transfer.receiveTimeoutMs, 1000))
                    synchronized(lock) {
                        if (current === connection && connection.assembler.expire(SystemClock.elapsedRealtime())) {
                            close(connection, error(Reason.TIMEOUT, "数据接收超时"))
                        }
                    }
                }
            }
            connection.states = runtime.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                flow.collect { status -> synchronized(lock) {
                    if (current === connection) {
                        try {
                            when (status) {
                                is JdcrBleConnectState.Ready -> {
                                    connection.mtu = (status.mtu ?: 23).coerceIn(23, 517)
                                    if (!connection.configuring) configure(connection)
                                    else if (connection.ready) state.value = JdcrBleClientState.Ready(address, connection.mtu)
                                }
                                is JdcrBleConnectState.Disconnected -> {
                                    val reason = when (status.reason) {
                                        JdcrBleConnectState.DisconnectReason.ConnectTimeout,
                                        JdcrBleConnectState.DisconnectReason.DisconnectTimeout -> Reason.TIMEOUT
                                        JdcrBleConnectState.DisconnectReason.BluetoothOff -> Reason.UNAVAILABLE
                                        is JdcrBleConnectState.DisconnectReason.Remote -> if (status.status == 0) Reason.CLOSED else Reason.GATT
                                        else -> Reason.CLOSED
                                    }
                                    close(connection, error(reason, "连接已断开,原因:${status.reason.desc},状态码:${status.status}"))
                                }
                                is JdcrBleConnectState.Connecting -> state.value = JdcrBleClientState.Connecting(address)
                                else -> if (!connection.ready) state.value = JdcrBleClientState.Configuring(address)
                            }
                        } catch (e: Exception) {
                            close(connection, e)
                        }
                    }
                } }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            current?.let { close(it, e) } ?: run {
                state.value = JdcrBleClientState.Disconnected(e)
                runtime.report(address, e)
            }
            Result.failure(e)
        }
    }

    private fun configure(connection: Connection) {
        connection.configuring = true
        state.value = JdcrBleClientState.Configuring(connection.address)
        val characteristics = connection.helper.getServiceStructure(connection.address)
            ?.firstOrNull { it.uuid == config.profile.serviceUuid }?.characteristics
            ?: throw error(Reason.GATT, "未找到数据服务,服务:${config.profile.serviceUuid}")
        val write = characteristics.firstOrNull { it.uuid == config.profile.writeUuid }
        val indicate = characteristics.firstOrNull { it.uuid == config.profile.indicateUuid }
        if (write?.canWrite != true || indicate?.canIndicate != true || JdcrBleProfile.CCCD_UUID !in indicate.descriptorUuids) {
            throw error(Reason.GATT, "数据特征值或 CCCD 不兼容")
        }
        connection.helper.enableNotification(JdcrBleCommunicatorAction.EnableNotification(
            address = connection.address,
            serviceUUID = config.profile.serviceUuid,
            characterUUID = config.profile.indicateUuid,
            enable = true,
            isIndicationValue = true
        )) { result -> synchronized(lock) {
            if (current === connection) result.fold(onSuccess = {
                connection.sender = createSender(connection)
                connection.ready = true
                connection.timeout?.cancel()
                state.value = JdcrBleClientState.Ready(connection.address, connection.mtu)
                JdcrBleLog.i("BLE 客户端已就绪,设备:${connection.address},MTU:${connection.mtu}")
            }, onFailure = { close(connection, it) })
        } }
    }

    private fun receive(connection: Connection, data: NotificationData): Unit = synchronized(lock) {
        if (current !== connection || data.address != connection.address || data.serviceUuid != config.profile.serviceUuid ||
            data.characterUuid != config.profile.indicateUuid) return
        try {
            connection.assembler.accept(data.value ?: ByteArray(0), SystemClock.elapsedRealtime())
                ?.let {
                    runtime.inbox.offer(connection.address, it)
                    JdcrBleLog.d("BLE 客户端接收完成,设备:${connection.address},字节数:${it.size}")
                }
            Unit
        } catch (e: Exception) {
            close(connection, e)
        }
    }

    private fun createSender(connection: Connection) = JdcrBleSendQueue(runtime.scope, config.transfer,
        packetSize = { synchronized(lock) { minOf(connection.mtu - 3, 512) } },
        sendPacket = { packet ->
            val result = CompletableDeferred<Result<Unit>>()
            synchronized(lock) {
                if (current !== connection || !connection.ready) throw error(Reason.NOT_READY, "服务端连接尚未就绪")
                connection.helper.write(JdcrBleCommunicatorAction.Write(
                    address = connection.address,
                    serviceUUID = config.profile.serviceUuid,
                    characterUUID = config.profile.writeUuid,
                    writeData = packet,
                    writeType = JdcrBleCommunicatorAction.WRITE_TYPE_DEFAULT
                )) { result.complete(it.map { Unit }) }
            }
            result.await().getOrThrow()
        }, onFailure = { cause -> synchronized(lock) { if (current === connection) close(connection, cause) } })

    override fun send(address: String, data: ByteArray, onMainThread: Boolean, onComplete: ((Result<Unit>) -> Unit)?) {
        val sender = synchronized(lock) { current?.takeIf { it.address == address && it.ready }?.sender }
        if (sender == null) runtime.complete(onMainThread, onComplete, Result.failure(error(Reason.NOT_READY, "服务端连接尚未就绪")))
        else sender.send(data) {
            if (it.isSuccess) JdcrBleLog.d("BLE 客户端发送完成,设备:$address,字节数:${data.size}")
            runtime.complete(onMainThread, onComplete, it)
        }
    }

    fun send(data: ByteArray, onMainThread: Boolean = false, onComplete: ((Result<Unit>) -> Unit)? = null) {
        val address = synchronized(lock) { current?.address }
        if (address == null) runtime.complete(onMainThread, onComplete, Result.failure(error(Reason.NOT_READY, "尚未连接服务端")))
        else send(address, data, onMainThread, onComplete)
    }

    fun disconnect() { synchronized(lock) { current?.let { close(it) } } }

    private fun monitorBluetooth() {
        enableReceiver.register { result ->
            if (result.getOrNull() != true) synchronized(lock) {
                scanner?.stopScan()
                current?.let { close(it, result.exceptionOrNull() ?: error(Reason.UNAVAILABLE, "蓝牙已关闭")) }
            }
        }
    }

    private fun close(connection: Connection, cause: Throwable? = null) {
        if (current !== connection) return
        current = null
        connection.ready = false
        connection.timeout?.cancel()
        connection.expiry?.cancel()
        connection.states?.cancel()
        connection.assembler.clear()
        connection.sender?.close(cause ?: error(Reason.CLOSED, "主动断开连接"))
        connection.helper.setNotificationListener(null)
        runCatching { connection.helper.release() }.onFailure { runtime.report(connection.address, it) }
        state.value = JdcrBleClientState.Disconnected(cause)
        JdcrBleLog.i("BLE 客户端连接已结束,设备:${connection.address},原因:${cause?.message ?: "主动断开"}")
        if (cause != null) runtime.report(connection.address, cause)
    }

    override fun release() = synchronized(lock) {
        if (!released) {
            released = true
            current?.let { close(it) }
            scanner?.release()
            scanner = null
            enableReceiver.close()
            state.value = JdcrBleClientState.Released
            runtime.close()
            JdcrBleLog.i("BLE 客户端已释放")
        }
    }

    private fun error(reason: Reason, message: String) = JdcrBleDataException(reason, message)
}

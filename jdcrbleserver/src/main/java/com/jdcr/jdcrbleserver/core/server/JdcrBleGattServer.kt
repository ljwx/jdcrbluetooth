package com.jdcr.jdcrbleserver.core.server

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.jdcr.jdcrble.available.JdcrBleEnableReceiver
import com.jdcr.jdcrble.util.JdcrBleLog
import com.jdcr.jdcrbleserver.config.JdcrBleProfile
import com.jdcr.jdcrbleserver.config.JdcrBleServerConfig
import com.jdcr.jdcrbleserver.core.JdcrBleRuntime
import com.jdcr.jdcrbleserver.core.JdcrBluetoothCommunicator
import com.jdcr.jdcrbleserver.core.advertiser.JdcrBleAdvertiser
import com.jdcr.jdcrbleserver.core.communicator.JdcrBleSendQueue
import com.jdcr.jdcrbleserver.core.protocol.JdcrBlePacketAssembler
import com.jdcr.jdcrbleserver.data.JdcrBlePeerInfo
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason
import com.jdcr.jdcrbleserver.state.JdcrBleServerState
import com.jdcr.jdcrbleserver.util.JdcrBleServerPermissionUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

@SuppressLint("MissingPermission")
internal class JdcrBleGattServer(context: Context, private val config: JdcrBleServerConfig) : JdcrBluetoothCommunicator {
    private val context = context.applicationContext
    private val runtime = JdcrBleRuntime(config.transfer)
    private val lock = Any()
    private val state = MutableStateFlow<JdcrBleServerState>(JdcrBleServerState.Stopped)
    private val clients = MutableStateFlow<List<JdcrBlePeerInfo>>(emptyList())
    private val enableReceiver = JdcrBleEnableReceiver(this.context)
    private var active: Run? = null
    private var released = false

    private inner class Peer(val device: BluetoothDevice) {
        val address: String = device.address
        var mtu = 23
        var ready = false
        val assembler = JdcrBlePacketAssembler(config.transfer.maxDataBytes, config.transfer.receiveTimeoutMs)
        var sender: JdcrBleSendQueue? = null
    }

    private class Notification(val address: String, val result: CompletableDeferred<Unit> = CompletableDeferred())

    private inner class Run {
        var server: BluetoothGattServer? = null
        var advertiser: JdcrBleAdvertiser? = null
        val peers = linkedMapOf<String, Peer>()
        val sendMutex = Mutex()
        var pending: Notification? = null
        var timeout: Job? = null
        var expiry: Job? = null
        val write = BluetoothGattCharacteristic(config.profile.writeUuid,
            BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        val indicate = BluetoothGattCharacteristic(config.profile.indicateUuid,
            BluetoothGattCharacteristic.PROPERTY_INDICATE, BluetoothGattCharacteristic.PERMISSION_READ)
        val cccd = BluetoothGattDescriptor(JdcrBleProfile.CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE)
    }

    fun getStateFlow() = state.asStateFlow()
    fun getClientsFlow() = clients.asStateFlow()
    override fun getReceiveDataFlow() = runtime.inbox.flow
    override fun getErrorFlow() = runtime.errorFlow
    fun getMissingPermissions() = JdcrBleServerPermissionUtils.getMissingPermissions(context)

    fun start(): Result<Unit> = synchronized(lock) {
        if (released) return Result.failure(error(Reason.CLOSED, "服务端已释放"))
        if (active != null) return Result.success(Unit)
        try {
            val missing = getMissingPermissions()
            if (missing.isNotEmpty()) throw error(Reason.PERMISSION, "缺少蓝牙权限:${missing.joinToString()}")
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter = manager.adapter ?: throw error(Reason.UNAVAILABLE, "设备不支持蓝牙")
            if (!adapter.isEnabled) throw error(Reason.UNAVAILABLE, "蓝牙已关闭")
            if (!adapter.isMultipleAdvertisementSupported) throw error(Reason.UNAVAILABLE, "设备不支持 BLE 广播")
            enableReceiver.register { result ->
                if (result.getOrNull() == false) synchronized(lock) {
                    active?.let { fail(it, error(Reason.UNAVAILABLE, "蓝牙已关闭")) }
                }
            }
            val run = Run()
            active = run
            state.value = JdcrBleServerState.Starting
            JdcrBleLog.i("BLE 服务端开始启动,服务:${config.profile.serviceUuid}")
            run.indicate.addDescriptor(run.cccd)
            val service = BluetoothGattService(config.profile.serviceUuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(run.write)
            service.addCharacteristic(run.indicate)
            run.advertiser = JdcrBleAdvertiser(adapter)
            run.server = manager.openGattServer(context, callback(run))
                ?: throw error(Reason.UNAVAILABLE, "无法打开 GATT 服务端")
            if (run.server?.addService(service) != true) throw error(Reason.GATT, "无法添加 GATT 服务")
            run.timeout = runtime.scope.launch {
                delay(config.startTimeoutMs)
                synchronized(lock) { if (active === run) fail(run, error(Reason.TIMEOUT, "服务端启动超时")) }
            }
            run.expiry = runtime.scope.launch {
                while (isActive) {
                    delay(minOf(config.transfer.receiveTimeoutMs, 1000))
                    synchronized(lock) {
                        if (active === run) run.peers.values.toList().forEach { peer ->
                            if (peer.assembler.expire(SystemClock.elapsedRealtime())) {
                                removePeer(run, peer, error(Reason.TIMEOUT, "数据接收超时"))
                            }
                        }
                    }
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            active?.let { closeRun(it, e) }
            state.value = JdcrBleServerState.Failed(e)
            runtime.report(null, e)
            Result.failure(e)
        }
    }

    private fun callback(run: Run) = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) = guarded(run) {
            if (status != BluetoothGatt.GATT_SUCCESS) throw error(Reason.GATT, "GATT 服务注册失败,状态码:$status")
            run.advertiser?.start(config.profile.serviceUuid, config.advertise) { result ->
                guarded(run) {
                    result.getOrThrow()
                    run.timeout?.cancel()
                    state.value = JdcrBleServerState.Running
                    JdcrBleLog.i("BLE 服务端已启动,广播已开启")
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = guarded(run) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                val reason = if (status == BluetoothGatt.GATT_SUCCESS) Reason.CLOSED else Reason.GATT
                run.peers[device.address]?.let { removePeer(run, it, error(reason, "设备断开连接,状态码:$status"), false) }
            } else if (newState == BluetoothProfile.STATE_CONNECTED && !run.peers.containsKey(device.address)) {
                if (run.peers.size >= config.maxClients) {
                    JdcrBleLog.w("BLE 服务端连接数已达上限,拒绝连接,设备:${device.address},上限:${config.maxClients}")
                    run.server?.cancelConnection(device)
                } else {
                    run.peers[device.address] = Peer(device)
                    publish(run)
                    JdcrBleLog.i("BLE 服务端收到连接,设备:${device.address},连接数:${run.peers.size}")
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) = guarded(run) {
            run.peers[device.address]?.let { peer ->
                val size = mtu.coerceIn(23, 517)
                if (peer.mtu != size) JdcrBleLog.d("BLE 服务端 MTU 更新,设备:${peer.address},MTU:$size")
                peer.mtu = size
            }
            publish(run)
        }

        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int,
            characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean,
            offset: Int, value: ByteArray) = guarded(run) {
            val peer = run.peers[device.address]
            var status = when {
                !matches(characteristic, config.profile.writeUuid) -> BluetoothGatt.GATT_WRITE_NOT_PERMITTED
                preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                peer?.ready != true -> BluetoothGatt.GATT_FAILURE
                value.size > minOf(peer.mtu - 3, 512) -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                else -> BluetoothGatt.GATT_SUCCESS
            }
            var failure: Throwable? = null
            if (status == BluetoothGatt.GATT_SUCCESS && peer != null) {
                try {
                    peer.assembler.accept(value, SystemClock.elapsedRealtime())?.let {
                        runtime.inbox.offer(peer.address, it)
                        JdcrBleLog.d("BLE 服务端接收完成,设备:${peer.address},字节数:${it.size}")
                    }
                } catch (e: Exception) {
                    status = BluetoothGatt.GATT_FAILURE
                    failure = e
                }
            }
            if (responseNeeded) run.server?.sendResponse(device, requestId, status, offset, null)
            if (failure != null && peer != null) removePeer(run, peer, failure)
        }

        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int,
            descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean,
            offset: Int, value: ByteArray) = guarded(run) {
            val peer = run.peers[device.address]
            val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
            val disable = value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            val status = when {
                !matchesCccd(descriptor) || peer == null -> BluetoothGatt.GATT_WRITE_NOT_PERMITTED
                preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                value.size != 2 -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                !enable && !disable -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                else -> BluetoothGatt.GATT_SUCCESS
            }
            if (status == BluetoothGatt.GATT_SUCCESS && peer != null) {
                if (peer.ready != enable) JdcrBleLog.i("BLE 服务端订阅状态变化,设备:${peer.address},已就绪:$enable")
                peer.ready = enable
                if (enable && peer.sender == null) peer.sender = createSender(run, peer)
                if (disable) {
                    peer.sender?.close(error(Reason.NOT_READY, "客户端已取消订阅"))
                    peer.sender = null
                    peer.assembler.clear()
                }
            }
            if (responseNeeded) run.server?.sendResponse(device, requestId, status, offset, null)
            publish(run)
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int,
            descriptor: BluetoothGattDescriptor) = guarded(run) {
            val peer = run.peers[device.address]
            val status = when {
                !matchesCccd(descriptor) || peer == null -> BluetoothGatt.GATT_READ_NOT_PERMITTED
                offset !in 0..2 -> BluetoothGatt.GATT_INVALID_OFFSET
                else -> BluetoothGatt.GATT_SUCCESS
            }
            val bytes = if (peer?.ready == true) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            run.server?.sendResponse(device, requestId, status, offset,
                if (status == BluetoothGatt.GATT_SUCCESS) bytes.copyOfRange(offset, bytes.size) else null)
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int,
            characteristic: BluetoothGattCharacteristic) = guarded(run) {
            run.server?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
            Unit
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) = guarded(run) {
            run.server?.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            Unit
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) = guarded(run) {
            run.pending?.takeIf { it.address == device.address }?.let {
                if (status == BluetoothGatt.GATT_SUCCESS) it.result.complete(Unit)
                else it.result.completeExceptionally(error(Reason.GATT, "指示发送失败,状态码:$status"))
            }
        }
    }

    private fun createSender(run: Run, peer: Peer) = JdcrBleSendQueue(runtime.scope, config.transfer,
        packetSize = { synchronized(lock) { minOf(peer.mtu - 3, 512) } },
        sendPacket = { packet -> notify(run, peer, packet) },
        onFailure = { cause -> synchronized(lock) {
            if (active === run && run.peers[peer.address] === peer) removePeer(run, peer, cause)
        } })

    private suspend fun notify(run: Run, peer: Peer, value: ByteArray) = run.sendMutex.withLock {
        val notification = synchronized(lock) {
            if (active !== run || run.peers[peer.address] !== peer || !peer.ready) {
                throw error(Reason.NOT_READY, "客户端连接尚未就绪")
            }
            val server = checkNotNull(run.server)
            val pending = Notification(peer.address)
            run.pending = pending
            try {
                val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server.notifyCharacteristicChanged(peer.device, run.indicate, true, value) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run.indicate.value = value
                    @Suppress("DEPRECATION")
                    server.notifyCharacteristicChanged(peer.device, run.indicate, true)
                }
                if (!accepted) throw error(Reason.GATT, "系统拒绝指示发送请求")
            } catch (e: Exception) {
                run.pending = null
                throw e
            }
            pending
        }
        // GATT 回调不携带发送标识；即使设备断开，也需等本次回调结束，避免错配后续发送。
        withContext(NonCancellable) {
            try {
                withTimeout(config.transfer.packetTimeoutMs) { notification.result.await() }
            } catch (e: TimeoutCancellationException) {
                synchronized(lock) {
                    if (active === run) fail(run, error(Reason.TIMEOUT, "指示回调超时,需重新启动服务端"))
                }
                throw e
            } finally {
                synchronized(lock) { if (run.pending === notification) run.pending = null }
            }
        }
    }

    override fun send(address: String, data: ByteArray, onMainThread: Boolean, onComplete: ((Result<Unit>) -> Unit)?) {
        val sender = synchronized(lock) { active?.peers?.get(address)?.takeIf { it.ready }?.sender }
        if (sender == null) runtime.complete(onMainThread, onComplete, Result.failure(error(Reason.NOT_READY, "客户端连接尚未就绪")))
        else sender.send(data) {
            if (it.isSuccess) JdcrBleLog.d("BLE 服务端发送完成,设备:$address,字节数:${data.size}")
            runtime.complete(onMainThread, onComplete, it)
        }
    }

    fun broadcast(data: ByteArray, onMainThread: Boolean, onComplete: ((Map<String, Result<Unit>>) -> Unit)?) {
        val targets = synchronized(lock) { active?.peers?.keys?.toList().orEmpty() }
        if (targets.isEmpty()) {
            runtime.dispatch(onMainThread) { onComplete?.invoke(emptyMap()) }
            return
        }
        val results = linkedMapOf<String, Result<Unit>>()
        targets.forEach { address -> send(address, data, false) { result ->
            val complete = synchronized(results) {
                results[address] = result
                if (results.size == targets.size) results.toMap() else null
            }
            if (complete != null) runtime.dispatch(onMainThread) { onComplete?.invoke(complete) }
        } }
    }

    fun disconnect(address: String) = synchronized(lock) {
        active?.let { run -> run.peers[address]?.let { removePeer(run, it, error(Reason.CLOSED, "主动断开连接")) } }
    }

    fun stop() = synchronized(lock) {
        if (!released) {
            active?.let { closeRun(it, error(Reason.CLOSED, "服务端已停止")) }
            enableReceiver.unregister()
            state.value = JdcrBleServerState.Stopped
        }
    }

    override fun release() = synchronized(lock) {
        if (!released) {
            released = true
            active?.let { closeRun(it, error(Reason.CLOSED, "服务端已释放")) }
            enableReceiver.close()
            state.value = JdcrBleServerState.Released
            runtime.close()
            JdcrBleLog.i("BLE 服务端已释放")
        }
    }

    private fun removePeer(run: Run, peer: Peer, cause: Throwable, cancelConnection: Boolean = true) {
        run.peers.remove(peer.address)
        peer.ready = false
        peer.assembler.clear()
        peer.sender?.close(cause)
        if (cancelConnection) runCatching { run.server?.cancelConnection(peer.device) }.onFailure { runtime.report(peer.address, it) }
        runtime.report(peer.address, cause)
        publish(run)
        JdcrBleLog.i("BLE 服务端连接已结束,设备:${peer.address},原因:${cause.message},连接数:${run.peers.size}")
    }

    private fun publish(run: Run) {
        clients.value = run.peers.values.map { JdcrBlePeerInfo(it.address, it.mtu, it.ready) }
    }

    private fun fail(run: Run, cause: Throwable) {
        closeRun(run, cause)
        state.value = JdcrBleServerState.Failed(cause)
        runtime.report(null, cause)
    }

    private fun closeRun(run: Run, cause: Throwable) {
        active = null
        run.timeout?.cancel()
        run.expiry?.cancel()
        run.pending?.result?.completeExceptionally(cause)
        run.peers.values.toList().forEach { peer ->
            peer.ready = false
            peer.assembler.clear()
            peer.sender?.close(cause)
            runCatching { run.server?.cancelConnection(peer.device) }
        }
        run.peers.clear()
        runCatching { run.advertiser?.stop() }
        runCatching { run.server?.close() }
        clients.value = emptyList()
        JdcrBleLog.i("BLE 服务端已停止,原因:${cause.message}")
    }

    private inline fun guarded(run: Run, block: () -> Unit) = synchronized(lock) {
        if (active === run) try { block() } catch (e: Exception) { fail(run, e) }
    }

    private fun error(reason: Reason, message: String) = JdcrBleDataException(reason, message)

    private fun matches(characteristic: BluetoothGattCharacteristic?, uuid: UUID): Boolean =
        characteristic?.uuid == uuid && characteristic.service?.uuid == config.profile.serviceUuid

    private fun matchesCccd(descriptor: BluetoothGattDescriptor): Boolean =
        descriptor.uuid == JdcrBleProfile.CCCD_UUID && matches(descriptor.characteristic, config.profile.indicateUuid)
}

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
package com.jdcr.jdcrble

import com.jdcr.jdcrbleserver.core.protocol.*
import kotlinx.cinterop.*
import com.jdcr.jdcrbleserver.config.JdcrBleTransferConfig
import com.jdcr.jdcrbleserver.config.JdcrBleUuids
import com.jdcr.jdcrbleserver.core.communicator.JdcrBleSendQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import platform.CoreBluetooth.*
import platform.Foundation.*
import platform.darwin.NSObject
import platform.posix.memcpy

/** 在主线程创建及调用。扫描及连接均限定为指定服务。写入按序等待系统确认。 */
class IosBleClient(
    service: String = JdcrBleUuids.SERVICE,
    write: String = JdcrBleUuids.WRITE,
    indicate: String = JdcrBleUuids.INDICATE,
    private val transfer: JdcrBleTransferConfig = JdcrBleTransferConfig(),
    private val received: (ByteArray) -> Unit,
    failure: (String) -> Unit,
) : NSObject(), CBCentralManagerDelegateProtocol, CBPeripheralDelegateProtocol {
    private val reportFailure: (String) -> Unit = { message ->
        notifyBleCallback("failure") { failure(message) }
    }

    enum class State { Unavailable, Idle, Scanning, Connecting, Ready, Closed }
    private val serviceId = CBUUID.UUIDWithString(service)
    private val writeId = CBUUID.UUIDWithString(write)
    private val notifyId = CBUUID.UUIDWithString(indicate)
    private val status = MutableStateFlow(State.Unavailable)
    val state = status.asStateFlow()
    private val found = MutableStateFlow<Map<String, String>>(emptyMap())
    val devices = found.asStateFlow()
    private val peers = mutableMapOf<String, CBPeripheral>()
    private val assembler = JdcrBlePacketAssembler(transfer.maxDataBytes, transfer.receiveTimeoutMs)
    private var peer: CBPeripheral? = null
    private var output: CBCharacteristic? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sender: JdcrBleSendQueue? = null
    private var ack: CompletableDeferred<Unit>? = null
    private val manager = CBCentralManager(this, null)

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        if (status.value == State.Closed) return
        if (central.state == CBManagerStatePoweredOn) status.value = State.Idle
        else {
            reset(State.Unavailable)
            peers.clear()
            found.value = emptyMap()
        }
    }

    fun scan() {
        if (status.value != State.Idle) return reportFailure("当前蓝牙状态无法扫描")
        peers.clear()
        found.value = emptyMap()
        status.value = State.Scanning
        manager.scanForPeripheralsWithServices(listOf(serviceId), null)
    }

    fun stopScan() {
        if (status.value == State.Scanning) {
            manager.stopScan()
            status.value = State.Idle
        }
    }

    override fun centralManager(central: CBCentralManager, didDiscoverPeripheral: CBPeripheral,
                                advertisementData: Map<Any?, *>, RSSI: NSNumber) {
        if (status.value != State.Scanning) return
        val id = didDiscoverPeripheral.identifier.UUIDString
        peers[id] = didDiscoverPeripheral
        found.value += id to (didDiscoverPeripheral.name ?: id)
    }

    fun connect(id: String) {
        stopScan()
        val device = connectionTarget(status.value == State.Idle, peers, id, reportFailure) ?: return
        peer = device
        status.value = State.Connecting
        device.delegate = this
        manager.connectPeripheral(device, null)
    }

    override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
        if (didConnectPeripheral == peer) didConnectPeripheral.discoverServices(listOf(serviceId))
    }

    @ObjCSignatureOverride
    override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
        if (peer == didFailToConnectPeripheral) fail(error, "连接失败")
    }

    @ObjCSignatureOverride
    override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
        if (peer == didDisconnectPeripheral) fail(error, "连接已断开")
    }

    override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
        if (peripheral != peer) return
        val target = peripheral.services?.filterIsInstance<CBService>()?.firstOrNull { it.UUID == serviceId }
        if (target == null || didDiscoverServices != null) return fail(didDiscoverServices, "未找到服务")
        peripheral.discoverCharacteristics(listOf(writeId, notifyId), target)
    }

    override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
        if (peripheral != peer) return
        val chars = didDiscoverCharacteristicsForService.characteristics.orEmpty().filterIsInstance<CBCharacteristic>()
        output = chars.firstOrNull { it.UUID == writeId }
        val notify = chars.firstOrNull { it.UUID == notifyId }
        if (error != null || notify == null || output == null) return fail(error, "特征不匹配")
        peripheral.setNotifyValue(true, notify)
    }

    @ObjCSignatureOverride
    override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) {
        if (peripheral != peer) return
        if (error != null || !didUpdateNotificationStateForCharacteristic.isNotifying()) return fail(error, "订阅失败")
        if (sender != null) return
        sender = JdcrBleSendQueue(scope, transfer, {
            minOf(512, peripheral.maximumWriteValueLengthForType(CBCharacteristicWriteWithResponse).toInt())
        }, { packet ->
            val signal = CompletableDeferred<Unit>()
            ack = signal
            try {
                val data = packet.usePinned { NSData.create(bytes = it.addressOf(0), length = packet.size.toULong()) }
                peripheral.writeValue(data, checkNotNull(output), CBCharacteristicWriteWithResponse)
                signal.await()
            } finally {
                if (ack === signal) ack = null
            }
        }, { if (peer == peripheral) fail(null, it.message ?: "写入失败") })
        status.value = State.Ready
    }

    @ObjCSignatureOverride
    override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
        if (peripheral != peer) return
        val value = didUpdateValueForCharacteristic.value
        if (error != null || value == null || value.length !in 16uL..512uL) return fail(error, "无效分片")
        val bytes = ByteArray(value.length.toInt())
        bytes.usePinned { memcpy(it.addressOf(0), value.bytes, value.length) }
        val message = try {
            assembler.accept(bytes, (NSProcessInfo.processInfo.systemUptime * 1000).toLong())
        } catch (e: Exception) { return fail(null, e.message ?: "重组错误") }
        if (message != null) notifyBleCallback("received") { received(message) }
    }

    fun send(data: ByteArray, finished: (Boolean) -> Unit) {
        val queue = sender ?: return finished(false)
        queue.send(data) { finished(it.isSuccess) }
    }

    @ObjCSignatureOverride
    override fun peripheral(peripheral: CBPeripheral, didWriteValueForCharacteristic: CBCharacteristic, error: NSError?) {
        if (peripheral != peer || didWriteValueForCharacteristic != output) return
        if (error == null) ack?.complete(Unit)
        else ack?.completeExceptionally(IllegalStateException(error.localizedDescription))
    }

    private fun fail(error: NSError?, message: String) {
        disconnect()
        reportFailure(error?.localizedDescription ?: message)
    }

    private fun reset(next: State) {
        peer?.delegate = null
        peer = null
        output = null
        assembler.clear()
        val previous = sender
        sender = null
        ack = null
        status.value = next
        previous?.close()
    }

    fun disconnect() {
        val device = peer ?: return
        manager.cancelPeripheralConnection(device)
        reset(State.Idle)
    }

    fun close() {
        stopScan()
        peer?.let { manager.cancelPeripheralConnection(it) }
        manager.delegate = null
        peers.clear()
        found.value = emptyMap()
        reset(State.Closed)
        scope.cancel()
    }
}

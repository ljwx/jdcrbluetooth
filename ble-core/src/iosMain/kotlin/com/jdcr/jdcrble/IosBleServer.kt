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

/** 主线程使用。按订阅者隔离重组状态，发送完成仅表示系统已接受全部分片。 */
class IosBleServer(
    service: String = JdcrBleUuids.SERVICE,
    write: String = JdcrBleUuids.WRITE,
    indicate: String = JdcrBleUuids.INDICATE,
    private val transfer: JdcrBleTransferConfig = JdcrBleTransferConfig(),
    private val received: (String, ByteArray) -> Unit,
    failure: (String) -> Unit,
) : NSObject(), CBPeripheralManagerDelegateProtocol {
    private val reportFailure: (String) -> Unit = { message ->
        notifyBleCallback("failure") { failure(message) }
    }

    enum class State { Unavailable, Idle, Starting, Advertising, Closed }
    private val status = MutableStateFlow(State.Unavailable)
    val state = status.asStateFlow()
    private val subscribers = MutableStateFlow<Set<String>>(emptySet())
    val clients = subscribers.asStateFlow()
    private val serviceId = CBUUID.UUIDWithString(service)
    private val input = CBMutableCharacteristic(CBUUID.UUIDWithString(write),
        CBCharacteristicPropertyWrite, null, CBAttributePermissionsWriteable)
    private val output = CBMutableCharacteristic(CBUUID.UUIDWithString(indicate),
        CBCharacteristicPropertyIndicate, null, 0u)
    private val peers = mutableMapOf<String, CBCentral>()
    private val decoders = mutableMapOf<String, JdcrBlePacketAssembler>()
    private var active: CBMutableService? = null
    private val manager = CBPeripheralManager(this, null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val queues = mutableMapOf<String, JdcrBleSendQueue>()
    private var writable = CompletableDeferred<Unit>()

    override fun peripheralManagerDidUpdateState(peripheral: CBPeripheralManager) {
        if (status.value == State.Closed) return
        if (peripheral.state == CBManagerStatePoweredOn) status.value = State.Idle
        else reset(State.Unavailable)
    }

    private var advertisedName: String? = null

    fun start() = start(null)

    fun start(localName: String?) {
        if (status.value != State.Idle) return reportFailure("当前蓝牙状态无法启动广播")
        advertisedName = localName?.takeIf { it.isNotBlank() }
        status.value = State.Starting
        val service = CBMutableService(serviceId, true)
        service.setCharacteristics(listOf(input, output))
        active = service
        manager.addService(service)
    }

    override fun peripheralManager(peripheral: CBPeripheralManager, didAddService: CBService, error: NSError?) {
        if (didAddService != active) return
        if (error != null) { stop(); reportFailure(error.localizedDescription); return }
        val advertisement = mutableMapOf<Any?, Any>(CBAdvertisementDataServiceUUIDsKey to listOf(serviceId))
        advertisedName?.let { advertisement[CBAdvertisementDataLocalNameKey] = it }
        manager.startAdvertising(advertisement)
    }

    override fun peripheralManagerDidStartAdvertising(peripheral: CBPeripheralManager, error: NSError?) {
        if (status.value != State.Starting) return
        if (error != null) { stop(); reportFailure(error.localizedDescription); return }
        status.value = State.Advertising
    }

    @ObjCSignatureOverride
    override fun peripheralManager(peripheral: CBPeripheralManager, central: CBCentral, didSubscribeToCharacteristic: CBCharacteristic) {
        if (didSubscribeToCharacteristic != output || active == null) return
        val key = central.identifier.UUIDString
        if (peers[key] == central) return
        queues.remove(key)?.close()
        queues[key] = JdcrBleSendQueue(scope, transfer, {
            minOf(512, central.maximumUpdateValueLength.toInt())
        }, { packet ->
            val data = packet.usePinned { NSData.create(bytes = it.addressOf(0), length = packet.size.toULong()) }
            while (!manager.updateValue(data, output, listOf(central))) writable.await()
        }, {
            queues.remove(key)
            peers.remove(key)
            decoders.remove(key)
            subscribers.value = peers.keys.toSet()
            reportFailure(it.message ?: "发送失败，请重新订阅")
        })
        peers[key] = central
        decoders[key] = JdcrBlePacketAssembler(transfer.maxDataBytes, transfer.receiveTimeoutMs)
        subscribers.value = peers.keys.toSet()
    }

    @ObjCSignatureOverride
    override fun peripheralManager(peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFromCharacteristic: CBCharacteristic) {
        val key = central.identifier.UUIDString
        peers.remove(key)
        decoders.remove(key)
        subscribers.value = peers.keys.toSet()
        queues.remove(key)?.close()
    }

    override fun peripheralManager(peripheral: CBPeripheralManager, didReceiveWriteRequests: List<*>) {
        val requests = didReceiveWriteRequests.filterIsInstance<CBATTRequest>()
        val request = requests.firstOrNull() ?: return
        val key = request.central.identifier.UUIDString
        val value = request.value
        val decoder = decoders[key]
        if (requests.size != 1 || request.offset != 0uL || request.characteristic != input ||
            decoder == null || value == null || value.length !in 16uL..512uL) {
            peripheral.respondToRequest(request, CBATTErrorInvalidAttributeValueLength)
            return
        }
        val bytes = ByteArray(value.length.toInt())
        bytes.usePinned { memcpy(it.addressOf(0), value.bytes, value.length) }
        val message = try {
            decoder.accept(bytes, (NSProcessInfo.processInfo.systemUptime * 1000).toLong())
        } catch (e: Exception) {
            peripheral.respondToRequest(request, CBATTErrorUnlikelyError)
            reportFailure(e.message ?: "重组错误")
            return
        }
        peripheral.respondToRequest(request, CBATTErrorSuccess)
        if (message != null) notifyBleCallback("received") { received(key, message) }
    }

    fun send(id: String, data: ByteArray, finished: (Boolean) -> Unit) {
        val queue = queues[id] ?: return finished(false)
        queue.send(data) { finished(it.isSuccess) }
    }

    override fun peripheralManagerIsReadyToUpdateSubscribers(peripheral: CBPeripheralManager) {
        val previous = writable
        writable = CompletableDeferred()
        previous.complete(Unit)
    }

    private fun reset(next: State) {
        active = null
        peers.clear()
        decoders.clear()
        subscribers.value = emptySet()
        status.value = next
        val previous = queues.values.toList()
        queues.clear()
        previous.forEach { it.close() }
    }

    fun stop() {
        if (active == null) return
        manager.stopAdvertising()
        manager.removeAllServices()
        reset(State.Idle)
    }

    fun close() {
        manager.delegate = null
        if (active != null) {
            manager.stopAdvertising()
            manager.removeAllServices()
        }
        reset(State.Closed)
        scope.cancel()
    }
}

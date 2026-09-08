package com.jdcr.jdcrble.core.communicator

import android.Manifest
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresPermission
import com.jdcr.jdcrble.config.BleCommunicateConfig
import com.jdcr.jdcrble.config.MTU_DEFAULT_SIZE
import com.jdcr.jdcrble.config.MTU_PLACEHOLDER
import com.jdcr.jdcrble.core.communicator.JdcrBleCommunicatorAction.Companion.WRITE_TYPE_NO_RESPONSE
import com.jdcr.jdcrble.exception.JdcrBleCommunicationException
import com.jdcr.jdcrble.util.JdcrBleLog
import com.jdcr.jdcrble.util.JdcrBlePermissionUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.milliseconds

data class JdcrBleActionWrapper(
    val action: JdcrBleCommunicatorAction,
    val onComplete: ((Result<JdcrBleCommunicatorActionResult>) -> Unit)?,
    val inMainThread: Boolean
)

class JdcrBleCommunicatorImpl(
    private val context: Context,
    private val config: BleCommunicateConfig,
    private val coroutine: CoroutineScope
) : JdcrBleCommunicator {

    private val gatts = ConcurrentHashMap<String, BluetoothGatt>()

    private var actionChannelMap = ConcurrentHashMap<String, Channel<JdcrBleActionWrapper>>()

    private var currentActionMap = ConcurrentHashMap<String, JdcrBleCommunicatorAction>()
    private val pendingActions = ConcurrentHashMap<String, PendingAction>()

    private val notification = MutableSharedFlow<NotificationData>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val dataMaxSizeMap = ConcurrentHashMap<String, Int>()

    @Volatile
    private var notificationListener: ((NotificationData) -> Unit)? = null

    fun setNotificationListener(listener: ((NotificationData) -> Unit)?) {
        notificationListener = listener
    }

    private val notifyThrottleMap =
        ConcurrentHashMap<String, JdcrBleCommunicatorAction.EnableNotification>()

    private fun initChannel(address: String) {

        fun resultComplete(
            wrapper: JdcrBleActionWrapper,
            result: Result<JdcrBleCommunicatorActionResult>
        ) {
            wrapper.onComplete?.let {
                coroutine.launch {
                    runCatching {
                        if (wrapper.inMainThread) {
                            withContext(Dispatchers.Main) {
                                it(result)
                            }
                        } else {
                            it(result)
                        }
                    }.onFailure {
                        JdcrBleLog.e("通讯完成回调执行异常", it)
                    }
                }
            }
        }

        fun looper(channel: Channel<JdcrBleActionWrapper>) {
            coroutine.launch {
                for (wrapper in channel) {
                    val action = wrapper.action
                    val actionAddress = action.address
                    try {
                        currentActionMap[actionAddress] = action
                        val gatt = this@JdcrBleCommunicatorImpl.gatts[actionAddress]
                        if (gatt == null) {
                            "gatt为空,无法执行通讯:$actionAddress".let {
                                JdcrBleLog.w(it)
                                currentActionMap.remove(actionAddress)
                                resultComplete(
                                    wrapper,
                                    Result.failure(JdcrBleCommunicationException(it))
                                )
                            }
                            continue
                        }
                        val result: Result<JdcrBleCommunicatorActionResult> = when (action) {
                            is JdcrBleCommunicatorAction.Read -> {
                                val result = withTimeoutOrNull(config.timeoutMills.milliseconds) {
                                    JdcrBleLog.i("执行指令,${action.log}")
                                    read(gatt, action)
                                }
                                result ?: Result.failure(TimeoutException("命令结果超时"))
                            }

                            is JdcrBleCommunicatorAction.EnableNotification -> {
                                val result = withTimeoutOrNull(config.timeoutMills.milliseconds) {
                                    JdcrBleLog.i("执行指令,${action.log}")
                                    enableNotification(gatt, action)
                                }
                                result ?: Result.failure(TimeoutException("命令结果超时"))
                            }

                            is JdcrBleCommunicatorAction.Write -> {
                                val result = withTimeoutOrNull(config.timeoutMills.milliseconds) {
                                    JdcrBleLog.i("执行指令,${action.log}")
                                    write(gatt, action)
                                }
                                result ?: Result.failure(TimeoutException("命令结果超时"))
                            }
                        }
                        currentActionMap.remove(actionAddress)
                        resultComplete(wrapper, result)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        JdcrBleLog.w("通信渠道已关闭,${address}")
                        throw e
                    } catch (e: Exception) {
                        JdcrBleLog.e("执行通信出现异常", e)
                        currentActionMap.remove(actionAddress)
                        resultComplete(
                            wrapper,
                            Result.failure(JdcrBleCommunicationException(e.message ?: ""))
                        )
                    }

                }
            }
        }

        val permission =
            JdcrBlePermissionUtils.checkConnectPermission(context.applicationContext)
        if (!permission) {
            JdcrBleLog.w("没有蓝牙连接权限,无法执行通信操作")
            return
        }
        if (actionChannelMap[address] == null) {
            synchronized(this) {
                if (actionChannelMap[address] == null) {
                    val channel: Channel<JdcrBleActionWrapper> = Channel(
                        capacity = 256,
                        onBufferOverflow = BufferOverflow.SUSPEND
                    )
                    actionChannelMap[address] = channel
                    JdcrBleLog.i("创建通信通道:$address")
                    looper(channel)
                }
            }
        }
    }

    fun getGattAll(): List<BluetoothGatt> {
        return gatts.values.toList()
    }

    fun getGatt(address: String): BluetoothGatt? {
        return gatts[address]
    }

    fun setGatt(address: String, gatt: BluetoothGatt) {
        this.gatts[address] = gatt
    }

    fun removeGatt(address: String) {
        this.gatts.remove(address)
    }

    fun setMaxDataSize(address: String, size: Int) {
        dataMaxSizeMap[address] = size
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun sendAction(
        action: JdcrBleCommunicatorAction,
        inMainThread: Boolean,
        onComplete: ((Result<JdcrBleCommunicatorActionResult>) -> Unit)?
    ) {
        JdcrBleLog.i("收到指令:${action.log}")
        initChannel(action.address)
        val channel = actionChannelMap[action.address]
        if (channel?.isClosedForSend == false) {
            if (channel.trySend(JdcrBleActionWrapper(action, onComplete, inMainThread)).isFailure) {
                onComplete?.invoke(Result.failure(JdcrBleCommunicationException("通信队列已满,或通信渠道已取消")))
            }
        } else {
            onComplete?.invoke(Result.failure(JdcrBleCommunicationException("通信异常,可能已断连")))
        }
    }

    internal fun getCurrentAction(address: String): JdcrBleCommunicatorAction? {
        return currentActionMap[address]
    }

    private suspend fun getActionCancellableCoroutine(
        action: JdcrBleCommunicatorAction,
        triggerRequest: () -> Boolean,
        requestFailMessage: String
    ): Result<JdcrBleCommunicatorActionResult> {
        return suspendCancellableCoroutine { continuation ->
            pendingActions[action.key] = PendingAction(action, continuation)
            continuation.invokeOnCancellation {
                pendingActions.remove(action.key)
            }
            val requestSuccess = try {
                triggerRequest()
            } catch (e: Exception) {
                pendingActions.remove(action.key)
                JdcrBleLog.w(requestFailMessage, e)
                continuation.resume(
                    Result.failure(
                        JdcrBleCommunicationException(
                            "$requestFailMessage,${e.message ?: "未知异常"}"
                        )
                    ),
                    null
                )
                return@suspendCancellableCoroutine
            }
            if (!requestSuccess) {
                pendingActions.remove(action.key)
                JdcrBleLog.w(requestFailMessage)
                continuation.resume(
                    Result.failure(JdcrBleCommunicationException(requestFailMessage)),
                    null
                )
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun read(
        gatt: BluetoothGatt,
        action: JdcrBleCommunicatorAction.Read
    ): Result<JdcrBleCommunicatorActionResult> {
        val character = gatt.getService(action.serviceUUID)?.getCharacteristic(action.characterUUID)
        if (character == null) {
            "特征值为空,读取失败:${action.log}".let {
                JdcrBleLog.w(it)
                return Result.failure(JdcrBleCommunicationException(it))
            }
        } else {
            val failMessage = "请求读取数据操作失败:${action.log}"
            return getActionCancellableCoroutine(
                action = action,
                triggerRequest = { gatt.readCharacteristic(character) },
                requestFailMessage = failMessage
            )
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun writeSingle(
        character: BluetoothGattCharacteristic,
        action: JdcrBleCommunicatorAction.Write,
        gatt: BluetoothGatt,
        packet: ByteArray
    ): Result<JdcrBleCommunicatorActionResult> {
        val writeType = action.writeType

        //        val properties = character.properties
//        when {
//            properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 -> {
//                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
//            }
//
//            properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 -> {
//                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
//            }
//
//            else -> {
//                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
//            }
//        }
        fun requestWrite(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val status = gatt.writeCharacteristic(character, packet, writeType)
                status == BluetoothStatusCodes.SUCCESS
            } else {
                character.value = packet
                character.writeType = writeType
                gatt.writeCharacteristic(character)
            }
        }

        if (action.writeType == WRITE_TYPE_NO_RESPONSE) {
            val success = requestWrite()
            delay(30)
            if (!success) {
                "请求写入数据操作失败:${action.log}".let {
                    JdcrBleLog.w(it)
                    return Result.failure(JdcrBleCommunicationException(it))
                }
            }
            JdcrBleLog.i("写入数据完成:${action.log}")
            return Result.success(
                JdcrBleCommunicatorActionResult.Write(
                    action.address,
                    action.serviceUUID,
                    action.characterUUID,
                    action.tag
                )
            ).apply { JdcrBleLog.i("写入类型不需要响应,直接返回成功") }
        }
        JdcrBleLog.i("写入数据请求已提交:${action.log}")
        return getActionCancellableCoroutine(
            action = action,
            triggerRequest = { requestWrite() },
            requestFailMessage = "请求写入数据操作失败:${action.log}"
        )
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun write(
        gatt: BluetoothGatt,
        action: JdcrBleCommunicatorAction.Write
    ): Result<JdcrBleCommunicatorActionResult> {
        val character = gatt.getService(action.serviceUUID)?.getCharacteristic(action.characterUUID)
        val packet = action.writeData
        if (character != null) {
            val dataMaxSize = dataMaxSizeMap[action.address] ?: (MTU_DEFAULT_SIZE - MTU_PLACEHOLDER)
            if (packet.size > dataMaxSize) {
                var finalResult: Result<JdcrBleCommunicatorActionResult>? = null
                packet.toList()
                    .chunked(dataMaxSize)
                    .map { it.toByteArray() }.forEachIndexed { index, bytes ->
                        JdcrBleLog.i("分片写入,$index")
                        val result = writeSingle(character, action, gatt, bytes)
                        finalResult = result
                        if (!result.isSuccess) {
                            return result
                        }
                    }
                return finalResult ?: Result.failure(NullPointerException("分片写入没有结果"))
            } else {
                return writeSingle(character, action, gatt, packet)
            }
        } else {
            "特征值为空,写入失败:${action.log}".let {
                JdcrBleLog.w(it)
                return Result.failure(JdcrBleCommunicationException(it))
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun enableNotification(
        gatt: BluetoothGatt,
        action: JdcrBleCommunicatorAction.EnableNotification
    ): Result<JdcrBleCommunicatorActionResult> {
        val character = gatt.getService(action.serviceUUID)?.getCharacteristic(action.characterUUID)
        if (character != null) {
            JdcrBleLog.i("设置特征值:${action.log},是否开启:${action.enable}")
            val setResult = gatt.setCharacteristicNotification(character, action.enable)
            if (!setResult) {
                "设置通知特征失败:${action.log}".let {
                    JdcrBleLog.w(it)
                    return Result.failure(JdcrBleCommunicationException(it))
                }
            }
            val value = if (action.enable) {
                if (action.isIndicationValue) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            val descriptor = character.getDescriptor(action.descriptorUUID)
            if (descriptor != null) {
                return getActionCancellableCoroutine(
                    action = action,
                    triggerRequest = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val result = gatt.writeDescriptor(descriptor, value)
                            result == 0
                        } else {
                            descriptor.value = value
                            gatt.writeDescriptor(descriptor)
                        }
                    },
                    requestFailMessage = "通知描述符写入指令失败:${action.log}"
                )
            } else {
                "描述符为空,通知开关设置失败:${action.log}".let {
                    JdcrBleLog.w(it)
                    return Result.failure(JdcrBleCommunicationException(it))
                }
            }
        } else {
            "特征值为空,通知开关设置失败:${action.log}".let {
                JdcrBleLog.w(it)
                return Result.failure(JdcrBleCommunicationException(it))
            }
        }
    }

    internal fun onNotification(data: NotificationData) {
        notificationListener?.let { listener ->
            runCatching { listener(data.copy(value = data.value?.copyOf())) }
                .onFailure { JdcrBleLog.w("Notification listener failed", it) }
        }
        val notifyData =
            notifyThrottleMap["${data.address}_${data.serviceUuid}_${data.characterUuid}"]
        val throttle = notifyData?.throttle
        if (throttle != null) {
            val lastUpdate = notifyData.lastUpdate
            if (lastUpdate == null) {
                notifyData?.lastUpdate = System.currentTimeMillis()
                notification.tryEmit(data)
            } else {
                if (System.currentTimeMillis() - lastUpdate >= throttle) {
                    notifyData?.lastUpdate = System.currentTimeMillis()
                    notification.tryEmit(data)
                }
            }
        } else {
            notifyData?.lastUpdate = System.currentTimeMillis()
            notification.tryEmit(data)
        }
    }

    @androidx.annotation.RequiresPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
    internal suspend fun stopAllNotify(address: String) {
        val gatt = gatts[address] ?: return
        gatt.services?.forEach { service ->
            service.characteristics.filter { ch ->
                val props = ch.properties
                (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                        (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            }
                .forEach {
                    sendAction(
                        JdcrBleCommunicatorAction.EnableNotification(
                            gatt.device.address,
                            service.uuid,
                            it.uuid,
                            false
                        ), false, null
                    )
                }
        }

    }

    override fun getNotificationDataFlow(): SharedFlow<NotificationData> {
        return notification
    }

    internal fun onActionResult(
        success: Boolean,
        key: String,
        actionResult: JdcrBleCommunicatorActionResult
    ) {
        pendingActions.remove(key)?.apply {
            if (success) {
                JdcrBleLog.i("通信结果成功,${actionResult.log},$key")
                if (action is JdcrBleCommunicatorAction.EnableNotification && actionResult is JdcrBleCommunicatorActionResult.Notification) {
                    val notifyKey =
                        "${action.address}_${action.serviceUUID}_${action.characterUUID}"
                    if (actionResult.isEnable) {
                        notifyThrottleMap[notifyKey] = action
                    } else {
                        JdcrBleLog.w("关闭通知成功,${action.log}")
                        notifyThrottleMap.remove(notifyKey)
                    }
                }
                continuation.resume(Result.success(actionResult), null)
            } else {
                "蓝牙服务回调返回失败:${actionResult.log},$key".let {
                    JdcrBleLog.w(it)
                    continuation.resume(Result.failure(JdcrBleCommunicationException(it)), null)
                }
            }
        } ?: JdcrBleLog.w("收到过期或未匹配指令回调:$key")
    }

    fun deviceDisconnected(address: String) {
        actionChannelMap[address]?.close()
        actionChannelMap.remove(address)
        currentActionMap.remove(address)
        dataMaxSizeMap.remove(address)
        notifyThrottleMap.entries.removeAll { it.key.startsWith(address, true) }
        pendingActions.iterator().apply {
            while (hasNext()) {
                val action = next()
                if (action.key.contains(address, true)) {
                    action.value.continuation.cancel()
                    remove()
                }
            }
        }
    }

    override fun release() {
        notificationListener = null
        JdcrBleLog.w("通信资源释放")
        gatts.clear()
        currentActionMap.clear()
        dataMaxSizeMap.clear()
        actionChannelMap.iterator().apply {
            while (hasNext()) {
                next().value.close()
                remove()
            }
        }
        pendingActions.iterator().apply {
            while (hasNext()) {
                next().value.continuation.cancel()
                remove()
            }
        }
        notifyThrottleMap.clear()
    }

}
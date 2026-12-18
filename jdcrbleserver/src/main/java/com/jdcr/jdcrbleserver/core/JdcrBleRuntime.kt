package com.jdcr.jdcrbleserver.core

import android.os.Handler
import android.os.Looper
import com.jdcr.jdcrble.exception.JdcrBleAvailableException
import com.jdcr.jdcrble.exception.JdcrBleCommunicationException
import com.jdcr.jdcrble.exception.JdcrBleConnectException
import com.jdcr.jdcrble.util.JdcrBleLog
import com.jdcr.jdcrbleserver.config.JdcrBleTransferConfig
import com.jdcr.jdcrbleserver.core.communicator.JdcrBleInbox
import com.jdcr.jdcrbleserver.data.JdcrBluetoothError
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.TimeoutException
import kotlin.coroutines.EmptyCoroutineContext

internal class JdcrBleRuntime(config: JdcrBleTransferConfig) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
        report(null, e)
    })
    val inbox = JdcrBleInbox(config.receiveQueueCapacity)
    private val errors = MutableSharedFlow<JdcrBluetoothError>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val errorFlow = errors.asSharedFlow()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun report(address: String?, cause: Throwable) {
        val message = "BLE 通信异常 ${(cause as? JdcrBleDataException)?.reason ?: cause::class.simpleName}"
        when {
            cause is JdcrBleDataException && cause.reason == Reason.CLOSED -> Unit
            cause is JdcrBleDataException || cause is JdcrBleAvailableException ||
                cause is JdcrBleCommunicationException || cause is JdcrBleConnectException ||
                cause is TimeoutException || cause is SecurityException || cause is IllegalArgumentException -> JdcrBleLog.w(message)
            else -> JdcrBleLog.e(message, null)
        }
        errors.tryEmit(JdcrBluetoothError(address, cause))
    }

    fun complete(onMainThread: Boolean, callback: ((Result<Unit>) -> Unit)?, result: Result<Unit>) {
        if (callback == null) return
        dispatch(onMainThread) { callback(result) }
    }

    fun dispatch(onMainThread: Boolean, block: () -> Unit) {
        val task = Runnable { runCatching(block).onFailure { JdcrBleLog.e("BLE 完成回调执行异常", it) } }
        if (onMainThread) mainHandler.post(task) else Dispatchers.Default.dispatch(EmptyCoroutineContext, task)
    }

    fun close() {
        inbox.close()
        scope.cancel()
    }
}

package com.jdcr.jdcrbleserver.core.communicator

import com.jdcr.jdcrbleserver.config.JdcrBleTransferConfig
import com.jdcr.jdcrbleserver.core.protocol.JdcrBlePacketCodec
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile

class JdcrBleSendQueue(
    scope: CoroutineScope,
    private val config: JdcrBleTransferConfig,
    private val packetSize: () -> Int,
    private val sendPacket: suspend (ByteArray) -> Unit,
    private val onFailure: (Throwable) -> Unit
) {
    private class Pending(val data: ByteArray, val callback: (Result<Unit>) -> Unit) {
        private val completed = atomic(false)
        fun complete(result: Result<Unit>) {
            if (!completed.compareAndSet(false, true)) return
            // 已交付的结果不会因业务回调异常变成传输失败，关闭时也要继续通知其余消息。
            try {
                callback(result)
            } catch (error: Exception) {
                println("JdcrBleSendQueue 回调失败 ${error::class.simpleName}")
            }
        }
    }

    private val lock = SynchronizedObject()
    private var sequence = 0
    @Volatile private var closed: Throwable? = null
    private var current: Pending? = null
    private val channel = Channel<Pending>(config.sendQueueCapacity, onUndeliveredElement = {
        it.complete(Result.failure(closed ?: JdcrBleDataException(Reason.CLOSED, "发送队列已关闭")))
    })
    private val worker = scope.launch {
        for (pending in channel) {
            val failure = synchronized(lock) {
                closed.also { if (it == null) current = pending }
            }
            if (failure != null) {
                pending.complete(Result.failure(failure))
                continue
            }
            try {
                for (packet in JdcrBlePacketCodec.encode(pending.data, sequence++, packetSize())) {
                    withTimeout(config.packetTimeoutMs) { sendPacket(packet) }
                }
                pending.complete(Result.success(Unit))
            } catch (e: Exception) {
                val error = when (e) {
                    is TimeoutCancellationException -> JdcrBleDataException(Reason.TIMEOUT, "分片发送超时", e)
                    is CancellationException -> closed ?: JdcrBleDataException(Reason.CLOSED, "发送已取消", e)
                    else -> e
                }
                pending.complete(Result.failure(error))
                if (e !is CancellationException || e is TimeoutCancellationException) {
                    close(error)
                    onFailure(error)
                }
                if (e is CancellationException) throw e
            } finally {
                synchronized(lock) { if (current === pending) current = null }
            }
        }
    }

    init {
        worker.invokeOnCompletion { cause ->
            if (cause != null && closed == null) close(cause)
        }
    }

    fun send(data: ByteArray, callback: (Result<Unit>) -> Unit) {
        val failure = synchronized(lock) {
            when {
                closed != null -> closed
                data.size > config.maxDataBytes -> JdcrBleDataException(Reason.DATA_TOO_LARGE, "发送数据超过限制,字节数:${data.size},上限:${config.maxDataBytes}")
                channel.trySend(Pending(data.copyOf(), callback)).isFailure -> JdcrBleDataException(Reason.QUEUE_FULL, "发送队列已满")
                else -> null
            }
        }
        if (failure != null) callback(Result.failure(failure))
    }

    fun close(cause: Throwable = JdcrBleDataException(Reason.CLOSED, "连接已关闭")) {
        val pending = synchronized(lock) {
            if (closed != null) return
            closed = cause
            current
        }
        pending?.complete(Result.failure(cause))
        channel.cancel()
        worker.cancel()
    }
}

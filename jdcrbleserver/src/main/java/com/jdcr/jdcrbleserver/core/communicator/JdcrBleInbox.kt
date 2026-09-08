package com.jdcr.jdcrbleserver.core.communicator

import com.jdcr.jdcrbleserver.data.JdcrBluetoothData
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason.QUEUE_FULL
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

internal class JdcrBleInbox(capacity: Int) {
    private val channel = Channel<JdcrBluetoothData>(capacity)
    val flow = channel.receiveAsFlow()

    fun offer(address: String, value: ByteArray) {
        if (channel.trySend(JdcrBluetoothData(address, value)).isFailure) {
            throw JdcrBleDataException(QUEUE_FULL, "接收队列已满或已关闭")
        }
    }

    fun close() = channel.cancel()
}

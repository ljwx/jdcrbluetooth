package com.jdcr.jdcrbleserver.core

import com.jdcr.jdcrbleserver.data.JdcrBluetoothData
import com.jdcr.jdcrbleserver.data.JdcrBluetoothError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow

interface JdcrBluetoothCommunicator {
    fun send(
        address: String,
        data: ByteArray,
        onMainThread: Boolean = false,
        onComplete: ((Result<Unit>) -> Unit)? = null
    )

    /** 单消费者队列；完整数据在缓冲区内等待消费。 */
    fun getReceiveDataFlow(): Flow<JdcrBluetoothData>

    fun getErrorFlow(): SharedFlow<JdcrBluetoothError>

    fun release()
}

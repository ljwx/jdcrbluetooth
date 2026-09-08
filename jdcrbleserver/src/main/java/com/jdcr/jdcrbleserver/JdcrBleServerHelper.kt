package com.jdcr.jdcrbleserver

import android.content.Context
import com.jdcr.jdcrbleserver.config.JdcrBleServerConfig
import com.jdcr.jdcrbleserver.core.JdcrBluetoothCommunicator
import com.jdcr.jdcrbleserver.core.server.JdcrBleGattServer

class JdcrBleServerHelper(context: Context, config: JdcrBleServerConfig = JdcrBleServerConfig()) : JdcrBluetoothCommunicator {
    private val server = JdcrBleGattServer(context, config)

    fun start(): Result<Unit> = server.start()
    fun stop() = server.stop()
    fun getStateFlow() = server.getStateFlow()
    fun getClientsFlow() = server.getClientsFlow()
    fun getMissingPermissions() = server.getMissingPermissions()
    fun disconnect(address: String) { server.disconnect(address) }

    override fun send(address: String, data: ByteArray, onMainThread: Boolean, onComplete: ((Result<Unit>) -> Unit)?) =
        server.send(address, data, onMainThread, onComplete)

    fun broadcast(data: ByteArray, onMainThread: Boolean = false, onComplete: ((Map<String, Result<Unit>>) -> Unit)? = null) =
        server.broadcast(data, onMainThread, onComplete)

    override fun getReceiveDataFlow() = server.getReceiveDataFlow()
    override fun getErrorFlow() = server.getErrorFlow()
    override fun release() = server.release()
}

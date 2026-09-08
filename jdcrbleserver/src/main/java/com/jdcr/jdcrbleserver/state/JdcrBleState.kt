package com.jdcr.jdcrbleserver.state

sealed class JdcrBleServerState {
    object Stopped : JdcrBleServerState()
    object Starting : JdcrBleServerState()
    object Running : JdcrBleServerState()
    data class Failed(val cause: Throwable) : JdcrBleServerState()
    object Released : JdcrBleServerState()
}

sealed class JdcrBleClientState {
    data class Disconnected(val cause: Throwable? = null) : JdcrBleClientState()
    data class Connecting(val address: String) : JdcrBleClientState()
    data class Configuring(val address: String) : JdcrBleClientState()
    data class Ready(val address: String, val mtu: Int) : JdcrBleClientState()
    object Released : JdcrBleClientState()
}

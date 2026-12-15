package com.jdcr.jdcrbleserver.config

data class JdcrBleTransferConfig(
    val maxDataBytes: Int = 1024 * 1024,
    val sendQueueCapacity: Int = 8,
    val receiveQueueCapacity: Int = 8,
    val packetTimeoutMs: Long = 7000,
    val receiveTimeoutMs: Long = 15000
) {
    init {
        require(maxDataBytes > 0)
        require(sendQueueCapacity > 0 && receiveQueueCapacity > 0)
        require(packetTimeoutMs > 0 && receiveTimeoutMs > 0)
    }
}


/** 旧设备已使用的服务和特征，两个角色与两个平台共用。 */
object JdcrBleUuids {
    const val SERVICE = "8f4f7d1e-4f6d-4a51-9b70-6e6eabf5a001"
    const val WRITE = "8f4f7d1e-4f6d-4a51-9b70-6e6eabf5a002"
    const val INDICATE = "8f4f7d1e-4f6d-4a51-9b70-6e6eabf5a003"
}

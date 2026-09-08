package com.jdcr.jdcrbleserver.config

import android.bluetooth.le.AdvertiseSettings
import com.jdcr.jdcrble.config.JdcrBleConfig
import com.jdcr.jdcrble.config.JdcrLocationConfig
import java.util.UUID

data class JdcrBleProfile(
    val serviceUuid: UUID = UUID.fromString("8f4f7d1e-4f6d-4a51-9b70-6e6eabf5a001"),
    val writeUuid: UUID = UUID.fromString("8f4f7d1e-4f6d-4a51-9b70-6e6eabf5a002"),
    val indicateUuid: UUID = UUID.fromString("8f4f7d1e-4f6d-4a51-9b70-6e6eabf5a003")
) {
    init {
        require(setOf(serviceUuid, writeUuid, indicateUuid).size == 3) { "服务和特征值的 UUID 不能重复" }
    }

    companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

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

data class JdcrBleAdvertiseConfig(
    val mode: Int = AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY,
    val txPowerLevel: Int = AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM,
    val includeDeviceName: Boolean = false
)

data class JdcrBleServerConfig(
    val profile: JdcrBleProfile = JdcrBleProfile(),
    val transfer: JdcrBleTransferConfig = JdcrBleTransferConfig(),
    val advertise: JdcrBleAdvertiseConfig = JdcrBleAdvertiseConfig(),
    val maxClients: Int = 3,
    val startTimeoutMs: Long = 10000
) {
    init {
        require(maxClients > 0 && startTimeoutMs > 0)
    }
}

data class JdcrBleClientConfig(
    val profile: JdcrBleProfile = JdcrBleProfile(),
    val transfer: JdcrBleTransferConfig = JdcrBleTransferConfig(),
    val mtu: Int = 517,
    val readyTimeoutMs: Long = 15000,
    val ble: JdcrBleConfig = JdcrBleConfig(
        maxConnectDevice = 1,
        location = JdcrLocationConfig(forceLocationFeature = false)
    )
) {
    init {
        require(mtu in 23..517 && readyTimeoutMs > 0)
    }
}

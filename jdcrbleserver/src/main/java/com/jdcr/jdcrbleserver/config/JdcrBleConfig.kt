package com.jdcr.jdcrbleserver.config

import android.bluetooth.le.AdvertiseSettings
import com.jdcr.jdcrble.config.JdcrBleConfig
import com.jdcr.jdcrble.config.JdcrLocationConfig
import java.util.UUID

data class JdcrBleProfile(
    val serviceUuid: UUID = UUID.fromString(JdcrBleUuids.SERVICE),
    val writeUuid: UUID = UUID.fromString(JdcrBleUuids.WRITE),
    val indicateUuid: UUID = UUID.fromString(JdcrBleUuids.INDICATE)
) {
    init {
        require(setOf(serviceUuid, writeUuid, indicateUuid).size == 3) { "服务和特征值的 UUID 不能重复" }
    }

    companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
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
        location = JdcrLocationConfig()
    )
) {
    init {
        require(mtu in 23..517 && readyTimeoutMs > 0)
    }
}

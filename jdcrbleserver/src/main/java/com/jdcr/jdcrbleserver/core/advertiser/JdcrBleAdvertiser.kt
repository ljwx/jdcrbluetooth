package com.jdcr.jdcrbleserver.core.advertiser

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.ParcelUuid
import com.jdcr.jdcrbleserver.config.JdcrBleAdvertiseConfig
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason.UNAVAILABLE
import java.util.UUID

@SuppressLint("MissingPermission")
internal class JdcrBleAdvertiser(adapter: BluetoothAdapter) {
    private val advertiser = adapter.bluetoothLeAdvertiser
        ?: throw JdcrBleDataException(UNAVAILABLE, "BLE 广播不可用")
    private var callback: AdvertiseCallback? = null

    fun start(uuid: UUID, config: JdcrBleAdvertiseConfig, onResult: (Result<Unit>) -> Unit) {
        val listener = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = onResult(Result.success(Unit))
            override fun onStartFailure(errorCode: Int) = onResult(Result.failure(
                JdcrBleDataException(UNAVAILABLE, "BLE 广播启动失败,错误码:$errorCode")
            ))
        }
        callback = listener
        val settings = AdvertiseSettings.Builder().setConnectable(true).setTimeout(0)
            .setAdvertiseMode(config.mode).setTxPowerLevel(config.txPowerLevel).build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(uuid)).build()
        val response = AdvertiseData.Builder().setIncludeDeviceName(config.includeDeviceName).build()
        advertiser.startAdvertising(settings, data, response, listener)
    }

    fun stop() {
        callback?.let { advertiser.stopAdvertising(it) }
        callback = null
    }
}

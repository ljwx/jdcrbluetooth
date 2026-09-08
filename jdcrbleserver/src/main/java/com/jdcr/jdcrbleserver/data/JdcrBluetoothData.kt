package com.jdcr.jdcrbleserver.data

data class JdcrBluetoothData(val address: String, val value: ByteArray)

data class JdcrBluetoothError(val address: String?, val cause: Throwable)

data class JdcrBlePeerInfo(val address: String, val mtu: Int, val ready: Boolean)

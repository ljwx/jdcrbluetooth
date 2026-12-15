package com.jdcr.jdcrbleserver.exception

class JdcrBleDataException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    enum class Reason {
        UNAVAILABLE, PERMISSION, NOT_READY, CLOSED, QUEUE_FULL, DATA_TOO_LARGE,
        PROTOCOL, TIMEOUT, GATT
    }
}

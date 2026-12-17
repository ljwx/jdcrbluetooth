package com.jdcr.jdcrble

import kotlinx.coroutines.CancellationException

/** 业务回调出错不改变传输状态，也不再调用 failure。 */
internal inline fun notifyBleCallback(name: String, callback: () -> Unit) {
    try {
        callback()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        println("JdcrBle $name 回调失败 ${error::class.simpleName}")
    }
}

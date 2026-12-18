package com.jdcr.jdcrble.core.connector

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 每个阶段各持有一组倒计时。只有仍占用该地址的任务可以报告超时。 */
internal class ConnectionTimeouts(private val scope: CoroutineScope, private val timeoutMs: Long) {
    private val pending = ConcurrentHashMap<String, Job>()

    fun schedule(address: String, onTimeout: () -> Unit) {
        val timer = scope.launch(start = CoroutineStart.LAZY) {
            delay(timeoutMs)
            if (pending.remove(address, coroutineContext[Job])) onTimeout()
        }
        pending.put(address, timer)?.cancel()
        timer.invokeOnCompletion { pending.remove(address, timer) }
        timer.start()
    }

    fun cancel(address: String) {
        pending.remove(address)?.cancel()
    }
}

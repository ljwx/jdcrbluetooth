package com.jdcr.jdcrble.core.connector

import com.jdcr.jdcrble.state.JdcrBleConnectState
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 按地址接纳并持有状态。平台连接、回调和断开操作均在锁外执行。 */
internal class ConnectionRegistry(private val limit: Int) {
    private val states = ConcurrentHashMap<String, MutableStateFlow<JdcrBleConnectState>>()

    class Slot(val state: StateFlow<JdcrBleConnectState>, val created: Boolean)

    @Synchronized
    fun reserve(address: String): Slot? {
        states[address]?.let { return Slot(it, created = false) }
        if (states.values.count { it.value.occupiesSlot } >= limit) return null
        val state = MutableStateFlow<JdcrBleConnectState>(JdcrBleConnectState.Connecting(address))
        states[address] = state
        return Slot(state, created = true)
    }

    private val JdcrBleConnectState.occupiesSlot get() = stateStep > JdcrBleConnectState.INITIAL_STATUS

    fun owner(address: String): StateFlow<JdcrBleConnectState>? = states[address]

    // 同地址重连后，旧会话不能再更新状态或释放资源。
    inline fun ifCurrent(address: String, expected: StateFlow<JdcrBleConnectState>, block: () -> Unit): Boolean =
        synchronized(expected) {
            if (owner(address) !== expected) return false
            block()
            true
        }

    fun snapshot(): Map<String, StateFlow<JdcrBleConnectState>> = states.toMap()
    fun state(address: String) = states[address]?.value
    fun isActive(address: String) = state(address)?.occupiesSlot == true

    fun update(address: String, value: JdcrBleConnectState) {
        states[address]?.value = value
    }

    fun remove(address: String, expected: StateFlow<JdcrBleConnectState>? = null) {
        if (expected == null) states.remove(address) else states.remove(address, expected)
    }
}

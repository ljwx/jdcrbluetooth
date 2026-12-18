package com.jdcr.jdcrble.core.connector

import com.jdcr.jdcrble.state.JdcrBleConnectState
import org.junit.Assert.*
import org.junit.Test

class ConnectionRegistryTest {
    @Test fun lateDisconnectCannotTouchReplacementOrItsTimers() {
        val registry = ConnectionRegistry(1)
        val first = requireNotNull(registry.reserve("a")).state
        registry.remove("a", first)
        val next = requireNotNull(registry.reserve("a")).state
        assertFalse(registry.ifCurrent("a", first) { error("旧连接不应进入清理") })
        assertTrue(registry.ifCurrent("a", next) {
            registry.update("a", JdcrBleConnectState.Ready("a", 80))
        })
        assertTrue(next.value is JdcrBleConnectState.Ready)
    }

    @Test fun sameDeviceReusesItsFlowBeforeCheckingCapacity() {
        val connections = ConnectionRegistry(1)
        val first = requireNotNull(connections.reserve("a"))
        val duplicate = requireNotNull(connections.reserve("a"))
        assertTrue(first.created)
        assertFalse(duplicate.created)
        assertSame(first.state, duplicate.state)
        assertNull(connections.reserve("b"))
        connections.update("a", JdcrBleConnectState.Disconnecting("a"))
        assertFalse(connections.isActive("a"))
        assertNotNull(connections.reserve("b"))
    }

    @Test fun previousFailureCannotRemoveReplacementState() {
        val connections = ConnectionRegistry(1)
        val old = requireNotNull(connections.reserve("a"))
        connections.remove("a")
        val next = requireNotNull(connections.reserve("a"))
        connections.remove("a", old.state)
        assertSame(next.state.value, connections.state("a"))
    }
}

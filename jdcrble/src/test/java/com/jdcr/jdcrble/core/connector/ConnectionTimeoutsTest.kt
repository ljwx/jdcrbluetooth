package com.jdcr.jdcrble.core.connector

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionTimeoutsTest {
    @Test fun replacingAndCancellingOnlyAffectTheMatchingAddressAndPhase() = runTest {
        val connect = ConnectionTimeouts(this, 100)
        val disconnect = ConnectionTimeouts(this, 200)
        val events = mutableListOf<String>()
        connect.schedule("a") { events.add("old") }
        connect.schedule("b") { events.add("cancelled") }
        disconnect.schedule("a") { events.add("close") }
        kotlinx.coroutines.delay(50)
        connect.schedule("a") { events.add("new") }
        connect.cancel("b")
        kotlinx.coroutines.delay(51)
        assertEquals(emptyList<String>(), events)
        kotlinx.coroutines.delay(100)
        assertEquals(listOf("new", "close"), events)
    }
}

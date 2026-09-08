package com.jdcr.jdcrbleserver.core.communicator

import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class JdcrBleInboxTest {
    @Test fun retainsDataWithoutACollector() = runBlocking {
        val inbox = JdcrBleInbox(2)
        inbox.offer("first", byteArrayOf(1))
        inbox.offer("second", byteArrayOf(2))
        assertEquals("first", withTimeout(1000) { inbox.flow.first() }.address)
        assertEquals("second", withTimeout(1000) { inbox.flow.first() }.address)
        inbox.close()
    }

    @Test fun reportsFullQueueAndKeepsExistingData() = runBlocking {
        val inbox = JdcrBleInbox(1)
        inbox.offer("first", byteArrayOf(1))
        val error = assertThrows(JdcrBleDataException::class.java) { inbox.offer("second", byteArrayOf(2)) }
        assertEquals(JdcrBleDataException.Reason.QUEUE_FULL, error.reason)
        assertEquals("first", withTimeout(1000) { inbox.flow.first() }.address)
        inbox.close()
    }

    @Test fun rejectsDataAfterRelease() {
        val inbox = JdcrBleInbox(1)
        inbox.close()
        assertThrows(JdcrBleDataException::class.java) { inbox.offer("peer", byteArrayOf(1)) }
    }
}

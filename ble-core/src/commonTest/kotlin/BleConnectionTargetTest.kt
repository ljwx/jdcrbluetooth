import com.jdcr.jdcrble.connectionTarget
import kotlin.test.*

class BleConnectionTargetTest {
    @Test fun staleIdCannotStartConnectionAfterRescan() {
        val previous = Any()
        val current = Any()
        val peers = mutableMapOf("old" to previous)
        val errors = mutableListOf<String>()
        peers.clear()
        peers["new"] = current
        assertNull(connectionTarget(true, peers, "old", errors::add))
        assertSame(current, connectionTarget(true, peers, "new", errors::add))
        assertEquals(1, errors.size)
    }

    @Test fun busyClientRejectsEvenAKnownDevice() {
        val peers = mapOf("known" to Any())
        val errors = mutableListOf<String>()
        assertNull(connectionTarget(false, peers, "known", errors::add))
        assertEquals(1, errors.size)
        assertSame(peers["known"], connectionTarget(true, peers, "known", errors::add))
        assertEquals(1, errors.size)
    }
}

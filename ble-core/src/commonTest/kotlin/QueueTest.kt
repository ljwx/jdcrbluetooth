import com.jdcr.jdcrbleserver.config.JdcrBleTransferConfig
import com.jdcr.jdcrbleserver.core.communicator.JdcrBleSendQueue
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class QueueTest {
    @Test fun timeoutEndsActiveAndWaiting() = runTest {
        val results = mutableListOf<Result<Unit>>()
        val failure = CompletableDeferred<Throwable>()
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(packetTimeoutMs = 50),
            { 20 }, { awaitCancellation() }, { failure.complete(it) })
        repeat(2) { queue.send(byteArrayOf(1)) { results.add(it) } }
        val cause = failure.await()
        assertEquals(JdcrBleDataException.Reason.TIMEOUT, (cause as JdcrBleDataException).reason)
        assertEquals(2, results.size)
        assertTrue(results.all { it.exceptionOrNull() === cause })
        queue.close()
    }

    @Test fun parentCancellationRejectsNewWork() = runTest {
        val parent = Job()
        val done = CompletableDeferred<Result<Unit>>()
        val queue = JdcrBleSendQueue(this + parent, JdcrBleTransferConfig(), { 20 }, {}, {})
        parent.cancelAndJoin()
        queue.send(byteArrayOf(1)) { done.complete(it) }
        assertTrue(done.await().isFailure)
    }
}

import com.jdcr.jdcrbleserver.config.JdcrBleTransferConfig
import com.jdcr.jdcrbleserver.core.communicator.JdcrBleSendQueue
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class QueueTest {
    @Test fun failedCallbackDoesNotDisconnectOrRejectNextMessage() = runTest {
        val failures = mutableListOf<Throwable>()
        val results = mutableListOf<Result<Unit>>()
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(), { 20 }, {}, { failures += it })
        queue.send(byteArrayOf(1)) { results += it; error("callback failed") }
        queue.send(byteArrayOf(2)) { results += it }
        testScheduler.runCurrent()
        queue.close()
        assertEquals(2, results.size)
        assertTrue(results.all { it.isSuccess })
        assertTrue(failures.isEmpty())
    }

    @Test fun failedCloseCallbacksDoNotPreventRemainingDeliveries() = runTest {
        val results = mutableListOf<Result<Unit>>()
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(), { 20 }, { awaitCancellation() }, {})
        queue.send(byteArrayOf(1)) { results += it; error("active callback failed") }
        testScheduler.runCurrent()
        queue.send(byteArrayOf(2)) { results += it; error("queued callback failed") }
        queue.send(byteArrayOf(3)) { results += it }
        queue.close()
        queue.close()
        testScheduler.runCurrent()
        assertEquals(3, results.size)
        assertTrue(results.all { it.isFailure })
    }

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

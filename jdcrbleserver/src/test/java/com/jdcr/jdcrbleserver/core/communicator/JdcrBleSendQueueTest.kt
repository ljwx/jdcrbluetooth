package com.jdcr.jdcrbleserver.core.communicator

import com.jdcr.jdcrbleserver.config.JdcrBleTransferConfig
import com.jdcr.jdcrbleserver.core.protocol.JdcrBlePacketAssembler
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class JdcrBleSendQueueTest {
    @Test fun serializesMessagesAndSnapshotsCallerBytes() = runBlocking {
        val received = mutableListOf<ByteArray>()
        val assembler = JdcrBlePacketAssembler(100, 1000)
        val gate = CompletableDeferred<Unit>()
        val done = Channel<Result<Unit>>(2)
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(), { 20 }, {
            gate.await()
            assembler.accept(it, 0)?.let { data -> received.add(data) }
        }, { throw AssertionError(it) })
        val first = ByteArray(13) { 1 }
        queue.send(first) { done.trySend(it) }
        queue.send(byteArrayOf(2, 3)) { done.trySend(it) }
        first.fill(9)
        gate.complete(Unit)
        withTimeout(1000) { repeat(2) { done.receive().getOrThrow() } }
        assertArrayEquals(ByteArray(13) { 1 }, received[0])
        assertArrayEquals(byteArrayOf(2, 3), received[1])
        queue.close()
    }

    @Test fun fullQueueRejectsOnlyNewSend() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val done = Channel<Result<Unit>>(3)
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(sendQueueCapacity = 1), { 20 }, {
            entered.complete(Unit)
            gate.await()
        }, { throw AssertionError(it) })
        queue.send(byteArrayOf(1)) { done.trySend(it) }
        withTimeout(1000) { entered.await() }
        queue.send(byteArrayOf(2)) { done.trySend(it) }
        queue.send(byteArrayOf(3)) { done.trySend(it) }
        assertEquals(JdcrBleDataException.Reason.QUEUE_FULL, (done.receive().exceptionOrNull() as JdcrBleDataException).reason)
        gate.complete(Unit)
        withTimeout(1000) { repeat(2) { done.receive().getOrThrow() } }
        queue.close()
    }

    @Test fun closeCompletesActiveAndQueuedSendsExactlyOnce() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(), { 20 }, {
            entered.complete(Unit)
            withContext(NonCancellable) { gate.await() }
        }, { throw AssertionError(it) })
        queue.send(byteArrayOf(1)) { assertTrue(it.isFailure); calls.incrementAndGet() }
        withTimeout(1000) { entered.await() }
        queue.send(byteArrayOf(2)) { assertTrue(it.isFailure); calls.incrementAndGet() }
        queue.close()
        queue.close()
        assertEquals(2, calls.get())
        gate.complete(Unit)
        withTimeout(1000) { coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        assertEquals(2, calls.get())
    }

    @Test fun sendFailureFailsRemainingMessagesAndClosesQueue() = runBlocking {
        val failed = CompletableDeferred<Throwable>()
        val done = Channel<Result<Unit>>(3)
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(), { 20 }, {
            throw IllegalStateException("transport failed")
        }, { failed.complete(it) })
        repeat(2) { queue.send(byteArrayOf(1)) { done.trySend(it) } }
        withTimeout(1000) { failed.await() }
        queue.send(byteArrayOf(3)) { done.trySend(it) }
        withTimeout(1000) { repeat(3) { assertEquals("transport failed", done.receive().exceptionOrNull()?.message) } }
        queue.close()
    }

    @Test fun packetTimeoutFailsSend() = runBlocking {
        val failed = CompletableDeferred<Throwable>()
        val result = CompletableDeferred<Result<Unit>>()
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(packetTimeoutMs = 30), { 20 }, {
            CompletableDeferred<Unit>().await()
        }, { failed.complete(it) })
        queue.send(byteArrayOf(1)) { result.complete(it) }
        withTimeout(1000) {
            assertEquals(JdcrBleDataException.Reason.TIMEOUT, (result.await().exceptionOrNull() as JdcrBleDataException).reason)
            failed.await()
        }
        queue.close()
    }

    @Test fun validatesSizeAndRejectsSendsAfterClose() = runBlocking {
        val calls = Channel<Result<Unit>>(2)
        val queue = JdcrBleSendQueue(this, JdcrBleTransferConfig(maxDataBytes = 1), { 20 }, {
            throw AssertionError("No packet should be sent")
        }, { throw AssertionError(it) })
        queue.send(ByteArray(2)) { calls.trySend(it) }
        assertEquals(JdcrBleDataException.Reason.DATA_TOO_LARGE, (calls.receive().exceptionOrNull() as JdcrBleDataException).reason)
        queue.close()
        queue.send(byteArrayOf(1)) { calls.trySend(it) }
        assertEquals(JdcrBleDataException.Reason.CLOSED, (calls.receive().exceptionOrNull() as JdcrBleDataException).reason)
    }
}

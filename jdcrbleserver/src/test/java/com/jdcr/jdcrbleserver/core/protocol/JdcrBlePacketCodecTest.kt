package com.jdcr.jdcrbleserver.core.protocol

import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class JdcrBlePacketCodecTest {
    @Test fun roundTripsAtPacketBoundaries() {
        for (packetSize in listOf(20, 64, 244, 512)) {
            val capacity = packetSize - JdcrBlePacketCodec.HEADER_SIZE
            for (size in listOf(0, 1, capacity, capacity + 1, capacity * 3)) {
                val data = ByteArray(size) { (it * 73).toByte() }
                val assembler = JdcrBlePacketAssembler(4096, 1000)
                val results = JdcrBlePacketCodec.encode(data, -123, packetSize).mapNotNull {
                    assertTrue(it.size <= packetSize)
                    assembler.accept(it, 0)
                }.toList()
                assertEquals(1, results.size)
                assertArrayEquals(data, results.single())
            }
        }
    }

    @Test fun preservesOneMegabyteOfBinaryData() {
        val data = ByteArray(1024 * 1024) { (it xor (it shr 9)).toByte() }
        val assembler = JdcrBlePacketAssembler(data.size, 1000)
        val results = JdcrBlePacketCodec.encode(data, Int.MAX_VALUE, 512)
            .mapNotNull { assembler.accept(it, 0) }.toList()
        assertArrayEquals(data, results.single())
    }

    @Test fun preservesUtf8CharactersAcrossFragments() {
        val text = "\u4f60\u597d\u84dd\u7259\ud83d\udc4b\nsecond line".repeat(50)
        val assembler = JdcrBlePacketAssembler(4096, 1000)
        val result = JdcrBlePacketCodec.encode(text.toByteArray(Charsets.UTF_8), 9, 20)
            .mapNotNull { assembler.accept(it, 0) }.single()
        assertEquals(text, result.toString(Charsets.UTF_8))
    }

    @Test fun hasStableWireFormat() {
        assertArrayEquals(byteArrayOf(0x4A, 0x42, 1, 0, 0, 0, 0, 7, 0, 0, 0, 2, 0, 0, 0, 0, 8, 9),
            JdcrBlePacketCodec.encode(byteArrayOf(8, 9), 7, 20).single())
    }

    @Test fun rejectsMissingFirstFragment() {
        val assembler = JdcrBlePacketAssembler(100, 1000)
        val packets = packets()
        expect(Reason.PROTOCOL) { assembler.accept(packets[1], 0) }
    }

    @Test fun rejectsMissingMiddleFragment() {
        val assembler = JdcrBlePacketAssembler(100, 1000)
        val packets = packets()
        assertNull(assembler.accept(packets[0], 0))
        expect(Reason.PROTOCOL) { assembler.accept(packets[2], 1) }
    }

    @Test fun rejectsRepeatedAndInterleavedFragments() {
        for (next in listOf(packets()[0], JdcrBlePacketCodec.encode(ByteArray(12), 2, 20).first())) {
            val assembler = JdcrBlePacketAssembler(100, 1000)
            assembler.accept(packets()[0], 0)
            expect(Reason.PROTOCOL) { assembler.accept(next, 1) }
        }
    }

    @Test fun rejectsChangedLengthWithinMessage() {
        val assembler = JdcrBlePacketAssembler(100, 1000)
        val packets = packets()
        assembler.accept(packets[0], 0)
        ByteBuffer.wrap(packets[1]).putInt(8, 100)
        expect(Reason.PROTOCOL) { assembler.accept(packets[1], 1) }
    }

    @Test fun rejectsOversizedDeclarationBeforeAllocating() {
        val packet = packets()[0]
        ByteBuffer.wrap(packet).putInt(8, Int.MAX_VALUE)
        expect(Reason.DATA_TOO_LARGE) { JdcrBlePacketAssembler(100, 1000).accept(packet, 0) }
    }

    @Test fun rejectsInvalidBoundsAndHeaders() {
        val mutations: List<(ByteArray) -> Unit> = listOf(
            { it[0] = 0 }, { it[2] = 2 }, { it[3] = 1 },
            { ByteBuffer.wrap(it).putInt(8, -1) },
            { ByteBuffer.wrap(it).putInt(12, -1) },
            { ByteBuffer.wrap(it).putInt(12, Int.MAX_VALUE) },
            { ByteBuffer.wrap(it).putInt(8, 1) }
        )
        mutations.forEach { mutate ->
            val packet = packets()[0].also(mutate)
            expect(Reason.PROTOCOL) { JdcrBlePacketCodec.decode(packet) }
        }
        expect(Reason.PROTOCOL) { JdcrBlePacketCodec.decode(ByteArray(15)) }
        expect(Reason.PROTOCOL) { JdcrBlePacketCodec.decode(ByteArray(513)) }
        expect(Reason.PROTOCOL) { JdcrBlePacketCodec.decode(packets()[0].copyOf(16)) }
    }

    @Test fun timesOutAndCanStartFreshAfterError() {
        val assembler = JdcrBlePacketAssembler(100, 10)
        assembler.accept(packets()[0], 100)
        expect(Reason.TIMEOUT) { assembler.accept(packets()[1], 110) }
        val next = byteArrayOf(99)
        assertArrayEquals(next, assembler.accept(JdcrBlePacketCodec.encode(next, 3, 20).single(), 111))
    }

    @Test fun expiresWithoutReceivingAnotherPacket() {
        val assembler = JdcrBlePacketAssembler(100, 10)
        assembler.accept(packets()[0], 100)
        assertFalse(assembler.expire(109))
        assertTrue(assembler.expire(110))
        assertFalse(assembler.expire(111))
    }

    @Test fun keepsPeersIndependentAndClearsOnDisconnect() {
        val first = JdcrBlePacketAssembler(100, 1000)
        val second = JdcrBlePacketAssembler(100, 1000)
        val packets = packets()
        first.accept(packets[0], 0)
        packets.forEach { second.accept(it, 0) }
        first.clear()
        expect(Reason.PROTOCOL) { first.accept(packets[1], 1) }
        assertArrayEquals(ByteArray(12), packets.mapNotNull { first.accept(it, 2) }.single())
    }

    @Test fun rejectsInvalidOutboundPacketSize() {
        for (size in listOf(0, 16, 513)) {
            assertThrows(IllegalArgumentException::class.java) { JdcrBlePacketCodec.encode(byteArrayOf(1), 0, size).toList() }
        }
    }

    private fun packets() = JdcrBlePacketCodec.encode(ByteArray(12), 1, 20).toList()
    private fun expect(reason: Reason, block: () -> Unit) {
        assertEquals(reason, assertThrows(JdcrBleDataException::class.java, block).reason)
    }
}

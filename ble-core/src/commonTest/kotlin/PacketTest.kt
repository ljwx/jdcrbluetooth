import com.jdcr.jdcrbleserver.core.protocol.*
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrble.util.JdcrBleHexUtils.hexToBytes
import kotlin.test.*

class PacketTest {
    @Test fun goldenVector() {
        val packet = JdcrBlePacketCodec.encode(byteArrayOf(1, -1), 0x12345678, 20).single()
        assertContentEquals("4a42 0100 12345678 00000002 00000000 01ff".hexToBytes(), packet)
        assertEquals(0x12345678, JdcrBlePacketCodec.decode(packet).id)
    }
    @Test fun assemble() {
        for (length in listOf(0, 1, 4, 512, 4096)) {
            val data = ByteArray(length) { it.toByte() }
            val assembler = JdcrBlePacketAssembler(4096, 100)
            val result = JdcrBlePacketCodec.encode(data, -1, 20).mapNotNull { assembler.accept(it, 1) }.single()
            assertContentEquals(data, result)
        }
    }
    @Test fun timeoutRejectsEvenANewFirstPacketAndResetsAssembly() {
        val assembler = JdcrBlePacketAssembler(20, 50)
        assembler.accept(JdcrBlePacketCodec.encode(ByteArray(8), 1, 20).first(), 1)
        val next = JdcrBlePacketCodec.encode(byteArrayOf(7), 2, 20).single()
        val failure = assertFailsWith<JdcrBleDataException> { assembler.accept(next, 51) }
        assertEquals(JdcrBleDataException.Reason.TIMEOUT, failure.reason)
        assertContentEquals(byteArrayOf(7), assembler.accept(next, 52))
    }

    @Test fun recover() {
        val assembler = JdcrBlePacketAssembler(20, 50)
        val chunks = JdcrBlePacketCodec.encode(ByteArray(8), 0, 20).toList()
        assertNull(assembler.accept(chunks.first(), 1))
        assertFailsWith<JdcrBleDataException> { assembler.accept(chunks.last(), 51) }
        assertFailsWith<JdcrBleDataException> { assembler.accept(chunks.last(), 52) }
        assertNull(assembler.accept(chunks.first(), 53))
        assertNotNull(assembler.accept(chunks.last(), 54))
    }
}

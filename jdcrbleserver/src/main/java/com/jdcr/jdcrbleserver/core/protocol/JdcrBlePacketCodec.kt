package com.jdcr.jdcrbleserver.core.protocol

import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason.PROTOCOL
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException.Reason.TIMEOUT
import java.nio.ByteBuffer

internal object JdcrBlePacketCodec {
    const val HEADER_SIZE = 16
    private const val MAGIC = 0x4A42
    private const val VERSION = 1

    // 大端序，字段及字节数：魔数(2)、版本(1)、保留位(1)、消息标识(4)、总长度(4)、偏移(4)。
    fun encode(data: ByteArray, id: Int, packetSize: Int): Sequence<ByteArray> = sequence {
        require(packetSize in (HEADER_SIZE + 1)..512)
        var offset = 0
        do {
            val length = minOf(packetSize - HEADER_SIZE, data.size - offset)
            yield(ByteBuffer.allocate(HEADER_SIZE + length)
                .putShort(MAGIC.toShort()).put(VERSION.toByte()).put(0.toByte())
                .putInt(id).putInt(data.size).putInt(offset)
                .put(data, offset, length).array())
            offset += length
        } while (offset < data.size)
    }

    fun decode(packet: ByteArray): Fragment {
        if (packet.size !in HEADER_SIZE..512) invalid("分片长度无效,字节数:${packet.size}")
        val buffer = ByteBuffer.wrap(packet)
        if (buffer.short.toInt() != MAGIC || buffer.get().toInt() != VERSION || buffer.get().toInt() != 0) {
            invalid("不支持的分片协议头")
        }
        val id = buffer.int
        val total = buffer.int
        val offset = buffer.int
        val size = buffer.remaining()
        if (total < 0 || offset < 0 || offset > total || size > total - offset || (size == 0 && total != 0)) {
            invalid("分片边界无效,总长度:$total,偏移:$offset,字节数:$size")
        }
        return Fragment(id, total, offset, packet.copyOfRange(HEADER_SIZE, packet.size))
    }

    private fun invalid(message: String): Nothing = throw JdcrBleDataException(PROTOCOL, message)

    data class Fragment(val id: Int, val total: Int, val offset: Int, val value: ByteArray)
}

internal class JdcrBlePacketAssembler(private val maxDataBytes: Int, private val timeoutMs: Long) {
    private var buffer: ByteArray? = null
    private var messageId = 0
    private var nextOffset = 0
    private var lastReceivedAt = 0L

    fun accept(packet: ByteArray, now: Long): ByteArray? {
        try {
            if (expire(now)) throw JdcrBleDataException(TIMEOUT, "数据重组超时")
            val part = JdcrBlePacketCodec.decode(packet)
            if (part.total > maxDataBytes) {
                throw JdcrBleDataException(JdcrBleDataException.Reason.DATA_TOO_LARGE, "接收数据超过限制,字节数:${part.total},上限:$maxDataBytes")
            }
            if (buffer == null) {
                if (part.offset != 0) throw JdcrBleDataException(PROTOCOL, "缺少首个分片,偏移:${part.offset}")
                buffer = ByteArray(part.total)
                messageId = part.id
            }
            val target = checkNotNull(buffer)
            if (part.id != messageId || part.total != target.size || part.offset != nextOffset) {
                throw JdcrBleDataException(PROTOCOL, "分片丢失、重复或交错,消息:${part.id},偏移:${part.offset},期望偏移:$nextOffset")
            }
            part.value.copyInto(target, nextOffset)
            nextOffset += part.value.size
            lastReceivedAt = now
            return if (nextOffset == target.size) target.also { clear() } else null
        } catch (e: Exception) {
            clear()
            throw e
        }
    }

    fun expire(now: Long): Boolean {
        val expired = buffer != null && now - lastReceivedAt >= timeoutMs
        if (expired) clear()
        return expired
    }

    fun clear() {
        buffer = null
        nextOffset = 0
        lastReceivedAt = 0
    }
}

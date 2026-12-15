package com.jdcr.jdcrblecommon

import androidx.compose.runtime.*
import androidx.compose.material3.*
import kotlinx.coroutines.*
import com.jdcr.jdcrble.util.JdcrBleHexUtils.hexToBytes
import com.jdcr.jdcrble.util.JdcrBleHexUtils.toHexString
import com.jdcr.jdcrble.util.JdcrBleHexUtils.toUnsignedIntList
import com.jdcr.jdcrble.util.JdcrBleHexUtils.signedIntsToBytes
import com.jdcr.jdcrbleserver.core.protocol.*
import com.jdcr.jdcrbleserver.exception.JdcrBleDataException
import com.jdcr.jdcrbleserver.config.*

internal fun checks() = listOf(
    DemoCase("协议", "十六进制与有符号数", "0xff、分隔符和负数可以往返") {
        val bytes = "0xff:00-7F".hexToBytes()
        check(bytes.toUnsignedIntList() == listOf(255, 0, 127))
        check(bytes.contentEquals(listOf(-1, 0, 127).signedIntsToBytes()))
        check(bytes.toHexString(":") == "FF:00:7F")
        check(runCatching { "G1".hexToBytes() }.isFailure)
        bytes.toHexString()
    },
    DemoCase("协议", "历史报文", "核对大端序、版本和消息标识") {
        val packet = JdcrBlePacketCodec.encode(byteArrayOf(1, -1), 0x12345678, 20).single()
        check(packet.toHexString() == "4A42010012345678000000020000000001FF")
        check(JdcrBlePacketCodec.decode(packet).total == 2)
        packet.toHexString(" ")
    },
    DemoCase("协议", "分片与重组", "空消息、单片和跨包数据在三种包长下完全一致") {
        for (length in listOf(0, 1, 4096)) for (size in listOf(20, 182, 512)) {
            val data = ByteArray(length) { it.toByte() }
            val assembler = JdcrBlePacketAssembler(4096, 5000)
            val result = JdcrBlePacketCodec.encode(data, 8, size).mapNotNull { assembler.accept(it, 0) }.single()
            check(result.contentEquals(data))
        }
        "9 组往返一致"
    },
    DemoCase("边界", "乱序、超时与上限", "异常后可以重新接收首片") {
        val chunks = JdcrBlePacketCodec.encode(ByteArray(8), 3, 20).toList()
        val decoder = JdcrBlePacketAssembler(8, 50)
        check(decoder.accept(chunks.first(), 1) == null && decoder.expire(51))
        check(runCatching { decoder.accept(chunks.last(), 52) }.exceptionOrNull() is JdcrBleDataException)
        val big = JdcrBlePacketCodec.encode(ByteArray(9), 1, 20).first()
        check((runCatching { decoder.accept(big, 53) }.exceptionOrNull() as JdcrBleDataException).reason ==
            JdcrBleDataException.Reason.DATA_TOO_LARGE)
        check(decoder.accept(chunks.first(), 54) == null)
        decoder.clear()
        "超时、乱序、限长已验证"
    },
    DemoCase("边界", "传输参数", "校验默认值与非法参数") {
        val config = JdcrBleTransferConfig()
        check(runCatching { config.copy(maxDataBytes = 0) }.isFailure)
        check(runCatching { config.copy(sendQueueCapacity = 0) }.isFailure)
        val profile = JdcrBleProfile()
        check(runCatching { profile.copy(writeUuid = profile.serviceUuid) }.isFailure)
        "上限 ${config.maxDataBytes} 字节"
    }
)

@Composable
internal fun DeviceActions() {
    Text("双机验证时先启动服务端，再用客户端扫描和连接。双向发送后核对内容和断开状态。")
}

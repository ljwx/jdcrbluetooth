package com.jdcr.jdcrble

/** 扫描结果只对本轮有效。拒绝请求时不可清理已连接的设备。 */
internal fun <T : Any> connectionTarget(
    idle: Boolean,
    peers: Map<String, T>,
    id: String,
    failure: (String) -> Unit,
): T? {
    if (!idle) {
        failure("当前蓝牙状态无法连接")
        return null
    }
    return peers[id] ?: run {
        failure("设备不在本轮扫描结果中，请重新扫描")
        null
    }
}

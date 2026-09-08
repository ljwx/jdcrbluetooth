# jdcrbleserver

提供 BLE GATT 服务端和配套客户端，用于收发完整的 `ByteArray` 数据。
库负责设备发现、连接、指示发送（Indicate）、数据分包和接收重组。
文本编码、图片编码、存储、聊天和文件传输等业务由调用方处理。

```kotlin
implementation(project(":jdcrbleserver"))
```

## 权限

库的清单文件已声明蓝牙权限，以及旧版 Android 扫描所需的定位权限。
启动服务端或客户端之前，需要在应用中申请相应的运行时权限：

- 服务端：通过 `server.getMissingPermissions()` 获取缺少的权限，Android 12 及以上需要蓝牙连接和广播权限。
- 客户端：通过 `client.getMissingPermissions()` 获取缺少的权限，包括扫描、连接及旧版 Android 所需的定位权限。
- 系统蓝牙必须开启，服务端设备还必须支持 BLE 外围设备广播。
- 在旧版 Android 上扫描时，可能还需要开启系统定位。

扫描权限默认声明为 `neverForLocation`。如果应用需要通过蓝牙推断位置，
应自行调整清单声明和权限策略。启用 `ble.location.forceLocationPermission` 时，
也需要在应用清单中声明对应 Android 版本所需的定位权限。

## 服务端

```kotlin
val server = JdcrBleServerHelper(context)

scope.launch {
    server.getReceiveDataFlow().collect { data ->
        onBytesReceived(data.address, data.value)
    }
}
scope.launch {
    server.getClientsFlow().collect { clients ->
        onClientsChanged(clients)
    }
}

server.start().onFailure { onError(it) }

// 接收方的 ready 为 true 后再发送。
server.send(address, bytes, onMainThread = true) { result ->
    result.onFailure { onError(it) }
}

server.broadcast(bytes) { results ->
    results.forEach { (address, result) -> onSendResult(address, result) }
}
```

`start()` 返回的是启动请求是否被接受。实际启动状态通过 `getStateFlow()` 观察，
包括 `Starting`（启动中）、`Running`（运行中）、`Failed`（失败）、
`Stopped`（已停止）和 `Released`（已释放）。只有进入 `Running`，才表示 GATT 服务注册和广播启动均已成功。

`getClientsFlow()` 提供已连接设备列表、每台设备的实际 MTU 和订阅就绪状态。
`broadcast()` 会获取调用时已连接地址的快照，并分别返回各设备的发送结果；
尚未订阅的客户端会返回 `NOT_READY`。没有接收设备时，返回空映射。

## 客户端

```kotlin
val client = JdcrBleClientHelper(context)

scope.launch {
    client.getReceiveDataFlow().collect { data ->
        onBytesReceived(data.address, data.value)
    }
}
scope.launch {
    client.getStateFlow().collect { state ->
        onConnectionChanged(state)
    }
}

client.startScan().onSuccess { results ->
    scope.launch { results.collect { onScanResult(it) } }
}
client.connect(address).onFailure { onError(it) }

// 状态进入 JdcrBleClientState.Ready 后再发送。
client.send("hello".toByteArray(Charsets.UTF_8)) { result ->
    result.onFailure { onError(it) }
}
```

一个客户端实例同一时间只连接一个服务端。扫描默认按配置的服务 UUID 过滤，
也可以通过 `startScan(scanConfig)` 传入已有的 `jdcrble` 扫描配置。
连接初始化时会检查服务和特征值能力，并写入 CCCD 开启 Indicate 订阅，成功后才发布 `Ready` 状态。
每次建立连接都会创建新的底层 `JdcrBleHelper`，用于隔离上一轮连接的回调。

## 数据约定

- 每次成功重组都会交付一段完整的字节数组，也支持空数组。
- 文本使用应用双方约定的编码，例如 UTF-8。
- 图片可先编码为 JPEG、PNG 或 WebP，再将字节数据交给库发送，数据大小不能超过配置上限。
- 双方必须使用一致的服务及特征值配置，并遵循兼容的分片协议。这是一套配套使用的数据服务，不能直接适配任意外部设备的 GATT 协议。
- `send` 会在入队前复制输入数据。已接受的请求在成功、失败、断开或释放时，完成回调只执行一次。默认通过 `Dispatchers.Default` 调度回调，`onMainThread = true` 时切换到主线程；回调可能在 `release()` 返回后执行。
- 发送成功表示所有分片的 Write 或 Indicate 操作已完成，不代表对方业务已经确认、保存或处理了数据。
- `getReceiveDataFlow()` 是单消费者队列。应只收集一次，再按需由应用分发或存储数据。没有消费者时，数据暂存在有界缓冲区中；多个消费者会竞争数据。释放实例会丢弃缓冲数据，取消收集也不能作为数据持久化手段。
- 发送队列已满时，拒绝新请求。接收队列已满、分片格式错误、分片缺失或重组超时，会报告错误并断开对应设备。
- `getErrorFlow()` 是不重放历史事件的实时诊断流。连接状态、服务端状态和单次操作结果有各自的接口，不应把诊断流当成业务消息队列。

默认限制如下，可通过 `JdcrBleTransferConfig` 调整：

- 单段数据最大 1 MiB。
- 每条连接最多缓存 8 条待发送数据。
- 每个服务端或客户端实例最多缓存 8 条已重组完成、等待消费的数据。
- 单个分片发送超时为 7 秒。
- 接收重组期间连续 15 秒未收到分片，判定为超时。

双方分别执行自己的限制，当前没有限制参数协商机制。
较大的数据会占用更多内存；实际协商到的 MTU 较小时，传输耗时也会明显增加。

服务端默认最多接受 3 个客户端连接，实际并发连接能力和吞吐量取决于设备。
广播包含服务 UUID，不会修改系统蓝牙名称。启用 `includeDeviceName` 时，
会在扫描响应中使用蓝牙适配器现有的名称；名称过长、超过广播容量时会启动失败。

## 生命周期与扩展

通过 `client.disconnect()` 或 `server.disconnect(address)` 断开连接。
调用 `server.stop()` 后，可以再次调用 `start()` 启动服务端。
`release()` 表示最终释放，重复调用不会重复释放，释放后的实例不能再次使用。
库不提供自动重连、消息重传、后台保活服务或界面。

服务端发送 Indicate 后会等待 `onNotificationSent` 回调。
由于 Android 的这个回调不携带请求标识，开始下一次发送前必须等上一次回调结束。
如果回调一直没有到达，服务端会进入 `Failed`，关闭当前 GATT 实例，
需要调用方再次显式调用 `start()`。这样可以避免把迟到的旧回调误当成新一次发送的结果。

`JdcrBluetoothCommunicator` 只约定字节数组收发、错误观察和资源释放。
以后新增经典蓝牙模块时，可以通过 Socket 实现这一接口，独立处理连接和数据帧边界，
无需继承 BLE 的 Helper，也无需对外暴露 GATT 概念。

## 分片协议 v1

一个 GATT 服务提供一个 Write 特征值，以及一个带 CCCD 的 Indicate 特征值。
当前只支持带响应的 Write 和 Indicate，不支持特征值读取和预备写入（Prepared Write）。
CCCD 值按连接分别保存，读取 CCCD 时支持偏移处理。

每个分片使用大端序编码，字段如下：

| 字段 | 字节数 |
| --- | --- |
| 魔数 `0x4A42` | 2 |
| 版本 `1` | 1 |
| 保留位 `0` | 1 |
| 消息编号 | 4 |
| 整段数据的总长度 | 4 |
| 当前分片在整段数据中的字节偏移 | 4 |
| 分片数据 | 可变 |

每个分片最多占用 `min(MTU - 3, 512)` 字节，其中协议头占 16 字节。
分片偏移必须连续，同一连接的同一传输方向不能交错发送不同消息的分片。
重组器在分配内存前检查长度和边界，并在重组完成、协议错误、超时或断开时清理未完成的数据。

## 日志与验证

日志复用现有的 `JdcrBleLog`，内容使用中文。本模块的生命周期变化使用 `I` 级别，
整段数据收发完成和 MTU 变化使用 `D`，操作失败使用 `W`，非预期异常使用 `E`。
不逐片打印日志，也不打印数据内容；已有 `jdcrble` 日志保持原样。

对 `jdcrble` 的扩展仅为一个可选的原始通知监听器，接收位置在原有 Flow 缓冲和节流处理之前。
监听器默认是 `null`，原有 Flow 路径和已有公开方法签名保留。
传给监听器的数据会复制，监听器抛出的异常会被隔离，释放时会清空监听器。
监听器同步运行在 GATT 回调线程，应尽快返回，避免执行耗时操作。

```sh
./gradlew :jdcrbleserver:testDebugUnitTest :jdcrble:testDebugUnitTest
./gradlew :jdcrbleserver:connectedDebugAndroidTest
./gradlew :jdcrbleserver:lintDebug
```

设备测试覆盖广播和扫描的启动、停止、重启，以及客户端生命周期中的失败场景。
完整的端到端传输、不同 MTU、双向同时收发、多个客户端和发送途中断开等场景，
仍需要使用两台或多台真实设备验证。

如果 Gradle 的设备测试入口在用例执行前中止，可以直接安装并运行同一个测试 APK：

```sh
./gradlew :jdcrbleserver:assembleDebugAndroidTest
adb install -r -t jdcrbleserver/build/outputs/apk/androidTest/debug/jdcrbleserver-debug-androidTest.apk
adb shell am instrument -w -r com.jdcr.jdcrbleserver.test/androidx.test.runner.AndroidJUnitRunner
```

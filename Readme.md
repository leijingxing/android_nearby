针对地震、人员分散、无基站的极端防灾场景，下面给出“蓝牙 Mesh + Wi‑Fi P2P 混合组网”的实现文档与排雷清单。
核心目标是：每台手机既是客户端也是中转站，在无中心热点的条件下实现**应急自组网通信**。

---

## 核心技术选型

### 1) 蓝牙 Mesh（应用层）

- 作用：邻居发现 + 小消息转发 + 组网控制信令。
- 原理：BLE 广播/扫描 + GATT 连接，采用“存储‑转发”策略。
- 优点：覆盖更灵活、能穿越人群分散、功耗可控。
- 限制：吞吐较低，不适合大文件与视频流。

### 2) Wi‑Fi P2P（点对点）

- 作用：大文件/视频等大流量传输。
- 原理：BLE 协商后，建立 Wi‑Fi Direct 点对点连接，传输完成后断开。
- 限制：系统层不支持真正多跳 Mesh，只能作为“临时高速通道”。

---

## 拓扑与通信模型

### Mesh 模型（BLE）

- 每台设备维护“邻居表”，记录附近节点与信号强度。
- 消息采用 TTL 与去重缓存，避免广播风暴。
- 当节点相遇时，消息可被“携带转发”，适应人员分散场景。

### 点对点模型（Wi‑Fi Direct）

- 大文件/视频请求由 BLE 发起握手。
- 双方短时组网传输，完成后立即断开。

---

## 权限与前台运行

### Manifest 权限

```xml
<uses-permission android:name="android.permission.BLUETOOTH" />
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" />
<uses-permission android:name="android.permission.BLUETOOTH_ADVERTISE" />
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.NEARBY_WIFI_DEVICES" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

### 运行时权限策略

- Android 13+：请求 `BLUETOOTH_SCAN`、`BLUETOOTH_ADVERTISE`、`BLUETOOTH_CONNECT`、`NEARBY_WIFI_DEVICES`、`POST_NOTIFICATIONS`。
- Android 12 及以下：请求 `ACCESS_FINE_LOCATION`，且定位开关必须开启。
- 需要长期后台运行：必须启用前台服务并常驻通知。

---

## 关键机制设计

### 1) 消息头与分片协议

统一消息头，用于 BLE 与 Wi‑Fi P2P 传输。

```json
{
  "v": 1,
  "type": "text|file|file_meta|ack|route",
  "msgId": "uuid",
  "senderId": "android_id",
  "ts": 1710000000000,
  "partIndex": 0,
  "partCount": 4,
  "payloadBytes": 24000,
  "ttl": 6,
  "hops": 0
}
```

**分片格式：**

```
[4 bytes headerLength][headerJson][payloadBytes]
```

### 2) 去重与转发

- 每条消息有 `msgId`，节点维护最近 N 条 `msgId` 的缓存。
- 收到消息：
  - 已存在则丢弃。
  - 未存在则存储并转发（`ttl--`，`hops++`）。

### 3) ACK 与重传

- 重要消息需要 ACK，ACK 未收到则重传。
- 最大重传次数与时间窗口需限制。

### 4) BLE 与 Wi‑Fi P2P 协作

- 小消息（文本、位置、告警）走 BLE Mesh。
- 大消息（文件/视频）先 BLE 协商，转入 Wi‑Fi P2P 通道。

---

## Wi‑Fi P2P 大流量传输流程

1. BLE 发送 `file_meta` 请求。
2. 接收端同意后触发 Wi‑Fi Direct 连接。
3. 建立 Socket 传输文件分片。
4. 传输完成后断开 Wi‑Fi 连接。

---

## BLE Mesh 实现建议

- 邻居发现：BLE 广播 + 扫描（包含设备号与状态）。
- 小消息通道：GATT Write/Notify。
- 路由策略：洪泛 + TTL，后续可加入“信号强度优先”优化。

---

## 开发排雷清单

1. BLE 扫描在部分机型上受厂商限制，需开启前台服务保证稳定。
2. Android 12+ 的蓝牙权限必须运行时申请，否则扫描不到设备。
3. Wi‑Fi Direct 连接可能耗时较长，需在后台线程执行。
4. 大文件/视频建议分片并限速，避免卡顿与电量骤降。
5. TTL 设计过大可能导致广播风暴，过小则无法跨区域传递。
6. ANDROID_ID 会在恢复出厂后变化，需允许重绑设备身份。

---

## 下一步实施建议

1. 先完成 BLE Mesh 文本通信闭环（发现‑发送‑转发‑去重）。
2. 再接入 Wi‑Fi P2P 文件传输通道。
3. 最后加入 ACK/重传与本地缓存，提升灾备可靠性。

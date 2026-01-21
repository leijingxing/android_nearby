package com.lei.android_nearby.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// BLE 流言算法：不建立连接，直接广播与监听 Manufacturer Data
class BleMeshManager(
    private val context: Context
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter = bluetoothManager.adapter
    private val advertiser: BluetoothLeAdvertiser? = adapter.bluetoothLeAdvertiser
    private val scanner: BluetoothLeScanner? = adapter.bluetoothLeScanner

    private val executor = Executors.newSingleThreadExecutor()
    private val isRunning = AtomicBoolean(false)
    private val neighborMap = ConcurrentHashMap<String, Long>()
    private val seenMessages = LinkedHashSet<Int>()
    private val seenFragments = LinkedHashSet<Long>()
    private val partials = ConcurrentHashMap<Int, PartialMessage>()

    private var canAdvertise = true
    private var currentAdvertiseData: ByteArray = BEACON_DATA
    private var lastBroadcastAt = 0L

    var listener: Listener? = null

    // 启动 BLE 流言广播与扫描
    @SuppressLint("MissingPermission")
    fun start() {
        if (isRunning.get()) {
            return
        }
        if (!adapter.isEnabled) {
            listener?.onError("蓝牙未开启")
            return
        }
        if (scanner == null) {
            listener?.onError("设备不支持 BLE 扫描")
            return
        }
        if (advertiser == null) {
            canAdvertise = false
            listener?.onError("设备不支持 BLE 广播，仅可接收")
        }
        isRunning.set(true)
        startAdvertising(BEACON_DATA)
        startScanning()
        listener?.onStatus("蓝牙 Mesh 已启动")
    }

    // 停止 BLE 流言广播与扫描
    @SuppressLint("MissingPermission")
    fun stop() {
        isRunning.set(false)
        stopScanning()
        stopAdvertising()
        neighborMap.clear()
        listener?.onNeighborChanged(0)
        listener?.onStatus("蓝牙 Mesh 已停止")
    }

    // 广播文本消息（分片）
    fun broadcastText(text: String, senderId: String) {
        if (!canAdvertise) {
            listener?.onError("当前设备无法广播，暂不支持发送")
            return
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val msgId = generateMessageId(bytes)
        val senderShort = shortSender(senderId)
        val parts = bytes.asList().chunked(MAX_PAYLOAD).map { it.toByteArray() }
        val partCount = if (parts.isEmpty()) 1 else parts.size

        for ((index, part) in parts.withIndex()) {
            val frame = buildFrame(
                type = TYPE_TEXT,
                msgId = msgId,
                ttl = DEFAULT_TTL,
                partIndex = index,
                partCount = partCount,
                senderShort = senderShort,
                payload = part
            )
            enqueueBroadcast(frame)
        }
    }

    // 广播文件元信息（仅用于信令）
    fun broadcastFileMeta(fileName: String, msgId: Int, senderId: String) {
        if (!canAdvertise) {
            listener?.onError("当前设备无法广播，暂不支持发送")
            return
        }
        val nameBytes = fileName.toByteArray(Charsets.UTF_8)
        val payload = if (nameBytes.size <= MAX_PAYLOAD) {
            nameBytes
        } else {
            nameBytes.copyOf(MAX_PAYLOAD)
        }
        val frame = buildFrame(
            type = TYPE_FILE_META,
            msgId = msgId,
            ttl = DEFAULT_TTL,
            partIndex = 0,
            partCount = 1,
            senderShort = shortSender(senderId),
            payload = payload
        )
        enqueueBroadcast(frame)
    }

    private fun enqueueBroadcast(frame: ByteArray) {
        if (!isRunning.get()) return
        if (!canAdvertise) return
        executor.execute {
            val now = System.currentTimeMillis()
            if (now - lastBroadcastAt < MIN_BROADCAST_INTERVAL_MS) {
                Thread.sleep(MIN_BROADCAST_INTERVAL_MS - (now - lastBroadcastAt))
            }
            startAdvertising(frame)
            lastBroadcastAt = System.currentTimeMillis()
            Thread.sleep(BROADCAST_WINDOW_MS)
            startAdvertising(BEACON_DATA)
        }
    }

    // 接收广播分片
    private fun handleIncoming(data: ByteArray) {
        val frame = parseFrame(data) ?: return
        updateNeighborCount(frame.senderShort)

        val fragmentKey = (frame.msgId.toLong() shl 16) or frame.partIndex.toLong()
        if (seenFragments.contains(fragmentKey)) return
        rememberFragment(fragmentKey)

        val msgId = frame.msgId
        val partial = partials.getOrPut(msgId) {
            PartialMessage(frame.partCount, ByteArray(frame.partCount) { 0 }, arrayOfNulls(frame.partCount))
        }
        if (frame.partIndex in 0 until partial.partCount) {
            partial.parts[frame.partIndex] = frame.payload
        }

        if (partial.isComplete()) {
            if (!seenMessages.contains(msgId)) {
                rememberMessage(msgId)
                val content = partial.mergeToString()
                val senderLabel = "设备${frame.senderShort.toString(16).padStart(4, '0')}"
                when (frame.type) {
                    TYPE_TEXT -> listener?.onTextMessage(senderLabel, content, msgId)
                    TYPE_FILE_META -> listener?.onFileMeta(msgId, content, senderLabel)
                }
            }
            partials.remove(msgId)
        }

        if (frame.ttl > 0) {
            val forwarded = frame.copy(ttl = frame.ttl - 1, hops = frame.hops + 1)
            enqueueBroadcast(buildFrame(forwarded))
        }
    }

    private fun updateNeighborCount(senderShort: Int) {
        neighborMap[senderShort.toString()] = System.currentTimeMillis()
        cleanupNeighbors()
        listener?.onNeighborChanged(neighborMap.size)
    }

    private fun cleanupNeighbors() {
        val now = System.currentTimeMillis()
        val iterator = neighborMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value > NEIGHBOR_TIMEOUT_MS) {
                iterator.remove()
            }
        }
    }

    private fun rememberMessage(msgId: Int) {
        if (seenMessages.size > MAX_SEEN_CACHE) {
            val iterator = seenMessages.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        seenMessages.add(msgId)
    }

    private fun rememberFragment(key: Long) {
        if (seenFragments.size > MAX_FRAGMENT_CACHE) {
            val iterator = seenFragments.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        seenFragments.add(key)
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising(data: ByteArray) {
        if (!canAdvertise) return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .build()
        val advertiseData = AdvertiseData.Builder()
            .addManufacturerData(COMPANY_ID, data)
            .build()
        advertiser?.stopAdvertising(advertiseCallback)
        advertiser?.startAdvertising(settings, advertiseData, advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        advertiser?.stopAdvertising(advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun startScanning() {
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .build()
        scanner?.startScan(null, settings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopScanning() {
        scanner?.stopScan(scanCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            listener?.onError("蓝牙广播启动失败：$errorCode")
        }

        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            listener?.onStatus("蓝牙广播已启动")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(COMPANY_ID) ?: return
            handleIncoming(data)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (result in results) {
                val data = result.scanRecord?.getManufacturerSpecificData(COMPANY_ID) ?: continue
                handleIncoming(data)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            listener?.onError("蓝牙扫描启动失败：$errorCode")
        }
    }

    private fun buildFrame(
        type: Int,
        msgId: Int,
        ttl: Int,
        partIndex: Int,
        partCount: Int,
        senderShort: Int,
        payload: ByteArray
    ): ByteArray {
        val buffer = ByteBuffer.allocate(HEADER_SIZE + payload.size)
        buffer.put(MAGIC_1)
        buffer.put(MAGIC_2)
        buffer.put(VERSION)
        buffer.put(type.toByte())
        buffer.putInt(msgId)
        buffer.put(ttl.toByte())
        buffer.put(partIndex.toByte())
        buffer.put(partCount.toByte())
        buffer.putShort(senderShort.toShort())
        buffer.put(payload)
        return buffer.array()
    }

    private fun buildFrame(frame: GossipFrame): ByteArray {
        return buildFrame(
            type = frame.type,
            msgId = frame.msgId,
            ttl = frame.ttl,
            partIndex = frame.partIndex,
            partCount = frame.partCount,
            senderShort = frame.senderShort,
            payload = frame.payload
        )
    }

    private fun parseFrame(data: ByteArray): GossipFrame? {
        if (data.size < HEADER_SIZE) return null
        if (data[0] != MAGIC_1 || data[1] != MAGIC_2) return null
        val buffer = ByteBuffer.wrap(data)
        buffer.get()
        buffer.get()
        val version = buffer.get()
        if (version != VERSION) return null
        val type = buffer.get().toInt()
        val msgId = buffer.int
        val ttl = buffer.get().toInt()
        val partIndex = buffer.get().toInt()
        val partCount = buffer.get().toInt()
        val senderShort = buffer.short.toInt() and 0xFFFF
        val payload = ByteArray(buffer.remaining())
        buffer.get(payload)
        return GossipFrame(
            type = type,
            msgId = msgId,
            ttl = ttl,
            partIndex = partIndex,
            partCount = partCount,
            senderShort = senderShort,
            payload = payload,
            hops = 0
        )
    }

    private fun generateMessageId(bytes: ByteArray): Int {
        var hash = 0
        for (b in bytes) {
            hash = (hash * 31) xor (b.toInt() and 0xFF)
        }
        val timeSalt = (System.currentTimeMillis() and 0xFFFF).toInt()
        return hash xor timeSalt
    }

    private fun shortSender(senderId: String): Int {
        var hash = 0
        for (c in senderId) {
            hash = (hash * 31) + c.code
        }
        return hash and 0xFFFF
    }

    interface Listener {
        // 文本消息
        fun onTextMessage(sender: String, text: String, msgId: Int)

        // 文件元信息（仅信令）
        fun onFileMeta(msgId: Int, fileName: String, sender: String)

        // 邻居数变化
        fun onNeighborChanged(count: Int)

        // 状态提示
        fun onStatus(message: String)

        // 错误提示
        fun onError(message: String)
    }

    private data class GossipFrame(
        val type: Int,
        val msgId: Int,
        val ttl: Int,
        val partIndex: Int,
        val partCount: Int,
        val senderShort: Int,
        val payload: ByteArray,
        val hops: Int
    )

    private data class PartialMessage(
        val partCount: Int,
        val bitmap: ByteArray,
        val parts: Array<ByteArray?>
    ) {
        fun isComplete(): Boolean {
            for (index in 0 until partCount) {
                if (parts[index] == null) return false
            }
            return true
        }

        fun mergeToString(): String {
            val total = parts.sumOf { it?.size ?: 0 }
            val buffer = ByteArray(total)
            var offset = 0
            for (part in parts) {
                val bytes = part ?: ByteArray(0)
                System.arraycopy(bytes, 0, buffer, offset, bytes.size)
                offset += bytes.size
            }
            return String(buffer, Charsets.UTF_8)
        }
    }

    companion object {
        private const val COMPANY_ID = 0xFFFF
        private const val HEADER_SIZE = 13
        private const val VERSION: Byte = 1
        private const val MAGIC_1: Byte = 0x4D
        private const val MAGIC_2: Byte = 0x53
        private const val TYPE_TEXT = 1
        private const val TYPE_FILE_META = 2
        private const val DEFAULT_TTL = 6
        private const val MAX_PAYLOAD = 12
        private const val MAX_SEEN_CACHE = 512
        private const val MAX_FRAGMENT_CACHE = 1024
        private const val NEIGHBOR_TIMEOUT_MS = 15_000L
        private const val BROADCAST_WINDOW_MS = 160L
        private const val MIN_BROADCAST_INTERVAL_MS = 180L

        private val BEACON_DATA = byteArrayOf(
            MAGIC_1, MAGIC_2, VERSION, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
        )
    }
}

package com.lei.android_nearby.protocol

import java.nio.ByteBuffer

// 分片解析器：把原始字节解析为 MessagePacket
class MessageParser {

    // 解析分片，失败返回 null
    fun parse(bytes: ByteArray): MessagePacket? {
        if (bytes.size < 4) return null
        val buffer = ByteBuffer.wrap(bytes)
        val headerLength = buffer.int
        if (headerLength <= 0 || headerLength > bytes.size - 4) return null

        val headerBytes = ByteArray(headerLength)
        buffer.get(headerBytes)
        val header = try {
            MessageHeader.fromJsonBytes(headerBytes)
        } catch (_: Exception) {
            return null
        }

        val payload = ByteArray(buffer.remaining())
        buffer.get(payload)

        // 负载长度与头部声明不一致时仍保留数据，交由上层处理
        return MessagePacket(header = header, payload = payload)
    }
}

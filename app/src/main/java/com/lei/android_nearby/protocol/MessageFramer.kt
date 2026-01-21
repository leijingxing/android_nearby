package com.lei.android_nearby.protocol

import java.nio.ByteBuffer

// 帧封装工具：将消息头与负载重新组装为分片
object MessageFramer {
    fun wrap(header: MessageHeader, payload: ByteArray): ByteArray {
        val headerBytes = header.toJsonBytes()
        val buffer = ByteBuffer.allocate(4 + headerBytes.size + payload.size)
        buffer.putInt(headerBytes.size)
        buffer.put(headerBytes)
        buffer.put(payload)
        return buffer.array()
    }
}

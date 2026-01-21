package com.lei.android_nearby.protocol

import java.nio.ByteBuffer
import java.util.UUID

class MessageChunker(
    private val maxChunkBytes: Int = 24_000
) {
    // 默认 Mesh 传递跳数
    private val defaultTtl = 6
    // 将文本消息切分为可传输的分片
    fun chunkText(text: String, senderId: String): List<ByteArray> {
        val header = MessageHeader(
            type = PayloadType.TEXT,
            msgId = UUID.randomUUID().toString(),
            senderId = senderId,
            ts = System.currentTimeMillis(),
            partIndex = 0,
            partCount = 1,
            payloadBytes = 0,
            ttl = defaultTtl,
            hops = 0
        )
        return chunkBytes(text.toByteArray(Charsets.UTF_8), header)
    }

    // 生成文件元信息分片，自动生成 msgId
    fun chunkFileMeta(
        senderId: String,
        fileName: String,
        fileSize: Long,
        mime: String?
    ): Pair<String, List<ByteArray>> {
        val msgId = UUID.randomUUID().toString()
        return msgId to chunkFileMeta(
            senderId = senderId,
            msgId = msgId,
            fileName = fileName,
            fileSize = fileSize,
            mime = mime
        )
    }

    // 生成文件元信息分片，使用指定 msgId 与文件分片关联
    fun chunkFileMeta(
        senderId: String,
        msgId: String,
        fileName: String,
        fileSize: Long,
        mime: String?
    ): List<ByteArray> {
        val header = MessageHeader(
            type = PayloadType.FILE_META,
            msgId = msgId,
            senderId = senderId,
            ts = System.currentTimeMillis(),
            partIndex = 0,
            partCount = 1,
            payloadBytes = 0,
            ttl = defaultTtl,
            hops = 0,
            fileName = fileName,
            fileSize = fileSize,
            mime = mime
        )
        return chunkBytes(ByteArray(0), header)
    }

    // 将文件字节切分为分片
    fun chunkFilePayload(
        bytes: ByteArray,
        senderId: String,
        msgId: String,
        fileName: String,
        fileSize: Long,
        mime: String?
    ): List<ByteArray> {
        val header = MessageHeader(
            type = PayloadType.FILE,
            msgId = msgId,
            senderId = senderId,
            ts = System.currentTimeMillis(),
            partIndex = 0,
            partCount = 1,
            payloadBytes = 0,
            ttl = 0,
            hops = 0,
            fileName = fileName,
            fileSize = fileSize,
            mime = mime
        )
        return chunkBytes(bytes, header)
    }

    // 发送 ACK，用于确认完整消息已重组
    fun chunkAck(senderId: String, ackFor: String): ByteArray {
        val header = MessageHeader(
            type = PayloadType.ACK,
            msgId = UUID.randomUUID().toString(),
            senderId = senderId,
            ts = System.currentTimeMillis(),
            partIndex = 0,
            partCount = 1,
            payloadBytes = 0,
            ttl = 0,
            hops = 0,
            ackFor = ackFor
        )
        return wrapChunk(header, ByteArray(0))
    }

    // 按最大分片大小拆分字节，组合出头部与分片
    fun chunkBytes(bytes: ByteArray, headerTemplate: MessageHeader): List<ByteArray> {
        val headerEstimate = headerTemplate.copy(
            partIndex = 0,
            partCount = 1,
            payloadBytes = maxChunkBytes
        ).toJsonBytes()
        val maxPayload = maxChunkBytes - 4 - headerEstimate.size
        require(maxPayload > 0) { "分片上限过小，无法容纳消息头" }

        val parts = bytes.asList().chunked(maxPayload).map { it.toByteArray() }
        val partCount = if (parts.isEmpty()) 1 else parts.size
        val effectiveParts = if (parts.isEmpty()) listOf(ByteArray(0)) else parts

        return effectiveParts.mapIndexed { index, part ->
            val header = headerTemplate.copy(
                partIndex = index,
                partCount = partCount,
                payloadBytes = part.size
            )
            wrapChunk(header, part)
        }
    }

    // 封装单个分片：[4字节头长度][头JSON][payload]
    private fun wrapChunk(header: MessageHeader, payload: ByteArray): ByteArray {
        val headerBytes = header.toJsonBytes()
        val buffer = ByteBuffer.allocate(4 + headerBytes.size + payload.size)
        buffer.putInt(headerBytes.size)
        buffer.put(headerBytes)
        buffer.put(payload)
        return buffer.array()
    }
}

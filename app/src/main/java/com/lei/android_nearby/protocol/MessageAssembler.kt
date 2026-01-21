package com.lei.android_nearby.protocol

import java.util.LinkedHashMap

// 聚合器：把分片重组成完整消息
class MessageAssembler(
    private val maxCacheSize: Int = 128
) {
    private val partials = LinkedHashMap<String, PartialMessage>()
    private val fileMeta = LinkedHashMap<String, FileMeta>()

    // 推入一个分片，若可重组则返回完整消息
    fun offer(packet: MessagePacket): AssembledMessage? {
        val header = packet.header
        return when (header.type) {
            PayloadType.ACK -> {
                AssembledMessage.Ack(
                    msgId = header.msgId,
                    senderId = header.senderId,
                    ts = header.ts,
                    ackFor = header.ackFor.orEmpty()
                )
            }
            PayloadType.FILE_META -> {
                val meta = FileMeta(
                    fileName = header.fileName.orEmpty(),
                    fileSize = header.fileSize ?: 0L,
                    mime = header.mime
                )
                fileMeta[header.msgId] = meta
                AssembledMessage.FileMetadata(
                    msgId = header.msgId,
                    senderId = header.senderId,
                    ts = header.ts,
                    meta = meta
                )
            }
            PayloadType.TEXT, PayloadType.FILE -> {
                val assembled = accumulate(header, packet.payload)
                if (assembled != null) {
                    val meta = fileMeta[assembled.msgId]
                    when (assembled.type) {
                        PayloadType.TEXT -> AssembledMessage.Text(
                            msgId = assembled.msgId,
                            senderId = assembled.senderId,
                            ts = assembled.ts,
                            text = String(assembled.payload, Charsets.UTF_8)
                        )
                        PayloadType.FILE -> AssembledMessage.File(
                            msgId = assembled.msgId,
                            senderId = assembled.senderId,
                            ts = assembled.ts,
                            payload = assembled.payload,
                            meta = meta
                        )
                        else -> null
                    }
                } else {
                    null
                }
            }
        }
    }

    // 分片累积与重组
    private fun accumulate(header: MessageHeader, payload: ByteArray): CompletedMessage? {
        if (header.partCount <= 0 || header.partIndex < 0) return null
        val state = partials.getOrPut(header.msgId) {
            PartialMessage(
                header = header,
                parts = arrayOfNulls(header.partCount)
            )
        }

        if (header.partIndex >= state.parts.size) return null
        if (state.parts[header.partIndex] == null) {
            state.parts[header.partIndex] = payload
            state.receivedCount += 1
        }

        if (state.receivedCount < state.parts.size) {
            cleanupIfNeeded()
            return null
        }

        val combinedSize = state.parts.sumOf { it?.size ?: 0 }
        val combined = ByteArray(combinedSize)
        var offset = 0
        for (part in state.parts) {
            val bytes = part ?: ByteArray(0)
            System.arraycopy(bytes, 0, combined, offset, bytes.size)
            offset += bytes.size
        }

        partials.remove(header.msgId)
        cleanupIfNeeded()
        return CompletedMessage(
            type = header.type,
            msgId = header.msgId,
            senderId = header.senderId,
            ts = header.ts,
            payload = combined
        )
    }

    // 控制缓存大小，避免内存增长
    private fun cleanupIfNeeded() {
        while (partials.size > maxCacheSize) {
            val iterator = partials.entries.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
    }
}

// 文件元信息
data class FileMeta(
    val fileName: String,
    val fileSize: Long,
    val mime: String?
)

// 分片重组后的消息
sealed class AssembledMessage {
    data class Text(
        val msgId: String,
        val senderId: String,
        val ts: Long,
        val text: String
    ) : AssembledMessage()

    data class FileMetadata(
        val msgId: String,
        val senderId: String,
        val ts: Long,
        val meta: FileMeta
    ) : AssembledMessage()

    data class File(
        val msgId: String,
        val senderId: String,
        val ts: Long,
        val payload: ByteArray,
        val meta: FileMeta?
    ) : AssembledMessage()

    data class Ack(
        val msgId: String,
        val senderId: String,
        val ts: Long,
        val ackFor: String
    ) : AssembledMessage()
}

private data class PartialMessage(
    val header: MessageHeader,
    val parts: Array<ByteArray?>
) {
    var receivedCount: Int = 0
}

private data class CompletedMessage(
    val type: PayloadType,
    val msgId: String,
    val senderId: String,
    val ts: Long,
    val payload: ByteArray
)

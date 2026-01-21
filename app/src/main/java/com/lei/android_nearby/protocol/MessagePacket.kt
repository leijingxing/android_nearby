package com.lei.android_nearby.protocol

// 解析后的单个分片，包含头部与实际负载
data class MessagePacket(
    val header: MessageHeader,
    val payload: ByteArray
)

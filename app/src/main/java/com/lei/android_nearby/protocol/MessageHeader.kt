package com.lei.android_nearby.protocol

import org.json.JSONObject

enum class PayloadType {
    TEXT,
    FILE,
    FILE_META,
    ACK
}

data class MessageHeader(
    val v: Int = 1,
    val type: PayloadType,
    val msgId: String,
    val senderId: String,
    val ts: Long,
    val partIndex: Int,
    val partCount: Int,
    val payloadBytes: Int,
    val ttl: Int = 0,
    val hops: Int = 0,
    val fileName: String? = null,
    val fileSize: Long? = null,
    val mime: String? = null,
    val ackFor: String? = null
) {
    // 序列化为 UTF-8 JSON 字节数组，作为消息头
    fun toJsonBytes(): ByteArray {
        val json = JSONObject()
        json.put("v", v)
        json.put("type", type.name.lowercase())
        json.put("msgId", msgId)
        json.put("senderId", senderId)
        json.put("ts", ts)
        json.put("partIndex", partIndex)
        json.put("partCount", partCount)
        json.put("payloadBytes", payloadBytes)
        json.put("ttl", ttl)
        json.put("hops", hops)
        fileName?.let { json.put("fileName", it) }
        fileSize?.let { json.put("fileSize", it) }
        mime?.let { json.put("mime", it) }
        ackFor?.let { json.put("ackFor", it) }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        // 从 JSON 字节解析消息头
        fun fromJsonBytes(bytes: ByteArray): MessageHeader {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            return MessageHeader(
                v = json.optInt("v", 1),
                type = PayloadType.valueOf(json.getString("type").uppercase()),
                msgId = json.getString("msgId"),
                senderId = json.getString("senderId"),
                ts = json.getLong("ts"),
                partIndex = json.getInt("partIndex"),
                partCount = json.getInt("partCount"),
                payloadBytes = json.getInt("payloadBytes"),
                ttl = json.optInt("ttl", 0),
                hops = json.optInt("hops", 0),
                fileName = optNullableString(json, "fileName"),
                fileSize = if (json.has("fileSize")) json.getLong("fileSize") else null,
                mime = optNullableString(json, "mime"),
                ackFor = optNullableString(json, "ackFor")
            )
        }

        // 从 JSON 中读取可空字符串字段
        private fun optNullableString(json: JSONObject, key: String): String? {
            return if (json.has(key) && !json.isNull(key)) {
                json.getString(key)
            } else {
                null
            }
        }
    }
}

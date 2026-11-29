package com.pwrd.util

/**
 * 渠道信息：主渠道号 + 可选的扩展键值对。
 */
data class ChannelInfo(
    val channel: String,
    val extraInfo: Map<String, String> = emptyMap()
)

package com.pwrd.util

/**
 * 零依赖的扁平 JSON（`Map<String, String>`）编解码器。
 *
 * 不使用 `org.json`，以保证 JVM 单元测试与真机行为一致。
 */
object ChannelPayloadCodec {

    private const val KEY_CHANNEL = "channel"

    fun encode(channel: String, extra: Map<String, String> = emptyMap()): ByteArray {
        val sb = StringBuilder()
        sb.append('{')
        appendPair(sb, KEY_CHANNEL, channel)
        for ((k, v) in extra) {
            if (k == KEY_CHANNEL) continue
            sb.append(',')
            appendPair(sb, k, v)
        }
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): ChannelInfo? {
        var text = String(bytes, Charsets.UTF_8)
        if (text.isNotEmpty() && text[0] == '\uFEFF') text = text.substring(1)
        text = text.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("{") && text.endsWith("}")) {
            val map = parseFlatObject(text) ?: return null
            val channel = map[KEY_CHANNEL] ?: return null
            if (channel.isEmpty()) return null
            val extra = LinkedHashMap(map)
            extra.remove(KEY_CHANNEL)
            return ChannelInfo(channel, extra)
        }
        return ChannelInfo(text)
    }

    private fun appendPair(sb: StringBuilder, key: String, value: String) {
        appendString(sb, key)
        sb.append(':')
        appendString(sb, value)
    }

    private fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') {
                    sb.append("\\u").append(String.format("%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    /** 解析 `{"k":"v",...}`，仅支持字符串值；格式非法返回 null。 */
    private fun parseFlatObject(text: String): Map<String, String>? {
        val result = LinkedHashMap<String, String>()
        var i = 1
        val end = text.length - 1
        fun skipWs() {
            while (i < end && text[i].isWhitespace()) i++
        }
        skipWs()
        if (i >= end) return result
        while (true) {
            skipWs()
            val key = readString(text, i, end) ?: return null
            i = key.second
            skipWs()
            if (i >= end || text[i] != ':') return null
            i++
            skipWs()
            val value = readString(text, i, end) ?: return null
            i = value.second
            result[key.first] = value.first
            skipWs()
            if (i >= end) break
            if (text[i] != ',') return null
            i++
        }
        return result
    }

    /** 从 [start] 读取一个 JSON 字符串，返回 (值, 下一个位置)。 */
    private fun readString(text: String, start: Int, end: Int): Pair<String, Int>? {
        if (start >= end || text[start] != '"') return null
        val sb = StringBuilder()
        var i = start + 1
        while (i < end) {
            val c = text[i]
            when {
                c == '"' -> return Pair(sb.toString(), i + 1)
                c == '\\' -> {
                    i++
                    if (i >= end) return null
                    when (text[i]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 4 >= end) return null
                            val code = text.substring(i + 1, i + 5).toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            i += 4
                        }
                        else -> return null
                    }
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return null
    }
}

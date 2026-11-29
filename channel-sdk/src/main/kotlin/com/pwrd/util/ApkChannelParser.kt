package com.pwrd.util

import com.pwrd.util.ChannelBlockConstants.APK_CHANNEL_BLOCK_ID
import com.pwrd.util.ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_HI
import com.pwrd.util.ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_LO
import com.pwrd.util.ChannelBlockConstants.APK_SIG_BLOCK_MIN_SIZE
import com.pwrd.util.ChannelBlockConstants.MAX_CHANNEL_PAYLOAD_SIZE
import com.pwrd.util.ChannelBlockConstants.V1_CHANNEL_PREFIX
import com.pwrd.util.ChannelBlockConstants.ZIP64_EOCD_LOCATOR_SIGNATURE
import com.pwrd.util.ChannelBlockConstants.ZIP_EOCD_MIN_SIZE
import com.pwrd.util.ChannelBlockConstants.ZIP_EOCD_SIGNATURE
import com.pwrd.util.ChannelBlockConstants.ZIP_MAX_COMMENT_SIZE
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * 从 APK 文件中解析渠道信息。
 *
 * 优先读取 APK Signing Block 中 ID 为 [APK_CHANNEL_BLOCK_ID] 的块（兼容 V2/V3/V3.1 签名），
 * 读取失败时回退到 V1 方案 `META-INF/channel_xxx`。
 */
object ApkChannelParser {

    @JvmStatic
    fun readFromApk(apkFile: File): ChannelInfo? =
        readFromSigningBlock(apkFile) ?: readFromV1MetaInf(apkFile)

    @JvmStatic
    fun readFromSigningBlock(apkFile: File): ChannelInfo? = try {
        RandomAccessFile(apkFile, "r").use { raf -> readSigningBlockChannel(raf) }
    } catch (e: Exception) {
        null
    }

    @JvmStatic
    @JvmOverloads
    fun readFromV1MetaInf(apkFile: File, prefix: String = V1_CHANNEL_PREFIX): ChannelInfo? = try {
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            var result: ChannelInfo? = null
            while (entries.hasMoreElements()) {
                val name = entries.nextElement().name
                if (name.startsWith(prefix)) {
                    val channel = name.substring(prefix.length)
                    if (channel.isNotEmpty()) {
                        result = ChannelInfo(channel)
                        break
                    }
                }
            }
            result
        }
    } catch (e: Exception) {
        null
    }

    private fun readSigningBlockChannel(raf: RandomAccessFile): ChannelInfo? {
        val fileSize = raf.length()
        val eocdOffset = findEocdOffset(raf, fileSize) ?: return null
        if (isZip64(raf, eocdOffset)) return null

        val eocd = readBytes(raf, eocdOffset, ZIP_EOCD_MIN_SIZE)
        val centralDirOffset = eocd.getInt(16).toLong() and 0xFFFFFFFFL
        if (centralDirOffset == 0xFFFFFFFFL || centralDirOffset > eocdOffset) return null
        if (centralDirOffset < APK_SIG_BLOCK_MIN_SIZE) return null

        val footer = readBytes(raf, centralDirOffset - 24, 24)
        if (footer.getLong(8) != APK_SIG_BLOCK_MAGIC_LO || footer.getLong(16) != APK_SIG_BLOCK_MAGIC_HI) {
            return null
        }
        val blockSizeFooter = footer.getLong(0)
        if (blockSizeFooter < 24 || blockSizeFooter > Int.MAX_VALUE - 8) return null
        val signingBlockOffset = centralDirOffset - blockSizeFooter - 8
        if (signingBlockOffset < 0) return null
        val blockSizeHeader = readBytes(raf, signingBlockOffset, 8).getLong(0)
        if (blockSizeHeader != blockSizeFooter) return null

        var pos = signingBlockOffset + 8
        val pairsEnd = centralDirOffset - 24
        while (pos + 12 <= pairsEnd) {
            val head = readBytes(raf, pos, 12)
            val pairLen = head.getLong(0)
            if (pairLen < 4 || pairLen > pairsEnd - pos - 8) return null
            val id = head.getInt(8)
            val valueStart = pos + 12
            val valueLen = pairLen - 4
            if (id == APK_CHANNEL_BLOCK_ID) {
                if (valueLen > MAX_CHANNEL_PAYLOAD_SIZE) return null
                val value = ByteArray(valueLen.toInt())
                raf.seek(valueStart)
                raf.readFully(value)
                return ChannelPayloadCodec.decode(value)
            }
            pos = valueStart + valueLen
        }
        return null
    }

    /** 反向扫描 EOCD，要求 comment 长度与尾部剩余字节严格吻合。 */
    internal fun findEocdOffset(raf: RandomAccessFile, fileSize: Long): Long? {
        if (fileSize < ZIP_EOCD_MIN_SIZE) return null
        val maxCommentLen = minOf(ZIP_MAX_COMMENT_SIZE.toLong(), fileSize - ZIP_EOCD_MIN_SIZE).toInt()
        val bufSize = maxCommentLen + ZIP_EOCD_MIN_SIZE
        val bufStart = fileSize - bufSize
        val buf = readBytes(raf, bufStart, bufSize)
        for (commentLen in 0..maxCommentLen) {
            val p = bufSize - ZIP_EOCD_MIN_SIZE - commentLen
            if (buf.getInt(p) == ZIP_EOCD_SIGNATURE &&
                (buf.getShort(p + 20).toInt() and 0xFFFF) == commentLen
            ) {
                return bufStart + p
            }
        }
        return null
    }

    private fun isZip64(raf: RandomAccessFile, eocdOffset: Long): Boolean {
        if (eocdOffset < 20) return false
        return readBytes(raf, eocdOffset - 20, 4).getInt(0) == ZIP64_EOCD_LOCATOR_SIGNATURE
    }

    private fun readBytes(raf: RandomAccessFile, offset: Long, len: Int): ByteBuffer {
        val bytes = ByteArray(len)
        raf.seek(offset)
        raf.readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }
}

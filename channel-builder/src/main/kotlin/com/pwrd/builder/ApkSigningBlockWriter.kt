package com.pwrd.builder

import com.pwrd.util.ApkChannelParser
import com.pwrd.util.ChannelBlockConstants.APK_CHANNEL_BLOCK_ID
import com.pwrd.util.ChannelBlockConstants.APK_SIGNATURE_SCHEME_V2_BLOCK_ID
import com.pwrd.util.ChannelBlockConstants.APK_SIGNATURE_SCHEME_V31_BLOCK_ID
import com.pwrd.util.ChannelBlockConstants.APK_SIGNATURE_SCHEME_V3_BLOCK_ID
import com.pwrd.util.ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_HI
import com.pwrd.util.ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_LO
import com.pwrd.util.ChannelBlockConstants.SIGNING_BLOCK_ALIGNMENT
import com.pwrd.util.ChannelBlockConstants.V1_CHANNEL_PREFIX
import com.pwrd.util.ChannelBlockConstants.VERITY_PADDING_BLOCK_ID
import com.pwrd.util.ChannelBlockConstants.ZIP64_EOCD_LOCATOR_SIGNATURE
import com.pwrd.util.ChannelBlockConstants.ZIP_EOCD_MIN_SIZE
import com.pwrd.util.ChannelInfo
import com.pwrd.util.ChannelPayloadCodec
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** 渠道写入方式 */
enum class PackagingMode(val label: String) {
    V2_SIGNING_BLOCK("V2/V3 Signing Block"),
    V1_META_INF("V1 META-INF")
}

/**
 * 将渠道信息写入 APK。
 *
 * - 存在 V2/V3/V3.1 签名：在 APK Signing Block 中插入 ID-Value 对，ZIP 条目与中央目录字节不变，
 *   签名摘要不受影响（Signing Block 本身不在 V2/V3 摘要保护范围内）。
 * - 仅 V1 签名：在 `META-INF/` 下追加空文件 `channel_xxx`（META-INF 不参与 V1 校验）。
 */
object ApkSigningBlockWriter {

    private class SigningLayout(
        val signingBlockOffset: Long,
        val centralDirOffset: Long,
        val eocdOffset: Long,
        val pairs: List<Pair<Int, ByteArray>>
    )

    @JvmStatic
    @JvmOverloads
    fun writeChannel(
        sourceApk: File,
        targetApk: File,
        channel: String,
        extraInfo: Map<String, String> = emptyMap()
    ): PackagingMode {
        require(channel.isNotBlank()) { "channel must not be blank" }
        require(sourceApk.canonicalFile != targetApk.canonicalFile) { "source and target must differ" }
        targetApk.parentFile?.mkdirs()
        val layout = RandomAccessFile(sourceApk, "r").use { readLayout(it) }
        val hasModernSignature = layout?.pairs?.any {
            it.first == APK_SIGNATURE_SCHEME_V2_BLOCK_ID ||
                it.first == APK_SIGNATURE_SCHEME_V3_BLOCK_ID ||
                it.first == APK_SIGNATURE_SCHEME_V31_BLOCK_ID
        } == true
        return if (layout != null && hasModernSignature) {
            writeSigningBlock(sourceApk, targetApk, layout, ChannelPayloadCodec.encode(channel, extraInfo))
            PackagingMode.V2_SIGNING_BLOCK
        } else {
            writeV1(sourceApk, targetApk, channel)
            PackagingMode.V1_META_INF
        }
    }

    /** 读取渠道（与客户端 SDK 使用同一解析器）。 */
    @JvmStatic
    fun readChannel(apkFile: File): ChannelInfo? = ApkChannelParser.readFromApk(apkFile)

    /** 构造新的 Signing Block（包含 4096 对齐的 verity padding）。 */
    internal fun buildSigningBlock(pairs: List<Pair<Int, ByteArray>>, payload: ByteArray): ByteArray {
        val newPairs = pairs
            .filter { it.first != APK_CHANNEL_BLOCK_ID && it.first != VERITY_PADDING_BLOCK_ID }
            .toMutableList()
        newPairs.add(APK_CHANNEL_BLOCK_ID to payload)

        val baseTotal = 8L + newPairs.sumOf { 12L + it.second.size } + 24L
        val remainder = (baseTotal % SIGNING_BLOCK_ALIGNMENT).toInt()
        if (remainder != 0) {
            var padding = SIGNING_BLOCK_ALIGNMENT.toInt() - remainder
            // 单个 ID-Value 对头部固定 12 字节，不足时多补一整页
            if (padding < 12) padding += SIGNING_BLOCK_ALIGNMENT.toInt()
            newPairs.add(VERITY_PADDING_BLOCK_ID to ByteArray(padding - 12))
        }
        val total = 8L + newPairs.sumOf { 12L + it.second.size } + 24L
        check(total % SIGNING_BLOCK_ALIGNMENT == 0L) { "signing block not aligned: $total" }
        check(total <= Int.MAX_VALUE) { "signing block too large" }

        val sizeField = total - 8
        val buf = ByteBuffer.allocate(total.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(sizeField)
        for ((id, value) in newPairs) {
            buf.putLong(value.size + 4L)
            buf.putInt(id)
            buf.put(value)
        }
        buf.putLong(sizeField)
        buf.putLong(APK_SIG_BLOCK_MAGIC_LO)
        buf.putLong(APK_SIG_BLOCK_MAGIC_HI)
        return buf.array()
    }

    private fun writeSigningBlock(source: File, target: File, layout: SigningLayout, payload: ByteArray) {
        val block = buildSigningBlock(layout.pairs, payload)
        val newCentralDirOffset = layout.signingBlockOffset + block.size
        check(newCentralDirOffset < 0xFFFFFFFFL) { "APK too large for non-ZIP64 layout" }

        RandomAccessFile(source, "r").use { raf ->
            BufferedOutputStream(FileOutputStream(target)).use { out ->
                copyRange(raf, 0, layout.signingBlockOffset, out)
                out.write(block)
                copyRange(raf, layout.centralDirOffset, layout.eocdOffset - layout.centralDirOffset, out)
                val eocdLen = (raf.length() - layout.eocdOffset).toInt()
                val eocd = ByteArray(eocdLen)
                raf.seek(layout.eocdOffset)
                raf.readFully(eocd)
                ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, newCentralDirOffset.toInt())
                out.write(eocd)
            }
        }
    }

    private fun writeV1(source: File, target: File, channel: String) {
        ZipFile(source).use { zip ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { out ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name.startsWith(V1_CHANNEL_PREFIX)) continue
                    val newEntry = ZipEntry(entry.name).apply {
                        method = entry.method
                        time = entry.time
                        if (entry.method == ZipEntry.STORED) {
                            size = entry.size
                            compressedSize = entry.size
                            crc = entry.crc
                        }
                        entry.extra?.let { extra = it }
                    }
                    out.putNextEntry(newEntry)
                    zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                out.putNextEntry(ZipEntry(V1_CHANNEL_PREFIX + channel))
                out.closeEntry()
            }
        }
    }

    private fun readLayout(raf: RandomAccessFile): SigningLayout? {
        val fileSize = raf.length()
        val eocdOffset = ApkChannelParser.findEocdOffset(raf, fileSize) ?: return null
        if (eocdOffset >= 20 && readBuf(raf, eocdOffset - 20, 4).getInt(0) == ZIP64_EOCD_LOCATOR_SIGNATURE) {
            return null
        }
        val eocd = readBuf(raf, eocdOffset, ZIP_EOCD_MIN_SIZE)
        val centralDirOffset = eocd.getInt(16).toLong() and 0xFFFFFFFFL
        if (centralDirOffset < 32 || centralDirOffset > eocdOffset) return null
        val footer = readBuf(raf, centralDirOffset - 24, 24)
        if (footer.getLong(8) != APK_SIG_BLOCK_MAGIC_LO || footer.getLong(16) != APK_SIG_BLOCK_MAGIC_HI) return null
        val sizeFooter = footer.getLong(0)
        if (sizeFooter < 24 || sizeFooter > Int.MAX_VALUE - 8) return null
        val blockOffset = centralDirOffset - sizeFooter - 8
        if (blockOffset < 0 || readBuf(raf, blockOffset, 8).getLong(0) != sizeFooter) return null

        val pairs = ArrayList<Pair<Int, ByteArray>>()
        var pos = blockOffset + 8
        val end = centralDirOffset - 24
        while (pos + 12 <= end) {
            val head = readBuf(raf, pos, 12)
            val pairLen = head.getLong(0)
            if (pairLen < 4 || pairLen > end - pos - 8 || pairLen - 4 > Int.MAX_VALUE) {
                throw IOException("Malformed APK Signing Block")
            }
            val value = ByteArray((pairLen - 4).toInt())
            raf.seek(pos + 12)
            raf.readFully(value)
            pairs.add(head.getInt(8) to value)
            pos += 8 + pairLen
        }
        return SigningLayout(blockOffset, centralDirOffset, eocdOffset, pairs)
    }

    private fun readBuf(raf: RandomAccessFile, offset: Long, len: Int): ByteBuffer {
        val bytes = ByteArray(len)
        raf.seek(offset)
        raf.readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun copyRange(raf: RandomAccessFile, start: Long, length: Long, out: OutputStream) {
        raf.seek(start)
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) throw IOException("Unexpected EOF")
            out.write(buffer, 0, n)
            remaining -= n
        }
    }
}

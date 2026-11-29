package com.pwrd.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkChannelParserTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun readsChannelFromSigningBlock() {
        val payload = ChannelPayloadCodec.encode("XIAOMI", mapOf("campaign" to "618"))
        val apk = writeApk(signingPairs = listOf(0x7109871a to ByteArray(64) { 1 }, ChannelBlockConstants.APK_CHANNEL_BLOCK_ID to payload))
        val info = ApkChannelParser.readFromApk(apk)
        assertEquals("XIAOMI", info?.channel)
        assertEquals(mapOf("campaign" to "618"), info?.extraInfo)
    }

    @Test
    fun readsChannelWhenZipHasComment() {
        val payload = ChannelPayloadCodec.encode("HUAWEI")
        val apk = writeApk(
            signingPairs = listOf(ChannelBlockConstants.APK_CHANNEL_BLOCK_ID to payload),
            comment = "hello comment"
        )
        assertEquals("HUAWEI", ApkChannelParser.readFromSigningBlock(apk)?.channel)
    }

    @Test
    fun fallsBackToV1MetaInf() {
        val apk = writeApk(signingPairs = null, extraEntries = listOf("META-INF/channel_COOLAPK"))
        assertNull(ApkChannelParser.readFromSigningBlock(apk))
        assertEquals("COOLAPK", ApkChannelParser.readFromApk(apk)?.channel)
    }

    @Test
    fun returnsNullWithoutChannel() {
        val apk = writeApk(signingPairs = listOf(0x7109871a to ByteArray(16)))
        assertNull(ApkChannelParser.readFromApk(apk))
    }

    @Test
    fun returnsNullForNonZip() {
        val f = tmp.newFile("bad.apk").apply { writeBytes(ByteArray(10)) }
        assertNull(ApkChannelParser.readFromApk(f))
    }

    @Test
    fun rejectsOverflowingPairLengthWithoutCrash() {
        val apk = writeApk(signingPairs = listOf(ChannelBlockConstants.APK_CHANNEL_BLOCK_ID to ByteArray(8)))
        val bytes = apk.readBytes()
        val eocd = findEocd(bytes)
        val cdOffset = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(eocd + 16)
        val blockSize = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong(cdOffset - 24)
        val firstPairOffset = (cdOffset - blockSize).toInt()
        // 将第一个 pairLen 篡改为 Long.MAX_VALUE，验证无整数溢出崩溃且安全返回 null
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(firstPairOffset, Long.MAX_VALUE)
        apk.writeBytes(bytes)
        assertNull(ApkChannelParser.readFromSigningBlock(apk))
    }

    @Test
    fun codecRoundTripWithSpecialChars() {
        val extra = linkedMapOf("k\"1" to "v\\1\n\t", "中文" to "值\u0001")
        val decoded = ChannelPayloadCodec.decode(ChannelPayloadCodec.encode("A B\"C", extra))
        assertEquals("A B\"C", decoded?.channel)
        assertEquals(extra, decoded?.extraInfo)
    }

    @Test
    fun codecAcceptsPlainText() {
        assertEquals("BAIDU", ChannelPayloadCodec.decode("\uFEFF BAIDU \n".toByteArray())?.channel)
        assertNull(ChannelPayloadCodec.decode("   ".toByteArray()))
        assertNull(ChannelPayloadCodec.decode("{\"channel\":}".toByteArray()))
    }

    /** 生成 ZIP，并可选在中央目录前插入 APK Signing Block。 */
    private fun writeApk(
        signingPairs: List<Pair<Int, ByteArray>>?,
        comment: String? = null,
        extraEntries: List<String> = emptyList()
    ): File {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex".toByteArray())
            zos.closeEntry()
            extraEntries.forEach { zos.putNextEntry(ZipEntry(it)); zos.closeEntry() }
            if (comment != null) zos.setComment(comment)
        }
        val zip = bos.toByteArray()
        val file = tmp.newFile()
        if (signingPairs == null) {
            file.writeBytes(zip)
            return file
        }
        val eocd = findEocd(zip)
        val cdOffset = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).getInt(eocd + 16)
        val block = buildBlock(signingPairs)
        val out = ByteArrayOutputStream()
        out.write(zip, 0, cdOffset)
        out.write(block)
        out.write(zip, cdOffset, eocd - cdOffset)
        val tail = zip.copyOfRange(eocd, zip.size)
        ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOffset + block.size)
        out.write(tail)
        file.writeBytes(out.toByteArray())
        return file
    }

    private fun findEocd(zip: ByteArray): Int {
        val bb = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        for (i in zip.size - 22 downTo 0) if (bb.getInt(i) == ChannelBlockConstants.ZIP_EOCD_SIGNATURE) return i
        error("no eocd")
    }

    private fun buildBlock(pairs: List<Pair<Int, ByteArray>>): ByteArray {
        val total = 8 + pairs.sumOf { 12 + it.second.size } + 24
        val bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        bb.putLong(total - 8L)
        pairs.forEach { (id, v) -> bb.putLong(v.size + 4L); bb.putInt(id); bb.put(v) }
        bb.putLong(total - 8L)
        bb.putLong(ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_LO)
        bb.putLong(ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_HI)
        return bb.array()
    }
}

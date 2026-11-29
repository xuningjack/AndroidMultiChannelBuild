package com.pwrd.builder

import com.pwrd.util.ChannelBlockConstants
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ApkSigningBlockWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val v2Id = ChannelBlockConstants.APK_SIGNATURE_SCHEME_V2_BLOCK_ID

    @Test
    fun injectsIntoSigningBlockAndKeepsZipBytes() {
        val src = signedApk()
        val out = File(tmp.root, "out.apk")
        val mode = ApkSigningBlockWriter.writeChannel(src, out, "XIAOMI", mapOf("k" to "v"))
        assertEquals(PackagingMode.V2_SIGNING_BLOCK, mode)
        val info = ApkSigningBlockWriter.readChannel(out)
        assertEquals("XIAOMI", info?.channel)
        assertEquals(mapOf("k" to "v"), info?.extraInfo)

        // ZIP 条目区（Signing Block 之前）字节完全一致
        val srcBytes = src.readBytes()
        val outBytes = out.readBytes()
        val blockOffset = signingBlockOffset(srcBytes)
        assertArrayEquals(srcBytes.copyOfRange(0, blockOffset), outBytes.copyOfRange(0, blockOffset))
        // 新 Signing Block 4096 对齐，且原 V2 块保留
        val newCd = cdOffset(outBytes)
        assertEquals(0, (newCd - blockOffset) % 4096)
        ZipFile(out).use { assertEquals("dex", it.getInputStream(it.getEntry("classes.dex")).reader().readText()) }
    }

    @Test
    fun rewriteIsIdempotent() {
        val src = signedApk()
        val a = File(tmp.root, "a.apk")
        val b = File(tmp.root, "b.apk")
        ApkSigningBlockWriter.writeChannel(src, a, "ONE")
        ApkSigningBlockWriter.writeChannel(a, b, "TWO")
        assertEquals("TWO", ApkSigningBlockWriter.readChannel(b)?.channel)
        assertEquals(a.length(), b.length())
    }

    @Test
    fun paddingCrossesPageWhenRemainderTooSmall() {
        // 构造使 4096 - remainder 落在 1..11 的场景
        for (gap in 1..11) {
            val existing = listOf(v2Id to ByteArray(0))
            val payload = payloadForGap(existing, gap)
            val block = ApkSigningBlockWriter.buildSigningBlock(existing, payload)
            assertEquals(0, block.size % 4096)
            assertEquals(8192, block.size)
        }
    }

    @Test
    fun handlesZipComment() {
        val src = signedApk(comment = "zip comment")
        val out = File(tmp.root, "c.apk")
        ApkSigningBlockWriter.writeChannel(src, out, "HUAWEI")
        assertEquals("HUAWEI", ApkSigningBlockWriter.readChannel(out)?.channel)
        ZipFile(out).use { assertEquals("zip comment", it.comment) }
    }

    @Test
    fun fallsBackToV1ForUnsignedZip() {
        val src = File(tmp.root, "v1.apk").apply { writeBytes(plainZip(null, listOf("META-INF/channel_OLD"))) }
        val out = File(tmp.root, "v1-out.apk")
        assertEquals(PackagingMode.V1_META_INF, ApkSigningBlockWriter.writeChannel(src, out, "BAIDU"))
        assertEquals("BAIDU", ApkSigningBlockWriter.readChannel(out)?.channel)
        ZipFile(out).use { zip -> assertEquals(null, zip.getEntry("META-INF/channel_OLD")) }
    }

    @Test
    fun parsesChannelFile() {
        val f = tmp.newFile("c.txt").apply { writeText("\uFEFF# comment\n\nXIAOMI\nHUAWEI  a=1, b = 2\n") }
        val specs = parseChannelFile(f)
        assertEquals(listOf("XIAOMI", "HUAWEI"), specs.map { it.channel })
        assertEquals(mapOf("a" to "1", "b" to "2"), specs[1].extra)
    }

    /** 生成大小合适的 payload，使无 padding 时 4096 余量恰为 [gap]。 */
    private fun payloadForGap(existing: List<Pair<Int, ByteArray>>, gap: Int): ByteArray {
        val base = 8 + existing.sumOf { 12 + it.second.size } + 12 + 24
        return ByteArray(4096 - gap - base) { 'a'.code.toByte() }
    }

    private fun plainZip(comment: String?, extra: List<String> = emptyList()): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex")); zos.write("dex".toByteArray()); zos.closeEntry()
            extra.forEach { zos.putNextEntry(ZipEntry(it)); zos.closeEntry() }
            if (comment != null) zos.setComment(comment)
        }
        return bos.toByteArray()
    }

    /** 生成带"伪 V2 签名块"的 APK，4096 对齐。 */
    private fun signedApk(comment: String? = null): File {
        val zip = plainZip(comment)
        val eocd = eocdOffset(zip)
        val cd = cdOffset(zip)
        val pairs = listOf(v2Id to ByteArray(100) { 7 })
        val total = 8 + pairs.sumOf { 12 + it.second.size } + 24
        val bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        bb.putLong(total - 8L)
        pairs.forEach { (id, v) -> bb.putLong(v.size + 4L); bb.putInt(id); bb.put(v) }
        bb.putLong(total - 8L)
        bb.putLong(ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_LO)
        bb.putLong(ChannelBlockConstants.APK_SIG_BLOCK_MAGIC_HI)
        val out = ByteArrayOutputStream()
        out.write(zip, 0, cd)
        out.write(bb.array())
        out.write(zip, cd, eocd - cd)
        val tail = zip.copyOfRange(eocd, zip.size)
        ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cd + total)
        out.write(tail)
        return File(tmp.root, "signed-${System.nanoTime()}.apk").apply { writeBytes(out.toByteArray()) }
    }

    private fun eocdOffset(b: ByteArray): Int {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        for (i in b.size - 22 downTo 0) if (bb.getInt(i) == ChannelBlockConstants.ZIP_EOCD_SIGNATURE) return i
        error("no eocd")
    }

    private fun cdOffset(b: ByteArray): Int =
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(eocdOffset(b) + 16)

    private fun signingBlockOffset(b: ByteArray): Int {
        val cd = cdOffset(b)
        val size = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getLong(cd - 24)
        return (cd - size - 8).toInt()
    }
}

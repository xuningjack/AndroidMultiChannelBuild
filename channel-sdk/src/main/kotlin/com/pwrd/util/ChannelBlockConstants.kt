package com.pwrd.util

/**
 * APK Signing Block / ZIP 二进制协议常量（与 channel-builder 及 Python 脚本保持一致）。
 */
object ChannelBlockConstants {
    /** "APK Sig Block 42" 魔数低 8 字节（little-endian） */
    const val APK_SIG_BLOCK_MAGIC_LO: Long = 0x20676953204b5041L

    /** "APK Sig Block 42" 魔数高 8 字节（little-endian） */
    const val APK_SIG_BLOCK_MAGIC_HI: Long = 0x3234206b636f6c42L

    /** Signing Block 最小尺寸：首部 size(8) + 尾部 size(8) + 魔数(16) */
    const val APK_SIG_BLOCK_MIN_SIZE: Int = 32

    /** 自定义渠道块 ID */
    const val APK_CHANNEL_BLOCK_ID: Int = 0x71777777

    /** Verity padding 块 ID，用于把 Signing Block 对齐到 4096 字节 */
    const val VERITY_PADDING_BLOCK_ID: Int = 0x42726577

    const val APK_SIGNATURE_SCHEME_V2_BLOCK_ID: Int = 0x7109871a
    val APK_SIGNATURE_SCHEME_V3_BLOCK_ID: Int = 0xf05368c0L.toInt()
    const val APK_SIGNATURE_SCHEME_V31_BLOCK_ID: Int = 0x1b93ad61

    const val ZIP_EOCD_SIGNATURE: Int = 0x06054b50
    const val ZIP64_EOCD_LOCATOR_SIGNATURE: Int = 0x07064b50
    const val ZIP_EOCD_MIN_SIZE: Int = 22
    const val ZIP_MAX_COMMENT_SIZE: Int = 65535

    /** V1 回退方案：META-INF 下的空文件前缀 */
    const val V1_CHANNEL_PREFIX: String = "META-INF/channel_"

    /** Signing Block 对齐粒度 */
    const val SIGNING_BLOCK_ALIGNMENT: Long = 4096L

    /** 单个渠道块载荷最大允许字节数（64 KiB），防止畸形文件触发客户端 OOM */
    const val MAX_CHANNEL_PAYLOAD_SIZE: Long = 64 * 1024L
}

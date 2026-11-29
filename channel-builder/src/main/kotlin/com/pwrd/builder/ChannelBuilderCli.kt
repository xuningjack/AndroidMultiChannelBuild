package com.pwrd.builder

import java.io.File
import kotlin.system.exitProcess

/** 渠道定义：`CHANNEL key1=val1,key2=val2` */
data class ChannelSpec(val channel: String, val extra: Map<String, String>)

/** 解析渠道文件：忽略空行与 `#` 注释行。 */
fun parseChannelFile(file: File): List<ChannelSpec> =
    file.readLines(Charsets.UTF_8)
        .map { it.removePrefix("\uFEFF").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val parts = line.split(Regex("\\s+"), limit = 2)
            val extra = LinkedHashMap<String, String>()
            if (parts.size > 1) {
                parts[1].split(',').forEach { kv ->
                    val idx = kv.indexOf('=')
                    if (idx > 0) extra[kv.substring(0, idx).trim()] = kv.substring(idx + 1).trim()
                }
            }
            ChannelSpec(parts[0], extra)
        }

private fun listApks(path: File): List<File> = when {
    path.isFile -> listOf(path)
    path.isDirectory -> path.listFiles { f -> f.isFile && f.extension.equals("apk", true) }
        ?.sortedBy { it.name } ?: emptyList()
    else -> emptyList()
}

private fun usage(): Nothing {
    println(
        """
        用法:
          打包: channel-builder [--input <apk或目录>] [--channels <渠道文件>] [--output <输出目录>]
          校验: channel-builder --verify <apk或目录>
        默认: --input .  --channels info/channels.txt  --output output_<apk名>/
        """.trimIndent()
    )
    exitProcess(1)
}

fun main(args: Array<String>) {
    val opts = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val key = args[i]
        if (key == "-h" || key == "--help") usage()
        if (!key.startsWith("--") || i + 1 >= args.size) usage()
        opts[key.removePrefix("--")] = args[i + 1]
        i += 2
    }

    opts["verify"]?.let { exitProcess(verify(File(it))) }

    val apks = listApks(File(opts["input"] ?: "."))
    if (apks.isEmpty()) {
        System.err.println("未找到 APK 文件")
        exitProcess(1)
    }
    val channelFile = File(opts["channels"] ?: "info/channels.txt")
    if (!channelFile.isFile) {
        System.err.println("渠道文件不存在: ${channelFile.path}")
        exitProcess(1)
    }
    val channels = parseChannelFile(channelFile)

    for (apk in apks) {
        val outDir = File(opts["output"] ?: "output_${apk.nameWithoutExtension}")
        outDir.mkdirs()
        val start = System.currentTimeMillis()
        println("源包: ${apk.path} -> ${outDir.path} (${channels.size} 个渠道)")
        for (spec in channels) {
            val target = File(outDir, "${apk.nameWithoutExtension}-${spec.channel}.apk")
            val mode = ApkSigningBlockWriter.writeChannel(apk, target, spec.channel, spec.extra)
            println("  [${mode.label}] ${target.name}")
        }
        println("完成，耗时 ${System.currentTimeMillis() - start} ms")
    }
}

/** 校验：读取渠道号并与文件名后缀 `-CHANNEL.apk` 比对。 */
private fun verify(path: File): Int {
    val apks = listApks(path)
    if (apks.isEmpty()) {
        System.err.println("未找到 APK 文件")
        return 1
    }
    var failed = 0
    for (apk in apks) {
        val info = ApkSigningBlockWriter.readChannel(apk)
        val expected = apk.nameWithoutExtension.substringAfterLast('-', "")
        val ok = info != null && (expected.isEmpty() || info.channel == expected)
        if (!ok) failed++
        println("${if (ok) "OK  " else "FAIL"} ${apk.name}: channel=${info?.channel} extra=${info?.extraInfo ?: emptyMap()}")
    }
    println("校验完成: ${apks.size - failed}/${apks.size} 通过")
    return if (failed == 0) 0 else 2
}

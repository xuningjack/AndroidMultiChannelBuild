package com.pwrd.util

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import java.io.File

/**
 * 渠道读取入口（兼容 Android 5.0 ~ Android 17，API 21 ~ 37）。
 *
 * 读取顺序：
 * 1. L1 内存缓存；
 * 2. L2 SharedPreferences 缓存（与 versionCode 绑定，升级后自动失效；Direct Boot 期间跳过）；
 * 3. L3 解析 APK：APK Signing Block → V1 `META-INF/channel_xxx` → Manifest meta-data 兜底。
 *
 * Java 调用方式与旧版完全一致：`ChannelUtil.getChannel(context)`。
 */
object ChannelUtil {

    private const val PREFS_NAME = "pwrd_multi_channel_prefs"
    private const val KEY_PAYLOAD = "channel_payload"
    private const val KEY_VERSION = "channel_version"
    private val META_DATA_KEYS = arrayOf("APP_CHANNEL", "UMENG_CHANNEL")

    @Volatile
    private var cachedInfo: ChannelInfo? = null

    /** 返回渠道号，获取失败返回 [defaultChannel]。 */
    @JvmStatic
    @JvmOverloads
    fun getChannel(context: Context, defaultChannel: String = ""): String =
        getChannelInfo(context)?.channel ?: defaultChannel

    /** 返回扩展信息，没有则返回空 Map。 */
    @JvmStatic
    fun getExtraInfo(context: Context): Map<String, String> =
        getChannelInfo(context)?.extraInfo ?: emptyMap()

    /** 返回完整渠道信息，获取失败返回 null。 */
    @JvmStatic
    fun getChannelInfo(context: Context): ChannelInfo? {
        cachedInfo?.let { if (it.channel.isNotEmpty()) return it }
        synchronized(this) {
            cachedInfo?.let { if (it.channel.isNotEmpty()) return it }
            val appContext = context.applicationContext ?: context
            val versionCode = getLongVersionCode(appContext)
            val prefs = getPrefsOrNull(appContext)

            val fromPrefs = prefs?.let { readPrefs(it, versionCode) }
            if (fromPrefs != null) {
                cachedInfo = fromPrefs
                return fromPrefs
            }

            val fromApk = readFromInstalledApk(appContext) ?: readFromMetaData(appContext)
            if (fromApk != null) {
                cachedInfo = fromApk
                if (prefs != null && versionCode != -1L) writePrefs(prefs, fromApk, versionCode)
            }
            return fromApk
        }
    }

    /** 清除内存缓存（主要用于测试）。 */
    @JvmStatic
    fun clearMemoryCache() {
        cachedInfo = null
    }

    private fun readFromInstalledApk(context: Context): ChannelInfo? {
        val appInfo = context.applicationInfo ?: return null
        val paths = listOfNotNull(appInfo.sourceDir) + (appInfo.splitSourceDirs?.toList() ?: emptyList())
        for (path in paths) {
            val file = File(path)
            if (!file.isFile) continue
            ApkChannelParser.readFromApk(file)?.let { return it }
        }
        return null
    }

    private fun readFromMetaData(context: Context): ChannelInfo? {
        val appInfo: ApplicationInfo = try {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(
                    context.packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            }
        } catch (e: Exception) {
            return null
        }
        val bundle = appInfo.metaData ?: return null
        for (key in META_DATA_KEYS) {
            @Suppress("DEPRECATION")
            val value = bundle.get(key)?.toString()?.trim()
            if (!value.isNullOrEmpty() && !value.startsWith("\${")) return ChannelInfo(value)
        }
        return null
    }

    private fun getPrefsOrNull(context: Context): SharedPreferences? {
        if (Build.VERSION.SDK_INT >= 24) {
            val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
            if (um != null && !um.isUserUnlocked) return null
        }
        return try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (e: IllegalStateException) {
            null
        }
    }

    private fun readPrefs(prefs: SharedPreferences, versionCode: Long): ChannelInfo? {
        if (versionCode == -1L) return null
        return try {
            if (prefs.getLong(KEY_VERSION, -1L) != versionCode) return null
            val payload = prefs.getString(KEY_PAYLOAD, null) ?: return null
            ChannelPayloadCodec.decode(payload.toByteArray(Charsets.UTF_8))
        } catch (e: ClassCastException) {
            null
        }
    }

    private fun writePrefs(prefs: SharedPreferences, info: ChannelInfo, versionCode: Long) {
        val payload = String(ChannelPayloadCodec.encode(info.channel, info.extraInfo), Charsets.UTF_8)
        prefs.edit()
            .putString(KEY_PAYLOAD, payload)
            .putLong(KEY_VERSION, versionCode)
            .apply()
    }

    private fun getLongVersionCode(context: Context): Long = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    } catch (e: PackageManager.NameNotFoundException) {
        -1L
    }
}

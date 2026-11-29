# AndroidMultiChannelBuild

[English](README.md) | **简体中文**

**现代 Android 毫秒级无损多渠道打包与运行时读取框架（全 Kotlin 架构）**

本项目提供一套完整的 Android 多渠道打包工具链与客户端读取 SDK，采用 **APK Signing Block ID-Value 无损注入架构**（兼容历史 V1 `META-INF` 自动回退），在不解压、不破坏签名、不重新编译的前提下，毫秒级完成数十乃至上百个渠道包的构建，全面兼容 **Android 5.0 至 Android 17（API 21 ~ 37）** 市面上所有主流 Android 原生设备。

---

## 一、架构升级背景与 Android 市场占有率分析

### 1.1 Android 系统版本市场占有率分布（2026 年末基线）

| Android 版本 | 版本代号 | API Level | 单版本市场占比 | 累计设备覆盖率 | 关键系统级签名与安装限制 |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Android 17** | Cinnamon Bun | **37** | ~0.9% – 4.0% | ~4.0% | 延续强制 V2+ 签名与 16KB 页大小支持 |
| **Android 16** | Baklava | **36** | **25.4%** | ~26.3% | Google Play 新应用及更新强制要求 `targetSdk >= 36` |
| **Android 15** | Vanilla Ice Cream | **35** | **14.7%** | ~41.0% | 拦截 `targetSdk < 24` 安装；引入 **16KB Page Size** 原生设备 |
| **Android 14** | Upside Down Cake | **34** | **15.3%** | ~56.3% | 原生系统强制拦截 `targetSdk < 23` 的旧 APK 安装 |
| **Android 13** | Tiramisu | **33** | **11.8%** | ~68.1% | 废弃旧版整型 flags 的 `PackageManager` 查询接口 |
| **Android 12 / 12L** | Snow Cone | **31 / 32** | ~9.6% | ~77.7% | 强化组件显式 `android:exported` 与 StrictMode 磁盘检查 |
| **Android 11** | Red Velvet Cake | **30** | ~10.5% | **~88.2%** | **`targetSdk >= 30` 强制要求至少使用 APK Signature Scheme v2/v3 签名** |
| **Android 10** | Quince Tart | **29** | ~5.7% | ~93.9% | 正式废弃 `android.preference.PreferenceManager` |
| **Android 5.0 – 9.0** | Lollipop – Pie | **21 – 28** | ~6.1% | **>99.8%** | API 24 引入 Direct Boot 锁屏直接启动；API 28 引入 `longVersionCode` |

### 1.2 为什么旧版 `META-INF` 空文件方案已彻底失效？

早期多渠道方案通过在已签名 APK 的 `META-INF/` 目录中追加空文件 `META-INF/channel_{name}` 实现免重签写入，并要求在构建脚本中配置 `v2SigningEnabled false`（仅保留 V1 JAR 签名）。结合当前生态数据，旧方案存在三大致命缺陷：

1. **与 V2 / V3 / V3.1 签名保护机制冲突（影响 >88.2% 设备）**：
   自 Android 11（API 30）起，`targetSdk >= 30` 的 APK 必须包含 V2 或更高版本签名；仅 V1 签名的包在 Android 11~17 原生设备上会直接报 `INSTALL_PARSE_FAILED_NO_CERTIFICATES` 拒绝安装。而开启 V2/V3 签名后，ZIP 条目内容区与中央目录均受全文件分块摘要保护，向 `META-INF/` 写入任何文件都会立即破坏签名完整性。
2. **低 `targetSdkVersion` 被系统级拦截（影响 >56.3% 设备）**：
   Android 14+ 原生系统禁止安装 `targetSdk < 23`（Android 15+ 禁止 `< 24`）的历史遗留 APK。
3. **客户端旧版 Java 工具类的兼容性与稳定性隐患**：
   旧版 `ChannelUtil.java` 依赖已废弃的 `PreferenceManager`、`PackageInfo.versionCode` 等接口，在主线程调用同步刷盘 `SharedPreferences.Editor.commit()` 易引发卡顿或 StrictMode 告警，且未处理 Android 7.0+ **Direct Boot（锁屏未解锁状态）** 下的凭据存储异常。

---

## 二、整体实现架构

### 2.1 系统端到端架构图

本项目由 **构建期无损注入工具链**（提供 Kotlin JVM CLI 与 Python 3 双引擎，二进制协议 100% 互通）和 **客户端运行时读取 SDK**（纯 Kotlin 零第三方依赖）两部分组成：

```mermaid
flowchart TB
    subgraph Inputs["构建输入源"]
        APK["已签名基准包 (base.apk)<br/>支持 V1 / V2 / V3 / V3.1 全签名"]
        CFG["渠道配置文件 (info/channels.txt)<br/>支持主渠道名与 key=value 扩展参数"]
    end

    subgraph BuildChain["构建期：双引擎无损多渠道打包器"]
        KT_CLI[":channel-builder (Kotlin JVM CLI)<br/>channel-builder-all.jar"]
        PY_CLI["AndroidChannelBuild.py<br/>跨平台零依赖 Python 3 脚本"]
        DETECT{"检测 APK Signing Block<br/>与 V2/V3/V3.1 签名块?"}
        V2_INJECT["V2/V3 Signing Block 无损注入引擎<br/>1. 写入 ID=0x71777777 UTF-8 JSON 载荷<br/>2. 重算 ID=0x42726577 补齐 4096B 页对齐<br/>3. 更新 EOCD 中的 Central Directory 偏移"]
        V1_FALLBACK["V1 历史兼容回退引擎<br/>向 META-INF/ 追加空条目 channel_xxx"]
    end

    subgraph Outputs["多渠道产物"]
        OUT_APKS["多渠道签名包 (output_*/apk-CHANNEL.apk)<br/>100% 通过官方 apksigner 验签"]
    end

    subgraph RuntimeSDK["客户端运行时：:channel-sdk (Kotlin, API 21~37)"]
        ENTRY["ChannelUtil.getChannel(context)<br/>ChannelUtil.getChannelInfo(context)"]
        L1["L1 内存缓存 (@Volatile)<br/>纳秒级无锁返回"]
        L2["L2 SharedPreferences 缓存<br/>绑定 longVersionCode 自动失效<br/>Direct Boot 锁屏安全跳过 + apply() 异步写入"]
        L3_V2["L3-A Signing Block 随机访问解析器<br/>RandomAccessFile 定位 0x71777777 (< 1ms)"]
        L3_V1["L3-B V1 META-INF 回退解析器<br/>扫描 META-INF/channel_* 条目"]
        L3_META["L3-C AndroidManifest meta-data 兜底<br/>支持 APP_CHANNEL / UMENG_CHANNEL"]
    end

    APK --> KT_CLI & PY_CLI
    CFG --> KT_CLI & PY_CLI
    KT_CLI & PY_CLI --> DETECT
    DETECT -- "是 (现代主流 APK)" --> V2_INJECT
    DETECT -- "否 (仅 V1 遗留 APK)" --> V1_FALLBACK
    V2_INJECT & V1_FALLBACK --> OUT_APKS

    OUT_APKS -. "安装运行" .-> L3_V2 & L3_V1
    ENTRY --> L1
    L1 -- "未命中" --> L2
    L2 -- "未命中 / 版本升级 / Direct Boot" --> L3_V2
    L3_V2 -- "无签名块渠道" --> L3_V1
    L3_V1 -- "本地 Debug 直装包" --> L3_META
```

### 2.2 APK 二进制布局与 Signing Block 4096B 对齐原理

根据 Android 官方 APK Signature Scheme v2/v3 规范，签名校验保护 **Section 1（ZIP 条目内容区）**、**Section 3（ZIP 中央目录）** 和 **Section 4（ZIP EOCD，验签时会将中央目录偏移还原为 Signing Block 起始偏移）**，而 **Section 2（APK Signing Block）** 本身是可扩展的 `ID-Value` 容器：

```mermaid
flowchart LR
    subgraph S1["Section 1: ZIP Entries"]
        Z1["classes.dex / resources.arsc / lib/*.so<br/>字节偏移 0 .. signingBlockOffset<br/>【完全不修改、零位移】<br/>天然保持 4B 与 16KB Page Size 对齐"]
    end

    subgraph S2["Section 2: APK Signing Block (总长严格对齐 4096B 整数倍)"]
        H["uint64 size_of_block (Header)"]
        P_SIG["原有签名块 (原封不动保留)<br/>0x7109871a (V2)<br/>0xf05368c0 (V3)<br/>0x1b93ad61 (V3.1)"]
        P_CH["自定义渠道块<br/>ID = 0x71777777<br/>UTF-8 JSON 载荷"]
        P_PAD["Verity 对齐填充块<br/>ID = 0x42726577<br/>自动重算补齐 4096B 倍数"]
        F["uint64 size_of_block (Footer)<br/>+ 16B Magic 'APK Sig Block 42'"]
    end

    subgraph S3["Section 3: Central Directory"]
        CD["ZIP 中央目录区<br/>【内容字节零修改】"]
    end

    subgraph S4["Section 4: ZIP EOCD"]
        EOCD["End of Central Directory<br/>仅更新 +16 处的 uint32 CD 偏移<br/>支持最长 65535B ZIP Comment"]
    end

    S1 --> S2 --> S3 --> S4
    H --> P_SIG --> P_CH --> P_PAD --> F
```

**关键架构细节**：
- **零位移保护 16KB Page Size**：由于所有 ZIP Entries 均位于 `APK Signing Block` 之前，注入渠道块不会改变任何 `resources.arsc`（Android 11+ 强制未压缩 4B 对齐）或原生 `.so` 动态库（Android 15/16+ 强制 16KB Page Size 对齐）在文件内的起始偏移。
- **跨页安全 4096B 对齐**：Android `apksigner` 使用 `VERITY_PADDING_BLOCK_ID (0x42726577)` 使整个 Signing Block 大小对齐 4096 字节。本框架在注入渠道块后会重新计算填充长度；当距离 4096 边界剩余不足一个 `ID-Value` 头部（`< 12` 字节）时，自动跨页补齐 `+ 4096` 字节，确保生成的 APK 100% 符合 `libziparchive` 与 `apksigner` 严格规范。

### 2.3 客户端运行时读取时序

```mermaid
sequenceDiagram
    autonumber
    participant App as 宿主 App (Kotlin / Java)
    participant Util as ChannelUtil
    participant SP as SharedPreferences (版本绑定)
    participant Parser as ApkChannelParser
    participant APK as base.apk / split.apk

    App->>Util: getChannel(context, "DEFAULT")
    alt L1 内存缓存已命中
        Util-->>App: 直接返回 cachedInfo.channel
    else L1 未命中 (加锁双重检查)
        Util->>Util: 检查 UserManager.isUserUnlocked (兼容 Direct Boot)
        Util->>SP: 读取 channel_payload 与 channel_version
        alt 版本号匹配当前 longVersionCode
            SP-->>Util: 命中缓存载荷
            Util-->>App: 更新 L1 并返回渠道号
        else 首次启动 / 覆盖安装升级 / Direct Boot 锁屏态
            Util->>Parser: readFromApk(sourceDir)
            Parser->>APK: RandomAccessFile 反向定位 EOCD -> Signing Block
            alt 存在 ID=0x71777777 渠道块
                APK-->>Parser: 读取 UTF-8 JSON 载荷 (跳过大体积证书块)
            else 无 Signing Block 渠道块 (回退 V1)
                Parser->>APK: ZipFile 扫描 META-INF/channel_*
            end
            Parser-->>Util: 返回 ChannelInfo (若仍为空则兜底读取 Manifest meta-data)
            opt 用户已解锁 (非 Direct Boot 限制态)
                Util->>SP: editor.apply() 异步缓存渠道载荷与 longVersionCode
            end
            Util-->>App: 更新 L1 并返回渠道号 (失败返回 "DEFAULT")
        end
    end
```

---

## 三、工程模块结构

```text
AndroidMultiChannelBuild/
├── settings.gradle.kts                 # Gradle 多模块配置 (:channel-sdk, :channel-builder, :app)
├── build.gradle.kts                    # 根构建脚本 (AGP 9.0 + Kotlin)
├── channel-sdk/                        # [Android Library] 客户端多渠道读取 SDK (minSdk=21, compileSdk=36)
│   ├── consumer-rules.pro              # 自动随 AAR 下发的 R8/ProGuard 混淆保留规则
│   └── src/
│       ├── main/kotlin/com/pwrd/util/
│       │   ├── ChannelUtil.kt                # 对外统一入口（三级缓存 + API 21~37 兼容，100% 兼容旧版 Java 调用）
│       │   ├── ApkChannelParser.kt           # APK Signing Block 随机读取器 + V1 META-INF 回退解析器
│       │   ├── ChannelPayloadCodec.kt        # 零外部依赖 RFC 8259 扁平 JSON 编解码器
│       │   ├── ChannelBlockConstants.kt      # APK Signing Block 魔数、块 ID 与 ZIP 协议常量
│       │   └── ChannelInfo.kt                # 渠道信息数据模型（主渠道 + 扩展键值对）
│       └── test/kotlin/com/pwrd/util/
│           └── ApkChannelParserTest.kt       # SDK 协议与边界条件单元测试
├── channel-builder/                    # [Kotlin JVM CLI] 命令行多渠道打包与校验工具
│   └── src/
│       ├── main/kotlin/com/pwrd/builder/
│       │   ├── ApkSigningBlockWriter.kt      # V2/V3 签名块无损注入 + 4096B 对齐填充 + V1 自动回退
│       │   └── ChannelBuilderCli.kt          # CLI 参数解析、批量打包与 --verify 渠道核验
│       └── test/kotlin/com/pwrd/builder/
│           └── ApkSigningBlockWriterTest.kt  # 写入幂等性、4096B 跨页填充边界、ZIP Comment 等单元测试
├── app/                                # [Android Sample App] 示例宿主应用 (minSdk=21, targetSdk=36, 开启 R8 + V1/V2/V3 签名)
│   └── src/main/kotlin/com/pwrd/sample/
│       └── MainActivity.kt                   # 运行时渠道信息读取演示界面
├── info/
│   ├── channels.txt                    # 主流应用市场渠道列表配置（支持注释与扩展参数）
│   └── info.txt                        # 历史占位文件
├── AndroidChannelBuild.py              # 跨平台 Python 3 多渠道打包脚本（与 Kotlin 协议 100% 互通）
└── test.apk                            # 由 :app 构建生成的现代签名测试基准包 (targetSdk=36, V1+V2+V3+V3.1)
```

---

## 四、快速上手指南

### 4.1 客户端 SDK 接入（Kotlin & Java 双端无缝兼容）

引入 `:channel-sdk` 模块（或直接将 `channel-sdk/src/main/kotlin/com/pwrd/util/` 下的 5 个零依赖 Kotlin 文件拷入工程）：

```kotlin
// Kotlin 调用示例
val channel = ChannelUtil.getChannel(context, defaultChannel = "OFFICIAL")
val extraMap = ChannelUtil.getExtraInfo(context) // 可选扩展参数，如 mapOf("region" to "cn")

// 传入统计 SDK（如友盟、Firebase Analytics、自建埋点等）
// UMConfigure.init(context, appKey, channel, UMConfigure.DEVICE_TYPE_PHONE, null)
```

```java
// Java 调用示例（与旧版 ChannelUtil.java 方法签名 100% 兼容）
String channel = ChannelUtil.getChannel(this);
String channelWithDefault = ChannelUtil.getChannel(this, "OFFICIAL");
```

> **提示**：开发阶段通过 Android Studio 直接点击 Run 安装的 Debug 包未经过多渠道打包脚本注入时，`ChannelUtil` 支持自动回退读取 `AndroidManifest.xml` 中的 `<meta-data android:name="APP_CHANNEL" android:value="DEV" />`（兼容 `UMENG_CHANNEL`），再回退至 `defaultChannel`。

### 4.2 配置渠道列表 (`info/channels.txt`)

每行定义一个渠道，支持 `#` 注释行、空行过滤，以及可选的 `key=value` 扩展参数（以逗号分隔）：

```text
# 基础渠道配置
GOOGLE_PLAY
HUAWEI
HONOR
XIAOMI
OPPO
VIVO

# 携带自定义扩展信息的渠道配置
YINGYONGBAO region=cn,campaign=spring_launch
```

### 4.3 生成基准签名包

在宿主工程中**正常开启 V1 + V2 + V3 签名**（**切勿**像旧版方案那样关闭 `v2SigningEnabled`！现代 Android 11~17 要求必须开启 V2+ 签名）：

```kotlin
signingConfigs {
    create("release") {
        // 配置正式签名证书 ...
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
    }
}
```

### 4.4 执行批量多渠道打包（任选其一）

#### 方式一：使用 Kotlin CLI 工具打包与校验

```bash
# 1. 直接通过 Gradle 运行批量打包（默认输出至 output_<apk名>/ 目录）
./gradlew :channel-builder:run --args="--input test.apk --channels info/channels.txt --output output_test"

# 2. 或构建独立可执行 Jar 包，可在任意 CI/CD 节点直接 java -jar 运行
./gradlew :channel-builder:fatJar
java -jar channel-builder/build/libs/channel-builder-all.jar --input test.apk --channels info/channels.txt

# 3. 批量读取并核验输出目录中所有渠道 APK 的注入结果
java -jar channel-builder/build/libs/channel-builder-all.jar --verify output_test
```

#### 方式二：使用 Python 3 脚本一键打包与校验

无需安装任何第三方 pip 依赖（仅使用 Python 3 标准库），生成的渠道包与 Kotlin CLI 完全一致：

```bash
# 默认扫描当前目录下所有 .apk 并按 info/channels.txt 输出至 output_<apk名>/
python3 AndroidChannelBuild.py

# 指定输入包、渠道配置与输出目录
python3 AndroidChannelBuild.py --input test.apk --channels info/channels.txt --output output_test

# 核验渠道包
python3 AndroidChannelBuild.py --verify output_test
```

### 4.5 使用 Android SDK 官方 `apksigner` 验证签名完整性

```bash
apksigner verify -v output_test/test-XIAOMI.apk
```

期望输出（V1 / V2 / V3 签名均保持 `true`，若配置了密钥轮换则 `v3.1` 亦为 `true`）：

```text
Verifies
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): false
```

---

## 五、主流 Android 原生设备兼容性矩阵

| 兼容性维度 | 涉及系统版本 | 本项目的保障方案 |
| :--- | :--- | :--- |
| **APK Signature Scheme v2 / v3 / v3.1** | Android 7.0 – Android 17 (API 24 – 37) | 基于 APK Signing Block (`0x71777777`) 无损注入，不破坏 ZIP 条目与中央目录摘要 |
| **旧版 V1 JAR 签名兼容** | Android 5.0 – Android 6.0 (API 21 – 23) 及遗留包 | 保留 V1 签名完整有效；遇到无 Signing Block 的纯 V1 老包自动降级为 `META-INF/channel_*` |
| **16KB Page Size 内存页对齐** | Android 15 – Android 17+ (API 35 – 37+) | ZIP Entries 区域零字节位移，且重算 `0x42726577` 填充块保持 Signing Block 4096B 对齐 |
| **高版本 Target SDK 要求** | Android 14 – Android 17 (API 34 – 37) | 编译与目标 SDK 升级至 **API 36 (Android 16)**，消除低 `targetSdk` 系统安装拦截 |
| **PackageManager 现代 API 适配** | Android 9 / Android 13+ (API 28 / 33+) | 全面适配 `PackageInfo.longVersionCode` 与 API 33 `PackageInfoFlags` / `ApplicationInfoFlags` |
| **Direct Boot 锁屏直接启动模式** | Android 7.0+ (API 24+) | 检测 `UserManager.isUserUnlocked` 并捕获凭据存储异常，未解锁状态下仍可直接从 APK 读取渠道 |
| **Split APKs / App Bundle 多路径** | Android 5.0+ (API 21+) | 依次扫描 `applicationInfo.sourceDir` 与 `splitSourceDirs` |
| **StrictMode 主线程与 R8 混淆安全** | 全版本 (API 21 – 37) | 异步 `SharedPreferences.Editor.apply()` 替代阻塞式 `commit()`；内置 `consumer-rules.pro` 自动护航 R8 |

# AndroidMultiChannelBuild

**English** | [简体中文](README.zh-CN.md)

**Modern Millisecond-Level Lossless Multi-Channel Packaging & Runtime Resolution Framework for Android (100% Kotlin Architecture)**

This project provides an end-to-end Android multi-channel distribution toolchain and client runtime SDK built upon a **lossless APK Signing Block ID-Value injection architecture** (with automatic fallback to legacy V1 `META-INF` entries). Without unpacking, invalidating signatures, or recompiling, it generates dozens or hundreds of channel-specific APKs in milliseconds and delivers full compatibility across all mainstream Android devices running **Android 5.0 through Android 17 (API 21–37)**.

---

## 1. Architectural Background & Android Ecosystem Analysis

### 1.1 Android OS Version Distribution (Late-2026 Baseline)

| Android Version | Codename | API Level | Single-Version Share | Cumulative Coverage | Key System-Level Signing & Installation Constraints |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Android 17** | Cinnamon Bun | **37** | ~0.9% – 4.0% | ~4.0% | Continues mandatory V2+ signing and 16 KB page size enforcement |
| **Android 16** | Baklava | **36** | **25.4%** | ~26.3% | Google Play mandates `targetSdk >= 36` for new apps and updates |
| **Android 15** | Vanilla Ice Cream | **35** | **14.7%** | ~41.0% | Blocks installation if `targetSdk < 24`; introduces native **16 KB Page Size** devices |
| **Android 14** | Upside Down Cake | **34** | **15.3%** | ~56.3% | Stock OS blocks installation of legacy APKs with `targetSdk < 23` |
| **Android 13** | Tiramisu | **33** | **11.8%** | ~68.1% | Deprecates legacy integer-flag `PackageManager` query overloads |
| **Android 12 / 12L** | Snow Cone | **31 / 32** | ~9.6% | ~77.7% | Enforces explicit `android:exported` and stricter `StrictMode` disk I/O checks |
| **Android 11** | Red Velvet Cake | **30** | ~10.5% | **~88.2%** | **`targetSdk >= 30` strictly requires APK Signature Scheme v2 or v3+** |
| **Android 10** | Quince Tart | **29** | ~5.7% | ~93.9% | Officially deprecates `android.preference.PreferenceManager` |
| **Android 5.0 – 9.0** | Lollipop – Pie | **21 – 28** | ~6.1% | **>99.8%** | API 24 introduces Direct Boot; API 28 introduces `longVersionCode` |

### 1.2 Why Legacy `META-INF` Empty-File Injection Is Obsolete

First-generation multi-channel solutions injected an empty file (`META-INF/channel_{name}`) into a signed APK to avoid re-signing, requiring `v2SigningEnabled false` in Gradle (retaining only V1 JAR signing). Against the modern Android platform, that approach suffers from three fatal flaws:

1. **Incompatible with V2 / V3 / V3.1 Full-File Digest Protection (Impacts >88.2% of Devices)**:
   Starting with Android 11 (API 30), any APK targeting `targetSdk >= 30` must be signed with APK Signature Scheme v2 or higher; V1-only APKs are rejected at install time on Android 11–17 with `INSTALL_PARSE_FAILED_NO_CERTIFICATES`. Once V2/V3 signing is enabled, both the ZIP Entries section and the Central Directory are protected by whole-file chunked cryptographic digests—mutating `META-INF/` immediately corrupts signature integrity.
2. **Low `targetSdkVersion` Blocked by the OS Package Installer (Impacts >56.3% of Devices)**:
   Android 14+ blocks legacy APKs targeting `targetSdk < 23` (raised to `< 24` on Android 15+).
3. **Client-Side Legacy Java Reliability & Compatibility Hazards**:
   Legacy `ChannelUtil.java` implementations rely on deprecated APIs (`PreferenceManager`, `PackageInfo.versionCode`), invoke synchronous `SharedPreferences.Editor.commit()` on the main thread (triggering UI jank and `StrictMode` violations), and crash when accessing credential-encrypted storage under Android 7.0+ **Direct Boot** before the user unlocks the device.

---

## 2. System Architecture

### 2.1 End-to-End Architecture

The system comprises two binary-compatible subsystems: a **Build-Time Lossless Injection Toolchain** (providing dual Kotlin JVM CLI and zero-dependency Python 3 engines with 100% wire-protocol parity) and a **Client-Side Runtime Resolution SDK** (pure Kotlin with zero third-party dependencies):

```mermaid
flowchart TB
    subgraph Inputs["Build Inputs"]
        APK["Signed Base APK (base.apk)<br/>Supports V1 / V2 / V3 / V3.1 Signatures"]
        CFG["Channel Configuration (info/channels.txt)<br/>Primary Channel + Optional key=value Extras"]
    end

    subgraph BuildChain["Build Time: Dual-Engine Lossless Packager"]
        KT_CLI[":channel-builder (Kotlin JVM CLI)<br/>channel-builder-all.jar"]
        PY_CLI["AndroidChannelBuild.py<br/>Cross-Platform Zero-Dependency Python 3 CLI"]
        DETECT{"APK Signing Block with<br/>V2/V3/V3.1 Signature Present?"}
        V2_INJECT["V2/V3 Signing Block Lossless Injector<br/>1. Write UTF-8 JSON payload (ID=0x71777777)<br/>2. Recompute 4096B padding (ID=0x42726577)<br/>3. Update Central Directory offset in EOCD"]
        V1_FALLBACK["V1 Legacy Fallback Engine<br/>Append empty META-INF/channel_xxx entry"]
    end

    subgraph Outputs["Multi-Channel Artifacts"]
        OUT_APKS["Signed Channel APKs (output_*/apk-CHANNEL.apk)<br/>100% Verified by Official apksigner"]
    end

    subgraph RuntimeSDK["Client Runtime: :channel-sdk (Kotlin, API 21–37)"]
        ENTRY["ChannelUtil.getChannel(context)<br/>ChannelUtil.getChannelInfo(context)"]
        L1["L1 In-Memory Cache (@Volatile)<br/>Nanosecond Lock-Free Fast Path"]
        L2["L2 SharedPreferences Cache<br/>Bound to longVersionCode Auto-Invalidation<br/>Direct Boot Safe Bypass + Async apply()"]
        L3_V2["L3-A Signing Block Random-Access Parser<br/>RandomAccessFile Seek to 0x71777777 (< 1 ms)"]
        L3_V1["L3-B V1 META-INF Fallback Parser<br/>Scan META-INF/channel_* Entries"]
        L3_META["L3-C AndroidManifest meta-data Fallback<br/>Supports APP_CHANNEL / UMENG_CHANNEL"]
    end

    APK --> KT_CLI & PY_CLI
    CFG --> KT_CLI & PY_CLI
    KT_CLI & PY_CLI --> DETECT
    DETECT -- "Yes (Modern Mainstream APK)" --> V2_INJECT
    DETECT -- "No (Legacy V1-Only APK)" --> V1_FALLBACK
    V2_INJECT & V1_FALLBACK --> OUT_APKS

    OUT_APKS -. "Install & Launch" .-> L3_V2 & L3_V1
    ENTRY --> L1
    L1 -- "Cache Miss" --> L2
    L2 -- "Miss / App Upgrade / Direct Boot" --> L3_V2
    L3_V2 -- "No Signing Block Channel" --> L3_V1
    L3_V1 -- "Local IDE Debug Build" --> L3_META
```

### 2.2 APK Binary Layout & 4096-Byte Signing Block Alignment

Per the official Android APK Signature Scheme v2/v3 specification, cryptographic digests protect **Section 1 (Contents of ZIP Entries)**, **Section 3 (ZIP Central Directory)**, and **Section 4 (ZIP EOCD, with its Central Directory offset normalized to the Signing Block start offset during verification)**. **Section 2 (APK Signing Block)** is an extensible container of `ID-Value` pairs ignored by signature verification for unknown IDs:

```mermaid
flowchart LR
    subgraph S1["Section 1: ZIP Entries"]
        Z1["classes.dex / resources.arsc / lib/*.so<br/>Byte Offset 0 .. signingBlockOffset<br/>[Unmodified / Zero Byte Shift]<br/>Preserves 4B & 16 KB Page Size Alignment"]
    end

    subgraph S2["Section 2: APK Signing Block (Total Size Aligned to 4096B Multiples)"]
        H["uint64 size_of_block (Header)"]
        P_SIG["Original Signature Blocks (Bit-Exact)<br/>0x7109871a (V2)<br/>0xf05368c0 (V3)<br/>0x1b93ad61 (V3.1)"]
        P_CH["Custom Channel Block<br/>ID = 0x71777777<br/>UTF-8 JSON Payload"]
        P_PAD["Verity Alignment Padding Block<br/>ID = 0x42726577<br/>Recomputed to 4096B Multiple"]
        F["uint64 size_of_block (Footer)<br/>+ 16B Magic 'APK Sig Block 42'"]
    end

    subgraph S3["Section 3: Central Directory"]
        CD["ZIP Central Directory<br/>[Zero Content Byte Mutation]"]
    end

    subgraph S4["Section 4: ZIP EOCD"]
        EOCD["End of Central Directory<br/>Updates Only uint32 CD Offset at +16<br/>Supports up to 65535B ZIP Comment"]
    end

    S1 --> S2 --> S3 --> S4
    H --> P_SIG --> P_CH --> P_PAD --> F
```

**Key Architectural Guarantees**:
- **Zero-Shift Preservation of 16 KB Page Size**: Because every ZIP entry resides ahead of the `APK Signing Block`, injecting a channel block never shifts the file offset of `resources.arsc` (uncompressed 4-byte alignment required on Android 11+) or uncompressed native `.so` shared libraries (16 KB page alignment enforced on Android 15/16+).
- **Cross-Page Safe 4096-Byte Alignment**: Android's `apksigner` uses `VERITY_PADDING_BLOCK_ID (0x42726577)` to align the total Signing Block size to a multiple of 4096 bytes. After inserting the channel block, this framework recalculates the exact padding required; if fewer than 12 bytes (the minimum `ID-Value` pair header size: 8-byte length + 4-byte ID) remain before the next 4096-byte boundary, it automatically advances by `+ 4096` bytes to guarantee strict compliance with AOSP `libziparchive` and `apksigner`.

### 2.3 Client Runtime Resolution Sequence

```mermaid
sequenceDiagram
    autonumber
    participant App as Host App (Kotlin / Java)
    participant Util as ChannelUtil
    participant SP as SharedPreferences (Version-Bound)
    participant Parser as ApkChannelParser
    participant APK as base.apk / split.apk

    App->>Util: getChannel(context, "DEFAULT")
    alt L1 In-Memory Cache Hit
        Util-->>App: Return cachedInfo.channel immediately
    else L1 Cache Miss (Double-Checked Locking)
        Util->>Util: Check UserManager.isUserUnlocked (Direct Boot guard)
        Util->>SP: Read channel_payload & channel_version
        alt Cached Version Matches Current longVersionCode
            SP-->>Util: Return cached payload
            Util-->>App: Populate L1 and return channel
        else First Launch / In-Place Upgrade / Direct Boot Locked State
            Util->>Parser: readFromApk(sourceDir)
            Parser->>APK: RandomAccessFile backward scan EOCD -> Signing Block
            alt Channel Block (ID=0x71777777) Found
                APK-->>Parser: Read UTF-8 JSON payload (skips large certificate blocks)
            else No Signing Block Channel (Fallback to V1)
                Parser->>APK: Scan META-INF/channel_* via ZipFile
            end
            Parser-->>Util: Return ChannelInfo (or fallback to Manifest meta-data)
            opt User Unlocked (Credential Storage Available)
                Util->>SP: Async editor.apply() payload + longVersionCode
            end
            Util-->>App: Populate L1 and return channel (or "DEFAULT" on failure)
        end
    end
```

---

## 3. Project Module Structure

```text
AndroidMultiChannelBuild/
├── settings.gradle.kts                 # Multi-module Gradle settings (:channel-sdk, :channel-builder, :app)
├── build.gradle.kts                    # Root build configuration (AGP 9.0 + Kotlin)
├── channel-sdk/                        # [Android Library] Client runtime resolution SDK (minSdk=21, compileSdk=36)
│   ├── consumer-rules.pro              # Bundled R8/ProGuard consumer keep rules exported with AAR
│   └── src/
│       ├── main/kotlin/com/pwrd/util/
│       │   ├── ChannelUtil.kt                # Unified public facade (3-tier cache, API 21–37, 100% Java-compatible)
│       │   ├── ApkChannelParser.kt           # APK Signing Block random-access reader + V1 META-INF fallback parser
│       │   ├── ChannelPayloadCodec.kt        # Zero-dependency RFC 8259 flat JSON encoder/decoder
│       │   ├── ChannelBlockConstants.kt      # APK Signing Block magic bytes, block IDs, and ZIP constants
│       │   └── ChannelInfo.kt                # Immutable channel data model (primary channel + extra key-value map)
│       └── test/kotlin/com/pwrd/util/
│           └── ApkChannelParserTest.kt       # Unit tests for SDK wire protocol and edge cases
├── channel-builder/                    # [Kotlin JVM CLI] Command-line multi-channel packager & verifier
│   └── src/
│       ├── main/kotlin/com/pwrd/builder/
│       │   ├── ApkSigningBlockWriter.kt      # Lossless V2/V3 block injector + 4096B padding + V1 auto-fallback
│       │   └── ChannelBuilderCli.kt          # CLI argument parser, batch builder, and --verify inspector
│       └── test/kotlin/com/pwrd/builder/
│           └── ApkSigningBlockWriterTest.kt  # Unit tests for idempotency, 4096B boundary padding, and ZIP comments
├── app/                                # [Android Sample App] Reference host app (minSdk=21, targetSdk=36, R8 + V1/V2/V3)
│   └── src/main/kotlin/com/pwrd/sample/
│       └── MainActivity.kt                   # Runtime channel inspection demo UI
├── info/
│   ├── channels.txt                    # Mainstream app store channel list (supports comments & key=value extras)
│   └── info.txt                        # Legacy placeholder file
├── AndroidChannelBuild.py              # Cross-platform Python 3 packaging CLI (100% protocol-compatible with Kotlin)
└── test.apk                            # Signed baseline test APK built from :app (targetSdk=36, V1+V2+V3+V3.1)
```

---

## 4. Quick Start Guide

### 4.1 Client SDK Integration (Seamless Kotlin & Java Interop)

Add a dependency on `:channel-sdk` (or copy the 5 zero-dependency Kotlin source files under `channel-sdk/src/main/kotlin/com/pwrd/util/` directly into your project):

```kotlin
// Kotlin usage
val channel = ChannelUtil.getChannel(context, defaultChannel = "OFFICIAL")
val extraMap = ChannelUtil.getExtraInfo(context) // Optional extras, e.g., mapOf("region" to "cn")

// Pass to your analytics SDK (Firebase Analytics, Umeng, in-house telemetry, etc.)
// UMConfigure.init(context, appKey, channel, UMConfigure.DEVICE_TYPE_PHONE, null)
```

```java
// Java usage (100% signature-compatible with legacy ChannelUtil.java)
String channel = ChannelUtil.getChannel(this);
String channelWithDefault = ChannelUtil.getChannel(this, "OFFICIAL");
```

> **Tip**: During local development when installing debug builds directly from Android Studio (without running the packaging script), `ChannelUtil` automatically falls back to `<meta-data android:name="APP_CHANNEL" android:value="DEV" />` (or `UMENG_CHANNEL`) in `AndroidManifest.xml`, and finally to `defaultChannel`.

### 4.2 Configure the Channel List (`info/channels.txt`)

Define one channel per line. Lines starting with `#` and blank lines are ignored. Optional comma-separated `key=value` metadata pairs can follow the channel identifier:

```text
# Standard distribution channels
GOOGLE_PLAY
HUAWEI
HONOR
XIAOMI
OPPO
VIVO

# Channel with custom key=value metadata
YINGYONGBAO region=cn,campaign=spring_launch
```

### 4.3 Build the Signed Base APK

Enable **V1 + V2 + V3 signing** as usual in your host app's Gradle configuration (**never** disable `v2SigningEnabled` as required by obsolete V1-only tools—Android 11–17 enforces V2+ signatures):

```kotlin
signingConfigs {
    create("release") {
        // Configure your production keystore ...
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
    }
}
```

### 4.4 Generate Multi-Channel APKs (Choose Either Engine)

#### Option A: Kotlin JVM CLI Packager & Verifier

```bash
# 1. Run batch packaging directly via Gradle (defaults to output_<apk_name>/)
./gradlew :channel-builder:run --args="--input test.apk --channels info/channels.txt --output output_test"

# 2. Or build a standalone executable fat JAR for any CI/CD runner
./gradlew :channel-builder:fatJar
java -jar channel-builder/build/libs/channel-builder-all.jar --input test.apk --channels info/channels.txt

# 3. Batch-inspect and verify injected channel payloads across all output APKs
java -jar channel-builder/build/libs/channel-builder-all.jar --verify output_test
```

#### Option B: Zero-Dependency Python 3 Script

Requires only the Python 3 standard library (zero `pip` packages) and produces byte-level protocol-identical APKs to the Kotlin CLI:

```bash
# Scan all .apk files in the current directory and output to output_<apk_name>/ using info/channels.txt
python3 AndroidChannelBuild.py

# Explicitly specify input APK, channel configuration, and output directory
python3 AndroidChannelBuild.py --input test.apk --channels info/channels.txt --output output_test

# Verify generated channel APKs
python3 AndroidChannelBuild.py --verify output_test
```

### 4.5 Verify Signature Integrity with Official `apksigner`

```bash
apksigner verify -v output_test/test-XIAOMI.apk
```

Expected output (`v1`, `v2`, and `v3` schemes all remain `true`, and `v3.1` is `true` whenever key rotation targets are configured):

```text
Verifies
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): false
```

---

## 5. Android Device & Platform Compatibility Matrix

| Compatibility Dimension | Target OS Versions | Architectural Safeguard |
| :--- | :--- | :--- |
| **APK Signature Scheme v2 / v3 / v3.1** | Android 7.0 – Android 17 (API 24 – 37) | Lossless injection via custom APK Signing Block (`0x71777777`) without altering ZIP entry or Central Directory digests |
| **Legacy V1 JAR Signing Compatibility** | Android 5.0 – Android 6.0 (API 21 – 23) & Legacy APKs | Preserves existing V1 signatures intact; automatically falls back to `META-INF/channel_*` for V1-only APKs lacking a Signing Block |
| **16 KB Page Size Alignment** | Android 15 – Android 17+ (API 35 – 37+) | Zero byte shift across Section 1 ZIP Entries plus recomputed `0x42726577` padding to preserve 4096-byte Signing Block alignment |
| **Modern Target SDK Enforcement** | Android 14 – Android 17 (API 34 – 37) | Upgraded `compileSdk` and `targetSdk` to **API 36 (Android 16)**, preventing OS install blocks on legacy targets |
| **Modern `PackageManager` APIs** | Android 9 / Android 13+ (API 28 / 33+) | Adopts `PackageInfo.longVersionCode` and API 33 typed `PackageInfoFlags` / `ApplicationInfoFlags` |
| **Direct Boot Mode Resilience** | Android 7.0+ (API 24+) | Checks `UserManager.isUserUnlocked` and guards credential storage access, reading directly from the APK while locked |
| **Split APKs / App Bundle Paths** | Android 5.0+ (API 21+) | Iterates across both `applicationInfo.sourceDir` and `splitSourceDirs` |
| **StrictMode & R8 Shrinking Safety** | All Versions (API 21 – 37) | Replaces blocking `commit()` with async `SharedPreferences.Editor.apply()`; ships `consumer-rules.pro` automatically inside the AAR |

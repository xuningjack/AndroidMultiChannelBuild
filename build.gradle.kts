plugins {
    // AGP 9 内置 Kotlin 支持，并会把 Kotlin Gradle Plugin 带入构建 classpath，
    // 因此 :channel-builder 可直接使用 org.jetbrains.kotlin.jvm 插件而无需单独声明版本。
    id("com.android.application") version "9.0.1" apply false
    id("com.android.library") version "9.0.1" apply false
}

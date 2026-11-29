plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
    // 复用 channel-sdk 中纯 JVM 的协议实现（常量 / JSON 编解码 / 解析器），保证读写协议只有一份
    sourceSets.named("main") {
        kotlin.srcDir("../channel-sdk/src/main/kotlin")
        kotlin.exclude("**/ChannelUtil.kt")
    }
}

application {
    mainClass.set("com.pwrd.builder.ChannelBuilderCliKt")
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

tasks.register<Jar>("fatJar") {
    group = "build"
    description = "打包可直接 java -jar 运行的多渠道打包工具"
    archiveFileName.set("channel-builder-all.jar")
    manifest { attributes["Main-Class"] = "com.pwrd.builder.ChannelBuilderCliKt" }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

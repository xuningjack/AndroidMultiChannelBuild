plugins {
    id("com.android.application")
}

android {
    namespace = "com.pwrd.sample"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pwrd.sample"
        minSdk = 21
        targetSdk = 36
        versionCode = 100
        versionName = "2.0.0"
    }

    signingConfigs {
        create("release") {
            // 仅用于演示的示例证书，正式项目请替换为自己的签名配置
            storeFile = file("sample-signing.jks")
            storePassword = "android123"
            keyAlias = "sample"
            keyPassword = "android123"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":channel-sdk"))
}

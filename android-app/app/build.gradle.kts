import java.util.Properties

plugins {
    id("com.android.application")
    // Android Gradle Plugin 9 自带 Kotlin 支持，再单独应用一次会撞名。
}

// 版本跟着服务端走（仓库根的 VERSION），这样应用商店与「设置 → 关于」对得上。
val release: String = rootProject.file("../VERSION").readText().trim()
val parts = release.split('.').map { it.toInt() }
require(parts.size == 3 && parts.all { it in 0..99 }) { "VERSION must read like 1.6.0" }
val base = parts[0] * 10_000 + parts[1] * 100 + parts[2]

// 签名留在 .private，不进 Git。没有它就出未签名包，脚本会拒绝发布。
val keyFile = rootProject.file("../.private/trackferry-app.properties")
val key = Properties().apply { if (keyFile.isFile) keyFile.inputStream().use(::load) }

android {
    namespace = "com.trackferry.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.trackferry.app"
        minSdk = 23
        targetSdk = 36
        versionCode = base
        versionName = release
    }

    signingConfigs {
        if (keyFile.isFile) create("release") {
            storeFile = keyFile.parentFile.resolve(key.getProperty("storeFile"))
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keyFile.isFile) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    // 不再用 TWA：它要服务端配合 assetlinks 才会免掉顶栏，而这一步不该写进镜像。
    // 直接用系统的 Chrome WebView，同样没有工具栏，还省掉那层依赖。
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
}

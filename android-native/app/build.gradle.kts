import java.util.Properties

plugins {
    id("com.android.application") version "9.0.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

val release: String = rootProject.file("../VERSION").readText().trim()
val parts = release.split('.').map { it.toInt() }
require(parts.size == 3 && parts.all { it in 0..99 }) { "VERSION must read like 1.6.0" }
val base = parts[0] * 10_000 + parts[1] * 100 + parts[2]
val keyFile = rootProject.file("../.private/trackferry-app.properties")
val key = Properties().apply { if (keyFile.isFile) keyFile.inputStream().use(::load) }

val nativeRoot = rootProject.file("../native-core")
val nativeLibraries = file("src/main/jniLibs")
val buildReleaseCore = tasks.register<Exec>("buildReleaseCore") {
    workingDir(nativeRoot)
    inputs.files(nativeRoot.resolve("Cargo.toml"), nativeRoot.resolve("Cargo.lock"),
        rootProject.file("../internal/names/t2s.txt"), rootProject.file("../internal/update/release-public-key.txt"))
    inputs.dir(nativeRoot.resolve("crates"))
    outputs.files(listOf("arm64-v8a", "armeabi-v7a").map { nativeLibraries.resolve("$it/libtf_core.so") })
    val local = rootProject.file("local.properties")
    if (local.isFile && System.getenv("ANDROID_HOME").isNullOrBlank()) {
        val sdk = Properties().apply { local.inputStream().use(::load) }.getProperty("sdk.dir")
        if (!sdk.isNullOrBlank()) environment("ANDROID_HOME", sdk)
    }
    commandLine("cargo", "ndk", "-P", "26", "-t", "aarch64-linux-android", "-t", "armv7-linux-androideabi",
        "-o", nativeLibraries.absolutePath, "build", "--profile", "android", "--locked", "-p", "tf-core")
}

tasks.matching { it.name == "mergeReleaseJniLibFolders" }.configureEach { dependsOn(buildReleaseCore) }

android {
    namespace = "com.trackferry.nativeapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.trackferry.app"
        minSdk = 26
        targetSdk = 36
        versionCode = base * 10
        versionName = release
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            // x86_64 只给模拟器用，正式包只带真机的两种芯片
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // 原生库在 APK 里压缩存放，安装时再解出来，换更小的下载包
        jniLibs { useLegacyPackaging = true }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("trackferry.test.jvm", "true")
            providers.gradleProperty("trackferryNativeTestLibrary").orNull?.let { path ->
                it.systemProperty("trackferry.test.nativeLibrary", path)
                it.inputs.file(path)
                it.reports.junitXml.outputLocation.set(layout.buildDirectory.dir("native-contract/${it.name}/xml"))
                it.reports.html.outputLocation.set(layout.buildDirectory.dir("native-contract/${it.name}/html"))
                it.binaryResultsDirectory.set(layout.buildDirectory.dir("native-contract/${it.name}/binary"))
            }
            it.inputs.dir(rootProject.file("../native-core/testdata"))
            it.systemProperty("trackferry.policy.fixtures", rootProject.file("../native-core/testdata/policy_cases.json").absolutePath)
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.media3:media3-session:1.9.4")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.4")
    implementation("androidx.media3:media3-common:1.9.4")

    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance:1.1.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("dev.chrisbanes.haze:haze:1.5.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

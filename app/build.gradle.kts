plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 确定性签名：仓库内的 qingyu-debug.p12 与 0.1.0 调试包使用的是同一把 debug key
// （alias=androiddebugkey / storepass=android），因此 R8 Release 包可以直接覆盖安装 0.1.0 debug，
// 且 CI 每次构建的签名一致，后续版本可原地升级。
val releaseKeystoreFile = rootProject.file("keystore/qingyu-debug.p12")
val hasReleaseKeystore = releaseKeystoreFile.exists()

android {
    namespace = "cc.tanin.qingyu"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "cc.tanin.qingyu"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "0.3.12"

        vectorDrawables {
            useSupportLibrary = true
        }

        // 内置 mihomo 真内核只提供 arm64-v8a（libmihomo.so 由 CI 从 MetaCubeX/mihomo 下载后解压到 jniLibs/arm64-v8a/）
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = releaseKeystoreFile
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // R8 代码压缩 + 资源压缩：去掉未使用的 Compose / Material / OkHttp 代码与资源，安装包更小、启动与滚动更快。
            isMinifyEnabled = true
            isShrinkResources = true
            // 仓库 keystore 缺失时回落到 AGP 默认 debug 签名，保证 release 包始终已签名、可直接安装。
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // legacy packaging：libmihomo.so 以可执行文件形式解压到 applicationInfo.nativeLibraryDir/libmihomo.so
        // （Android 10+ 只有 APK 解压出的 nativeLibraryDir 允许 execve，应用私有目录不允许）
        jniLibs {
            useLegacyPackaging = true
            // Go 二进制已 strip 且必须是可执行 ELF（PIE），跳过 AGP 的调试符号裁剪
            keepDebugSymbols += "**/libmihomo.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

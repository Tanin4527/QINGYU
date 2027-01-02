plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release 签名（SIGN-43 工程化改造，不生成 / 不提交任何新私钥）：
// 1) 正式签名：环境变量 QINGYU_KEYSTORE_PATH / QINGYU_KEYSTORE_PASSWORD /
//    QINGYU_KEY_ALIAS / QINGYU_KEY_PASSWORD 四个齐备、且 QINGYU_KEYSTORE_PATH
//    指向的文件真实存在（isFile）时，release signingConfig
//    使用外部 keystore（路径可为绝对路径，或相对仓库根的路径；keystore 文件本身
//    必须放在仓库外，由本地环境或 GitHub Actions Secrets 在构建时注入）。
// 2) 兼容过渡期回落：任一环境变量缺失、或路径写错 / 文件不存在时，回落到仓库内公开的 debug key
//    （keystore/qingyu-debug.p12，alias=androiddebugkey / storepass=android，与
//    0.1.0 调试包同一把），并打印明确的 Gradle warning，不破坏现有 CI 与热修；
//    正式发包前必须确认构建日志里没有这条回落 warning（见 CONTRIBUTING.md）。
val externalKeystorePath = System.getenv("QINGYU_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val externalKeystorePassword = System.getenv("QINGYU_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val externalKeyAlias = System.getenv("QINGYU_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val externalKeyPassword = System.getenv("QINGYU_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val missingExternalSigningEnv = listOfNotNull(
    "QINGYU_KEYSTORE_PATH".takeIf { externalKeystorePath == null },
    "QINGYU_KEYSTORE_PASSWORD".takeIf { externalKeystorePassword == null },
    "QINGYU_KEY_ALIAS".takeIf { externalKeyAlias == null },
    "QINGYU_KEY_PASSWORD".takeIf { externalKeyPassword == null },
)
// rootProject.file 对绝对路径原样使用、相对路径按仓库根解析。
val externalKeystoreFile = externalKeystorePath?.let { path -> rootProject.file(path) }
// SIGN-47：四个环境变量齐备但路径写错 / 文件不存在时，不能仍走 release
// signingConfig 直到打包阶段才报错；文件必须是真实存在的普通文件才算可用。
val hasExternalReleaseKeystore =
    missingExternalSigningEnv.isEmpty() && externalKeystoreFile?.isFile == true
val debugKeystoreFile = rootProject.file("keystore/qingyu-debug.p12")
val hasDebugKeystore = debugKeystoreFile.exists()
// release signingConfig 是否可用：外部正式 keystore 或仓库 debug key 任一可用。
// 变量名 hasReleaseKeystore 为 tools/sanity_check.py 的硬性断言字面量，勿改名。
val hasReleaseKeystore = hasExternalReleaseKeystore || hasDebugKeystore
if (hasExternalReleaseKeystore) {
    logger.lifecycle("[qingyu] Release 签名：已启用外部 keystore（QINGYU_KEYSTORE_* 环境变量齐备且 keystore 文件存在）。")
} else if (missingExternalSigningEnv.isEmpty()) {
    // 环境变量齐备但文件校验未通过：明确指出路径问题，避免误以为已正式签名。
    logger.warn(
        "[qingyu] WARNING: QINGYU_KEYSTORE_* 环境变量齐备，但 QINGYU_KEYSTORE_PATH " +
            "指向的文件不存在或不是普通文件（${externalKeystoreFile?.path}），" +
            "过渡期回落仓库 debug key 签名；正式发包请修正路径后重打。",
    )
} else {
    logger.warn(
        "[qingyu] WARNING: Release 签名未配置完整的外部 keystore 环境变量" +
            "（缺失: ${missingExternalSigningEnv.joinToString(", ")}），" +
            "过渡期回落仓库 debug key 签名；正式发包请按 CONTRIBUTING.md 配置四个环境变量后重打。",
    )
}

android {
    namespace = "cc.tanin.qingyu"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "cc.tanin.qingyu"
        applicationIdSuffix = ".beta"
        minSdk = 26
        targetSdk = 35
        versionCode = 50
        versionName = "0.4.0-beta4"
        // 预览版内置更新通道（Beta 共存包专用）：只查询 v0.4.0-preview.uiN Pre-release，
        // 绝不请求正式版 releases/latest；发下一版预览时只需把 BETA_PREVIEW_TAG 改成新的 uiN。
        buildConfigField("String", "UPDATE_CHANNEL", "\"beta\"")
        buildConfigField("String", "BETA_PREVIEW_TAG", "\"v0.4.0-preview.ui6\"")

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
            if (hasExternalReleaseKeystore) {
                // 正式签名：口令只来自环境变量，绝不写死 / 提交到仓库。
                storeFile = externalKeystoreFile
                storePassword = externalKeystorePassword
                keyAlias = externalKeyAlias
                keyPassword = externalKeyPassword
            } else if (hasDebugKeystore) {
                // 过渡期回落：仓库内公开 debug key（非机密，仅保证 CI 确定性签名）。
                storeFile = debugKeystoreFile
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
            // 外部正式 keystore 或仓库 debug keystore 任一可用时用 release 配置；
            // 两者都缺失时回落到 AGP 默认 debug 签名，保证 release 包始终已签名、可直接安装。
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
    // UI-157：真毛玻璃背景模糊（Haze）；版本见 gradle/libs.versions.toml 的兼容说明。
    implementation(libs.chrisbanes.haze)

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

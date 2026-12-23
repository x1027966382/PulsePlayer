plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.pulse.player"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        applicationId = "com.pulse.player"
        minSdk = 26 // libmpv 软解兜底要求 API 26+
        targetSdk = 34
        versionCode = 29
        versionName = "4.1.1"
        // libmpv 只带 arm64
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // 固定签名：密钥文件由 CI 从 ci-keystore.p12.b64（密码加密的 PKCS12，可公开）
    // 解码到仓库根目录，密码只从 Secrets 环境变量读取，不写死在仓库。
    // 没有密钥文件时 release 回退 debug 签名，保证本地能构建（不可覆盖正式版）；
    // CI 环境缺密钥直接报错，避免发出 debug 签名的包。
    val ciKeystorePath = System.getenv("CI_KEYSTORE_PATH")
    val ciKeystoreFile = when {
        ciKeystorePath != null && rootProject.file(ciKeystorePath).exists() -> rootProject.file(ciKeystorePath)
        ciKeystorePath != null && file(ciKeystorePath).exists() -> file(ciKeystorePath)
        ciKeystorePath != null -> throw GradleException("CI_KEYSTORE_PATH=$ciKeystorePath not found (checked repo root and app/)")
        rootProject.file("ci-release.keystore").exists() -> rootProject.file("ci-release.keystore")
        else -> file("ci-release.keystore")
    }
    signingConfigs {
        create("ciRelease") {
            storeFile = ciKeystoreFile
            storeType = "PKCS12"
            storePassword = System.getenv("CI_KEYSTORE_PASSWORD") ?: ""
            keyAlias = System.getenv("CI_KEY_ALIAS") ?: "pulseplayer"
            keyPassword = System.getenv("CI_KEY_PASSWORD") ?: ""
        }
    }

    buildTypes {
        release {
            signingConfig = when {
                ciKeystoreFile.exists() -> signingConfigs.getByName("ciRelease")
                System.getenv("CI") == "true" -> throw GradleException("CI signing keystore missing: ${ciKeystoreFile.absolutePath}")
                else -> signingConfigs.getByName("debug")
            }
            // R8 混淆+资源收缩；规则见 proguard-rules.pro（jcifs/libmpv/
            // Tink 等反射/JNI 依赖保守 keep）。开启后需真机回归：
            // SMB 连接、WebDAV Basic/Digest、软解播放、加密存储读服务器配置
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        // jcifs-ng 用到了 java.time / java.util.Base64 等 API 26+ 的类，靠脱糖补齐
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        // Compose 迁移完成（阶段4）：全部页面 Compose，无 XML 布局/ViewBinding
        compose = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/versions/**"
            )
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")

    // Compose（MuMusic 已验证组合）：BOM 统一版本，不引入 material-icons-extended，
    // 图标复用现有 ic_*.xml 向量图 painterResource
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Media3：播放内核 + 视频渲染控件 + OkHttp 数据源
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")

    // WebDAV 走 OkHttp（PROPFIND 列目录 + Range 播放）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // SMB2/3 客户端（纯 Java，可流式 seek）
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    implementation("org.slf4j:slf4j-nop:1.7.36")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // libmpv 软解兜底（VP6F/Sorenson/RMVB 等硬解不支持的编码）。
    // NextLib/Jellyfin 的 FFmpeg 扩展都没有 VP6 解码器，只有完整 libmpv 能播。
    // AAR 为 GPL-3.0-or-later（FFmpeg GPL 组件），仓库公开需留意许可证义务。
    implementation("io.github.midasvo:libmpv:1.5.1")

    // 服务器密码加密存储（EncryptedSharedPreferences，Keystore 托管主密钥）
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    testImplementation("junit:junit:4.13.2")
}

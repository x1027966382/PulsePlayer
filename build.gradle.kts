// 根构建脚本：只声明插件版本，具体配置在 app/build.gradle.kts
plugins {
    id("com.android.application") version "9.1.1" apply false
    // AGP 9 内置 Kotlin 2.2.10，不再声明 org.jetbrains.kotlin.android
    // Compose 编译器插件版本需与 AGP 9.1.1 内置的 Kotlin 2.2.10 对齐（MuMusic 已验证组合）
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}

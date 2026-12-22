// 根构建脚本：只声明插件版本，具体配置在 app/build.gradle.kts
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.10" // libmpv AAR 元数据 mv2.2，1.9.24 读不了 apply false
}

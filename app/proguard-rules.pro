# R8 规则（release 已开启 minify + shrinkResources）。
# 原则：反射/JNI/协议栈类依赖不确定就保守 keep 并注明原因，宁可包大一点；
# Compose / AppCompat / Material / OkHttp / Media3 的 AAR 自带 consumer
# rules 覆盖其内部需求，这里只补本项目特有的部分。

# 保留签名/注解/行号：DebugLog 堆栈可读，泛型签名供反射型库使用
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# 枚举 values()/valueOf() 可能被反射调用（ServerType 等），保守保留
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# jcifs-ng（SMB）：反射与原生协议栈，整体保留最稳
-keep class jcifs.** { *; }
-dontwarn jcifs.**

# BouncyCastle（jcifs-ng 加密依赖）：Security Provider 按类名反射注册
# （MD4 等 SMB 摘要），被混淆/裁剪会直接连不上 SMB，整体保留
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# SLF4J：jcifs 日志门面，按类名绑定实现，整体保留
-keep class org.slf4j.** { *; }
-dontwarn org.slf4j.**

# libmpv（软解兜底）：JNI native 方法 + 原生层回调 Java 方法，
# 混淆改名即崩，整体保留
-keep class dev.jdtech.mpv.** { *; }
-dontwarn dev.jdtech.mpv.**

# EncryptedSharedPreferences / Tink（服务器密码加密存储）：Tink 按注册表
# 反射实例化原语，裁剪后读不出已存服务器配置，保守整体保留
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# Media3：consumer rules 本已覆盖，另有 DefaultRenderersFactory 按类名
# 加载渲染器扩展的路径，保守整体保留（播放是核心功能，不赌）
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# OkHttp / Okio：consumer rules 已覆盖，仅补官方建议的 dontwarn
# （平台可选依赖在 Android 上不存在）
-dontwarn okhttp3.**
-dontwarn okhttp3.internal.platform.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Compose：AAR consumer rules 已覆盖（runtime 不反射应用类），
# 无需额外 keep；如真机出现重组/保存状态异常再在此补规则

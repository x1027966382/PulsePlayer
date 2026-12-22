# release 构建若开启 R8，需要以下规则

# jcifs-ng（SMB）：反射与原生协议栈，整体保留最稳
-keep class jcifs.** { *; }
-dontwarn jcifs.**

# SLF4J
-keep class org.slf4j.** { *; }
-dontwarn org.slf4j.**

# OkHttp / Okio / BouncyCastle（jcifs-ng 的加密依赖）
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Media3
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

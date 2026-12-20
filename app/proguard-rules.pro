# ProGuard rules for FocusGuard

# OkHttp / Compose / coroutines 自带上架 AAR 的 consumer rules，不需要整包 keep
# （整包 keep 会让 R8 无法混淆/裁剪，等于没加固；此前它们把这几块全放行了）
-dontwarn okhttp3.**
-dontwarn org.conscrypt.**

# Shizuku / Dhizuku / HiddenApiBypass：服务端类名通过 Class.forName 反射调用，
# 混淆后类名对不上会导致增强功能静默失效（禁调试、冻结、隐藏）。
-keep class moe.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class com.rosan.dhizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn moe.shizuku.**
-dontwarn rikka.shizuku.**
-dontwarn com.rosan.dhizuku.**
-dontwarn org.lsposed.hiddenapibypass.**

# WorkManager 通过反射实例化 Worker（按类名 + 构造器），保留我们的 Worker
-keep class com.focusguard.app.service.GuardWatchdogWorker { *; }

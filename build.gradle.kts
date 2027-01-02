plugins {
    id("com.android.application") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}

// 守护端 APK 构建后作为主软件内置离线安装包（assets/guardian-release.apk，不提交二进制到源码）。
// 主软件安装入口优先读取 assets 离线安装，GitHub 直链只作为 asset 缺失时的兜底。
val guardianAssetsDir = rootProject.layout.buildDirectory.dir("generated/guardianAssets")
val syncGuardianApk = tasks.register<Copy>("syncGuardianApk") {
    group = "build"
    description = "把 :guardian:assembleRelease 的 guardian-release.apk 同步到主软件 generated assets"
    dependsOn(":guardian:assembleRelease")
    from(project(":guardian").layout.buildDirectory.dir("outputs/apk/release")) {
        include("guardian-release.apk")
    }
    into(guardianAssetsDir.get().asFile)
}

project(":app") {
    val appProject = this
    plugins.withId("com.android.application") {
        val android = appProject.extensions
            .findByType(com.android.build.gradle.BaseExtension::class.java)
        if (android != null) {
            android.sourceSets.getByName("main").assets.srcDir(guardianAssetsDir.get().asFile)
        }
        appProject.tasks.configureEach {
            if ((name.startsWith("merge") && name.endsWith("Assets")) || name == "preBuild") {
                dependsOn(syncGuardianApk)
            }
        }
    }
}

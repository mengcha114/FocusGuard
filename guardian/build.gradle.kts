plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.focusguard.app.guardian"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.focusguard.app.guardian"
        minSdk = 26
        targetSdk = 34
        // 与主软件共用版本号：CI 发布的 GitHub Release tag（vX.Y.Z）与 ci-latest 标题
        // 里都是主软件版本；守护端跟随主软件版本，更新比较才能直接对上。
        // 这里在配置期读取 app/build.gradle.kts（由维护者改版本号，无需改本文件）。
        val appGradle = rootProject.file("app/build.gradle.kts").readText()
        val appVersionName = Regex("versionName\\s*=\\s*\"([^\"]+)\"")
            .find(appGradle)?.groupValues?.get(1) ?: "1.0.0"
        val appVersionCode = Regex("versionCode\\s*=\\s*(\\d+)")
            .find(appGradle)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        versionName = appVersionName
        versionCode = appVersionCode
    }

    // 与主软件共用同一签名证书：GuardianBridgeReceiver 的签名权限依赖两者同签名
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/focusguard-release.p12")
            storeType = "PKCS12"
            storePassword = System.getenv("FOCUSGUARD_STORE_PASSWORD")
                ?: providers.gradleProperty("focusguardStorePassword").orNull ?: ""
            keyAlias = System.getenv("FOCUSGUARD_KEY_ALIAS")
                ?: providers.gradleProperty("focusguardKeyAlias").orNull ?: ""
            keyPassword = System.getenv("FOCUSGUARD_KEY_PASSWORD")
                ?: providers.gradleProperty("focusguardKeyPassword").orNull ?: ""
        }
    }

    buildTypes {
        release {
            // 含隐藏 API 反射（Dhizuku DPM 包装），不做混淆，避免反射/类名被裁剪
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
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
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.02.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Shizuku / Dhizuku（可选；未授权时自动降级为仅广播唤醒）
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("io.github.iamr0s:Dhizuku-API:2.5.4")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
}

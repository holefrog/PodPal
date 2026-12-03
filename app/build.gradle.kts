plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.airpods.monitor"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.airpods.monitor"
        minSdk = 31
        targetSdk = 35
        // 云端按 GitHub Actions 运行序号自动递增，保证每次出包版本号唯一且严格大于上一版
        val buildNum = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()
        versionCode = buildNum ?: 1
        versionName = if (buildNum != null) "1.0.$buildNum" else "1.0.local"
    }

    signingConfigs {
        getByName("debug") {
            // 显式指向仓根目录固定 keystore，避免云端 CI 忽略 ~/.android/debug.keystore
            val fixedKeystore = rootProject.file("debug.keystore")
            if (fixedKeystore.exists()) {
                storeFile = fixedKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

// CI passes the run number and commit so every APK says exactly which build it is.
val buildNumber = (System.getenv("YUE2_BUILD_NUMBER") ?: "0").toInt()
val gitSha = (System.getenv("YUE2_GIT_SHA") ?: "local").take(7)

android {
    namespace = "com.postcog.yue2.lab"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.postcog.yue2"
        minSdk = 28
        targetSdk = 36
        versionCode = 1 + buildNumber
        versionName = "0.1.0-build.$buildNumber+$gitSha"
        buildConfigField("int", "BUILD_NUMBER", "$buildNumber")
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("dev") {
            storeFile = rootProject.file("keystore/dev-debug.jks")
            storePassword = "yue2-dev-only"
            keyAlias = "yue2dev"
            keyPassword = "yue2-dev-only"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("dev")
        }
    }

    packaging {
        // Keep native libraries as real files in nativeLibraryDir: the Hexagon DSP loads its half of
        // ggml-hexagon (libggml-htp-v<arch>.so) by file path, which cannot point inside the APK.
        jniLibs.useLegacyPackaging = true
    }
    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":yue2-runtime"))
    implementation(libs.androidx.core)
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.postcog.yue2.runtime"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                // ggml at -O0 (the debug default) would be many times slower: always optimize the
                // native code, including in debug APKs.
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release")
            }
        }
        ndk {
            // Snapdragon phones only; the NPU path is arm64-only.
            abiFilters += "arm64-v8a"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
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
    api(project(":yue2-core"))
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

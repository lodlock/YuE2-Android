pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "YuE2-Android"

// Pure Kotlin/JVM: YuE2 protocol, ABC toolkit, lyrics checks, diagnostics model.
// No Android dependency, so it is unit-tested on any JVM and reusable from LODNARB.
include(":yue2-core")
// Android library: device/NPU probe, on-device diagnostics log, (later) the inference engine.
include(":yue2-runtime")
// Standalone test app that exercises the two libraries on a real phone.
include(":app")

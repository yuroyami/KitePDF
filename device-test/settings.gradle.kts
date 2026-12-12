// The Android device tests of KitePDF (#641). The Kotlin Toolchain has no device test task, so this
// Gradle build runs them on an emulator or a phone with `./gradlew connectedAndroidTest`. It resolves
// the KitePDF modules by their coordinates from Maven Local: run `./kotlin publish mavenLocal
// --non-transitive -m <module>` in the repository root first, for each module of build.gradle.kts.
pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
    // The Kotlin version of the source tree: settings.kotlin.version in ../common.module-template.yaml.
    val kotlinVersion = Regex("""(?m)^  kotlin:\s*\n(?:\s*#.*\n)*\s+version:\s*(\S+)""")
        .find(file("../common.module-template.yaml").readText())?.groupValues?.get(1)
        ?: error("no settings.kotlin.version in ../common.module-template.yaml")
    plugins {
        id("org.jetbrains.kotlin.plugin.compose") version kotlinVersion
        // It must know compileSdk 37.2. AGP 9 compiles Kotlin itself, so no Kotlin Android plugin is applied.
        id("com.android.library") version "9.5.1"
    }
}

dependencyResolutionManagement {
    repositories {
        // The KitePDF modules come from Maven Local only, so a module that the local publish left
        // out fails the build instead of coming from the last release on Maven Central. To test a
        // release, run with -PkitepdfRepo=central -PkitepdfVersion=<version>.
        if (providers.gradleProperty("kitepdfRepo").orNull != "central") {
            exclusiveContent {
                forRepository { mavenLocal() }
                filter { includeModuleByRegex("io\\.github\\.yuroyami", "kitepdf(-.*)?") }
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "kitepdf-device-test"

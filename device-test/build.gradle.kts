// The device tests render a page with AndroidPdfBitmapRenderer and play a clip through kitepdf-media,
// on the graphics stack and the audio output of a real device (#641).
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The version under test: -PkitepdfVersion=..., else the version the source tree is at
// (settings.publishing.version in ../library.module-template.yaml).
val kitepdfVersion: String = providers.gradleProperty("kitepdfVersion").orNull
    ?: Regex("""(?ms)^  publishing:.*?^    version:\s*(\S+)""")
        .find(file("../library.module-template.yaml").readText())?.groupValues?.get(1)
    ?: error("no settings.publishing.version in ../library.module-template.yaml")

// The versions the libraries are built with, from ../libs.versions.toml.
val catalog = file("../libs.versions.toml").readText()
fun catalogVersion(name: String): String =
    Regex("""(?m)^$name\s*=\s*"([^"]+)"""").find(catalog)?.groupValues?.get(1)
        ?: error("no $name in ../libs.versions.toml")

// The Kotlin version of the source tree, for kotlin-test: settings.kotlin.version in ../common.module-template.yaml.
val kotlinVersion: String = Regex("""(?m)^  kotlin:\s*\n(?:\s*#.*\n)*\s+version:\s*(\S+)""")
    .find(file("../common.module-template.yaml").readText())?.groupValues?.get(1)
    ?: error("no settings.kotlin.version in ../common.module-template.yaml")

fun kitepdf(module: String) = "io.github.yuroyami:$module:$kitepdfVersion"

android {
    namespace = "io.github.yuroyami.kitepdf.devicetest"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        // The minSdk of kitepdf-native-renderer, the highest of the modules under test.
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    testOptions { targetSdk = 37 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    // The two second tone and clip of kitepdf-media's own tests, as assets under media/.
    sourceSets["androidTest"].assets.srcDir("../kitepdf-media/testResources@jvm")
}

dependencies {
    androidTestImplementation(kitepdf("kitepdf-pdf"))
    androidTestImplementation(kitepdf("kitepdf-native-renderer"))
    androidTestImplementation(kitepdf("kitepdf-epub"))
    androidTestImplementation(kitepdf("kitepdf-media"))
    androidTestImplementation("androidx.activity:activity-compose:${catalogVersion("activityCompose")}")
    androidTestImplementation("org.jetbrains.kotlin:kotlin-test:$kotlinVersion")
    androidTestImplementation("androidx.test:core:1.8.0-alpha04")
    androidTestImplementation("androidx.test:runner:1.8.0-alpha04")
    androidTestImplementation("androidx.test.ext:junit:1.4.0-alpha04")
}

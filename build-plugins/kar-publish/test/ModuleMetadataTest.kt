package karpublish

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModuleMetadataTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `points the variants of all packed platforms to the archive`() {
        val (_, variants) = repack()

        assertEquals(
            json(
                """{
                    "name": "jsApiElements-published",
                    "attributes": {
                        "org.gradle.category": "library",
                        "org.gradle.usage": "kotlin-api",
                        "org.jetbrains.kotlin.js.compiler": "ir",
                        "org.jetbrains.kotlin.kar.compression.method": "xz",
                        "org.jetbrains.kotlin.platform.type": "js"
                    },
                    "dependencies": [ { "group": "g", "module": "stdlib-js" } ],
                    "files": [ ${archive()} ],
                    "capabilities": [
                        { "group": "com.example", "name": "lib", "version": "1.0.0" },
                        { "group": "com.example", "name": "lib-js", "version": "1.0.0" }
                    ]
                }"""
            ),
            variants.getValue("jsApiElements-published"),
        )
        assertEquals(
            json(
                """{
                    "name": "linuxX64ApiElements-published",
                    "attributes": {
                        "org.gradle.category": "library",
                        "org.gradle.usage": "kotlin-api",
                        "org.jetbrains.kotlin.kar.compression.method": "xz",
                        "org.jetbrains.kotlin.native.target": "linux_x64",
                        "org.jetbrains.kotlin.platform.type": "native"
                    },
                    "files": [ ${archive()} ],
                    "capabilities": [
                        { "group": "com.example", "name": "lib", "version": "1.0.0" },
                        { "group": "com.example", "name": "lib-linuxx64", "version": "1.0.0" }
                    ]
                }"""
            ),
            variants.getValue("linuxX64ApiElements-published"),
        )
    }

    @Test
    fun `points metadata to the archive and sources to the sources jar`() {
        val (_, variants) = repack()

        val metadata = variants.getValue("metadataApiElements-published")
        assertEquals(listOf("lib-1.0.0.kar.xz"), metadata.fileUrls)
        assertEquals("xz", metadata.variantAttributes["org.jetbrains.kotlin.kar.compression.method"])
        assertEquals(null, metadata["capabilities"])

        for (name in listOf("metadataSourcesElements-published", "jsSourcesElements-published")) {
            val sources = variants.getValue(name)
            assertEquals(listOf("lib-1.0.0-sources.jar"), sources.fileUrls)
            assertEquals(null, sources.variantAttributes["org.jetbrains.kotlin.kar.compression.method"])
        }
    }

    @Test
    fun `keeps what describes resources`() {
        val resources = repack().second.getValue("jsResourcesElements-published")

        assertEquals(listOf("lib-1.0.0.kar.xz"), resources.fileUrls)
        assertEquals("jar", resources.variantAttributes["org.gradle.libraryelements"])
        assertEquals("ir", resources.variantAttributes["org.jetbrains.kotlin.js.compiler"])
        assertEquals("xz", resources.variantAttributes["org.jetbrains.kotlin.kar.compression.method"])
    }

    @Test
    fun `leaves other variants alone`() {
        val (standard, variants) = repack()

        for (name in listOf(
            "jvmApiElements-published", "androidApiElements-published", "swiftPMDependenciesMetadataElements",
        )) {
            assertEquals(standard.variants.single { it.variantName == name }, variants.getValue(name))
        }
    }

    @Test
    fun `names platforms like Kotlin does`() {
        val nativeTargets = mapOf(
            "android_arm32" to "androidNativeArm32", "android_arm64" to "androidNativeArm64",
            "android_x64" to "androidNativeX64", "android_x86" to "androidNativeX86",
            "ios_arm64" to "iosArm64", "ios_simulator_arm64" to "iosSimulatorArm64", "ios_x64" to "iosX64",
            "linux_arm64" to "linuxArm64", "linux_x64" to "linuxX64", "linux_arm32_hfp" to "linuxArm32Hfp",
            "macos_arm64" to "macosArm64", "macos_x64" to "macosX64", "mingw_x64" to "mingwX64",
            "tvos_arm64" to "tvosArm64", "tvos_simulator_arm64" to "tvosSimulatorArm64", "tvos_x64" to "tvosX64",
            "watchos_arm32" to "watchosArm32", "watchos_arm64" to "watchosArm64", "watchos_x64" to "watchosX64",
            "watchos_device_arm64" to "watchosDeviceArm64", "watchos_simulator_arm64" to "watchosSimulatorArm64",
        )
        for ((target, name) in nativeTargets) {
            assertEquals(name, nameInKar("native", "org.jetbrains.kotlin.native.target" to target))
            assertEquals(true, isPlatformSuffix(name.lowercase()), "The module of $name must be recognized")
        }
        assertEquals("js", nameInKar("js"))
        assertEquals("wasmJs", nameInKar("wasm", "org.jetbrains.kotlin.wasm.target" to "js"))
        assertEquals("wasmWasi", nameInKar("wasm", "org.jetbrains.kotlin.wasm.target" to "wasi"))
        assertEquals(null, nameInKar("jvm"))
        assertEquals(null, nameInKar("androidJvm"))
        assertFailsWith<KarPublishException> { nameInKar("quantum") }

        for (suffix in listOf("jvm", "android", "js", "wasm-js", "wasm-wasi")) assertEquals(true, isPlatformSuffix(suffix))
        for (suffix in listOf("core", "ios", "json", "linuxfoundation")) assertEquals(false, isPlatformSuffix(suffix))
    }

    private fun nameInKar(platformType: String, vararg attributes: Pair<String, String>) =
        platformNameInKar(mapOf("org.jetbrains.kotlin.platform.type" to platformType, *attributes))

    /** Returns the root metadata before, and the variants after repacking. */
    private fun repack(): Pair<JsonObject, Map<String, JsonObject>> {
        val standard = writeStandardLibrary(dir.resolve("standard"))
        repackAsKar(standard, dir.resolve("kar"))
        val metadata = readModuleMetadata(standard.copy(repository = dir.resolve("kar")).file(".module"))
        return readModuleMetadata(standard.file(".module")) to metadata.variants.associateBy { it.variantName }
    }

    private fun archive(): String {
        val file = MavenModule(dir.resolve("kar"), "com.example", "lib", "1.0.0").file(".kar.xz")
        return """{
            "name": "lib.kar.xz",
            "url": "lib-1.0.0.kar.xz",
            "size": ${file.fileSize()},
            "sha512": "${file.checksum("SHA-512")}",
            "sha256": "${file.checksum("SHA-256")}",
            "sha1": "${file.checksum("SHA-1")}",
            "md5": "${file.checksum("MD5")}"
        }"""
    }

    private fun json(text: String) = Json.parseToJsonElement(text)
}

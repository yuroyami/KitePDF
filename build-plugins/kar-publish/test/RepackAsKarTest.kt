package karpublish

import org.junit.jupiter.api.io.TempDir
import org.tukaani.xz.XZInputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.io.path.copyTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RepackAsKarTest {
    @TempDir
    lateinit var dir: Path

    private val library get() = MavenModule(dir.resolve("kar"), "com.example", "lib", "1.0.0")

    @Test
    fun `stores common code and all JS and native klibs in one archive`() {
        val kar = repackAsKar(writeStandardLibrary(dir.resolve("standard")), dir.resolve("kar"))

        assertEquals(listOf("js", "linuxX64"), kar.platformNames)
        assertEquals(
            mapOf(
                "manifest.json" to "{\n    \"version\": \"1.0\"\n}",
                "metadata/kotlin-project-structure-metadata.json" to "structure",
                "metadata/commonMain/default/manifest" to "common",
                "metadata/nativeMain-cinterop/com.example_lib-cinterop-c/default/manifest" to "commonized",
                "platform/js/default/manifest" to "js klib",
                "platform/linuxX64/default/manifest" to "linux klib",
                "cinterop/linuxX64/lib-cinterop-c/default/manifest" to "linux cinterop",
                "resources/js/files/text.txt" to "resource",
            ),
            unpack(kar.file).filterNot { it.key.endsWith("/") },
        )
    }

    @Test
    fun `writes the archive like the Kotlin Gradle plugin`() {
        val kar = repackAsKar(writeStandardLibrary(dir.resolve("standard")), dir.resolve("kar")).file
        val zip = decompress(kar)

        ZipFile(zip.toFile()).use { zipFile ->
            val entries = zipFile.entries().toList()
            assertEquals(setOf(ZipEntry.DEFLATED), entries.map { it.method }.toSet())
            assertEquals(entries.sortedBy { it.fileName }.map { it.fileName }, entries.map { it.fileName })
            // Directories have entries, too: even empty ones, and those that this library has no use for.
            val directories = entries.map { it.name }.filter { it.endsWith("/") }
            assertContains(directories, "swift-export/")
            assertContains(directories, "platform/linuxX64/default/targets/linux_x64/included/")
        }

        val again = repackAsKar(writeStandardLibrary(dir.resolve("standard2")), dir.resolve("kar2")).file
        assertContentEquals(kar.readBytes(), again.readBytes(), "The same input must give the same archive")
    }

    @Test
    fun `publishes a root module with the archive and leaves the JVM and Android modules alone`() {
        val standard = writeStandardLibrary(dir.resolve("standard"))
        repackAsKar(standard, dir.resolve("kar"))

        assertEquals(
            listOf(
                "lib-1.0.0-javadoc.jar", "lib-1.0.0-kotlin-tooling-metadata.json", "lib-1.0.0-sources.jar",
                "lib-1.0.0.kar.xz", "lib-1.0.0.module", "lib-1.0.0.pom",
            ),
            namesOf(library.files()),
        )
        assertEquals("<project><packaging>kar.xz</packaging></project>", library.file(".pom").readText())

        val jvm = library.copy(artifactId = "lib-jvm")
        assertEquals(listOf("lib-jvm-1.0.0.jar", "lib-jvm-1.0.0.module", "lib-jvm-1.0.0.pom"), namesOf(jvm.files()))
        val android = library.copy(artifactId = "lib-android")
        assertEquals(
            listOf("lib-android-1.0.0.aar", "lib-android-1.0.0.module", "lib-android-1.0.0.pom"),
            namesOf(android.files()),
        )
        for (module in listOf(jvm, android)) for (file in module.files()) {
            assertEquals(module.copy(repository = standard.repository).file(file.suffix).readText(), file.path.readText())
        }
        assertEquals(
            listOf(android, jvm, library), findModules(dir.resolve("kar")), "The root module must be uploaded last"
        )
    }

    @Test
    fun `merges the sources of all platforms in the archive`() {
        repackAsKar(writeStandardLibrary(dir.resolve("standard")), dir.resolve("kar"))

        ZipFile(library.file("-sources.jar").toFile()).use { jar ->
            assertEquals(
                listOf("META-INF/MANIFEST.MF", "commonMain/Lib.kt", "jsMain/Js.kt"),
                jar.entries().toList().map { it.name },
            )
        }
    }

    @Test
    fun `refuses to publish an archive without the klib of a platform`() {
        val standard = writeStandardLibrary(dir.resolve("standard"))
        standard.copy(artifactId = "lib-linuxx64").file(".module").deleteExisting()

        val failure = assertFailsWith<KarPublishException> { repackAsKar(standard, dir.resolve("kar")) }

        assertContains(failure.message, "com.example:lib:1.0.0 has no klib for linuxX64")
    }

    @Test
    fun `refuses libraries without a platform for the archive`() {
        val standard = writeStandardLibrary(dir.resolve("standard"))
        standard.copy(artifactId = "lib-jvm").file(".module").copyTo(standard.file(".module"), overwrite = true)

        val failure = assertFailsWith<KarPublishException> { repackAsKar(standard, dir.resolve("kar")) }

        assertContains(failure.message, "no JS, Wasm or Native platform")
    }

    private val ZipEntry.fileName: String get() = name.removeSuffix("/").substringAfterLast('/')

    private fun unpack(kar: Path): Map<String, String> = ZipFile(decompress(kar).toFile()).use { zip ->
        zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes().decodeToString() }
    }

    private fun decompress(kar: Path): Path {
        val zip = dir.resolve("decompressed.kar")
        XZInputStream(kar.inputStream()).use { xz -> zip.outputStream().use { xz.copyTo(it) } }
        return zip
    }
}

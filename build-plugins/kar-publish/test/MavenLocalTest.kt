package karpublish

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.walk
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class MavenLocalTest {
    @TempDir
    lateinit var dir: Path

    private val mavenLocal get() = dir.resolve("m2")
    private val target get() = MavenModule(dir.resolve("temporary"), "com.example", "lib", "2.0.0")

    @Test
    fun `makes installed libraries available without exposing them to changes`() {
        install("org/other/tool")
        install("com/example/unrelated")
        install("com/example/lib-extras")
        for (own in listOf("lib", "lib-jvm", "lib-linuxx64", "lib-iossimulatorarm64")) install("com/example/$own")
        mavenLocal.resolve("org/downloaded/lib/1.0").createDirectories().resolve("lib-1.0.jar").writeText("from remote")
        val before = snapshot(mavenLocal)

        linkInstalledLibraries(mavenLocal, target)

        assertEquals("content", target.repository.resolve("org/other/tool/1.0/file.txt").readText())
        assertEquals("content", target.repository.resolve("com/example/unrelated/1.0/file.txt").readText())
        assertEquals("content", target.repository.resolve("com/example/lib-extras/1.0/file.txt").readText())
        for (own in listOf("lib", "lib-jvm", "lib-linuxx64", "lib-iossimulatorarm64")) {
            assertFalse(target.repository.resolve("com/example/$own").exists(), "$own is about to be published")
        }
        assertFalse(target.repository.resolve("org/downloaded").exists(), "Remote repositories have this one")

        // What the toolchain writes, and the cleanup afterwards, must not get through to the real Maven Local.
        target.directory.createDirectories().resolve("lib-2.0.0.jar").writeText("new")
        target.repository.resolve("com/example/lib-extras/1.0/file.txt").writeText("changed")
        target.repository.deleteRecursively()
        assertEquals(before, snapshot(mavenLocal))
    }

    @Test
    fun `never links a directory that contains the published module`() {
        install("com/example/lib")
        install("com/example/other")
        // Maven also puts this file into the group directory of its own plugins.
        mavenLocal.resolve("com/example/maven-metadata-local.xml").writeText("plugins of the group")

        linkInstalledLibraries(mavenLocal, target)

        assertFalse(target.repository.resolve("com/example").isSymbolicLink())
        assertFalse(target.repository.resolve("com/example/lib").exists())
        assertTrue(target.repository.resolve("com/example/other/1.0/file.txt").exists())
    }

    @Test
    fun `reads the location from Maven settings`() {
        val settings = dir.resolve("settings.xml")
        assertEquals(null, readLocalRepositorySetting(settings))

        settings.writeText("<settings><mirrors><localRepository>no</localRepository></mirrors></settings>")
        assertEquals(null, readLocalRepositorySetting(settings))

        settings.writeText(
            """
            <settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">
                <localRepository>${'$'}{user.home}/custom ${'$'}{env.UNDEFINED_VARIABLE}repo</localRepository>
            </settings>
            """.trimIndent()
        )
        assertEquals(Path(System.getProperty("user.home")).resolve("custom repo"), readLocalRepositorySetting(settings))
    }

    private fun install(artifactPath: String) {
        val artifact = mavenLocal.resolve(artifactPath)
        artifact.resolve("1.0").createDirectories().resolve("file.txt").writeText("content")
        artifact.resolve("maven-metadata-local.xml").writeText("installed")
    }

    private fun snapshot(directory: Path): Map<String, String> =
        directory.walk().associate { it.relativeTo(directory).invariantSeparatorsPathString to it.readText() }
}

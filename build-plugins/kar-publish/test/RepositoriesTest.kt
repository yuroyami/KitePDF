package karpublish

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.encoding.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class RepositoriesTest {
    @TempDir
    lateinit var dir: Path

    private val modules by lazy {
        repackAsKar(writeStandardLibrary(dir.resolve("standard")), dir.resolve("kar"))
        findModules(dir.resolve("kar"))
    }

    @Test
    fun `installs all files to Maven Local`() {
        val mavenLocal = dir.resolve("m2")
        // Other versions stay installed.
        mavenLocal.resolve("com/example/lib/0.9").createDirectories().resolve("lib-0.9.pom").writeText("old")

        installToMavenLocal(modules, mavenLocal)

        for (module in modules) {
            val installed = module.copy(repository = mavenLocal)
            assertEquals(namesOf(module.files()), namesOf(installed.files()))
            for (file in module.files()) assertContentEquals(file.path.readBytes(), installed.file(file.suffix).readBytes())
        }
        assertEquals("old", mavenLocal.resolve("com/example/lib/0.9/lib-0.9.pom").readText())
        assertContains(mavenLocal.resolve("com/example/lib/maven-metadata-local.xml").readText(), "<version>1.0.0</version>")
    }

    @Test
    fun `invalidates what the toolchain has unpacked from a KAR that is replaced`() {
        val mavenLocal = dir.resolve("m2")
        installToMavenLocal(modules, mavenLocal)
        val installed = modules.last().copy(repository = mavenLocal)
        val marker = installed.file(".kar.info").apply { writeText("The unpacked KAR is valid") }

        installToMavenLocal(modules, mavenLocal)
        assertEquals(true, marker.exists(), "The same KAR was published again")

        installed.file(".kar.xz").writeText("other KAR")
        installToMavenLocal(modules, mavenLocal)
        assertEquals(false, marker.exists(), "The KAR was replaced")
        assertContentEquals(modules.last().file(".kar.xz").readBytes(), installed.file(".kar.xz").readBytes())
    }

    @Test
    fun `uploads all files with signatures and checksums to a remote repository`() {
        val key = TestKey()
        val signer = PgpSigner.fromEnvironment(mapOf("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored)::get)
        val authorization = "Basic " + Base64.encode("user:p@ss word".toByteArray())
        val uploads = linkedMapOf<String, ByteArray>()
        TestServer { request ->
            when {
                request.headers["authorization"] != authorization -> 401 to ByteArray(0)
                request.method == "PUT" -> 201.also { uploads[request.pathAndQuery.removePrefix("/releases/")] = request.body } to ByteArray(0)
                else -> 404 to ByteArray(0)
            }
        }.use { server ->
            val credentials = dir.resolve("credentials.properties").apply { writeText("name=user\npassword=p@ss word\n") }
            deployToRepository(modules, repository("${server.url}/releases", credentials), signer, dir.resolve("tmp"))
        }

        for (module in modules) {
            val directory = "com/example/${module.artifactId}"
            for (file in module.files()) {
                val name = "$directory/1.0.0/${file.path.name}"
                assertContentEquals(file.path.readBytes(), uploads[name], name)
                assertEquals(file.path.checksum("SHA-1"), uploads["$name.sha1"]?.decodeToString())
                assertEquals(file.path.checksum("MD5"), uploads["$name.md5"]?.decodeToString())
                val signature = dir.resolve("signature.asc").apply { writeBytes(uploads.getValue("$name.asc")) }
                assertNotNull(key.findSigner(file.path, signature), "The signature of $name must be valid")
            }
            assertContains(uploads.getValue("$directory/maven-metadata.xml").decodeToString(), "<version>1.0.0</version>")
        }
        val rootModule = uploads.keys.indexOfFirst { it.startsWith("com/example/lib/") }
        val otherModules = uploads.keys.indexOfLast { it.startsWith("com/example/lib-") }
        assertEquals(true, otherModules < rootModule, "The root module must appear last")
    }

    @Test
    fun `reports refused uploads without revealing the password`() {
        TestServer { 401 to ByteArray(0) }.use { server ->
            val credentials = dir.resolve("credentials.properties").apply { writeText("name=user\npassword=guess\n") }
            val failure = assertFailsWith<KarPublishException> {
                deployToRepository(modules, repository(server.url, credentials), signer = null, dir.resolve("tmp"))
            }
            assertContains(failure.message, "Can't upload com.example:lib-android:1.0.0 to ${server.url}")
            assertContains(failure.message, "401")
            assertFalse("guess" in failure.message)
        }
    }

    @Test
    fun `explains problems with the credentials file`() {
        val credentials = dir.resolve("credentials.properties")
        fun deploy() = deployToRepository(modules, repository("http://localhost:1", credentials), null, dir.resolve("tmp"))

        assertContains(assertFailsWith<KarPublishException> { deploy() }.message, "doesn't exist")
        credentials.writeText("name=user\n")
        assertContains(assertFailsWith<KarPublishException> { deploy() }.message, "There is no key 'password' in")
    }

    @Test
    fun `splits file names into classifier and extension`() {
        val parts = modules.last().directory.listDirectoryEntries().map { it.name.removePrefix("lib-1.0.0") }
            .map { PublishedFile(dir, it) }
            .associate { it.suffix to (it.classifier to it.extension) }
        assertEquals(
            mapOf(
                ".kar.xz" to ("" to "kar.xz"),
                ".module" to ("" to "module"),
                ".pom" to ("" to "pom"),
                "-javadoc.jar" to ("javadoc" to "jar"),
                "-kotlin-tooling-metadata.json" to ("kotlin-tooling-metadata" to "json"),
                "-sources.jar" to ("sources" to "jar"),
            ),
            parts.toSortedMap(),
        )
    }

    private fun repository(url: String, credentialsFile: Path) = object : RemoteRepository {
        override val url = url
        override val credentials = object : RepositoryCredentials {
            override val file = credentialsFile
            override val usernameKey = "name"
            override val passwordKey = "password"
        }
    }
}

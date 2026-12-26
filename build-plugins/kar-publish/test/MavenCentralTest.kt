package karpublish

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.zip.ZipFile
import kotlin.io.encoding.Base64
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class MavenCentralTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `bundles every file with its signature and checksums`() {
        val key = TestKey()
        repackAsKar(writeStandardLibrary(dir.resolve("standard")), dir.resolve("kar"))
        val modules = findModules(dir.resolve("kar"))
        val bundle = dir.resolve("out/bundle.zip")

        createCentralBundle(modules, signer(key), bundle, dir.resolve("signatures"))

        val content = ZipFile(bundle.toFile()).use { zip ->
            zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() }
        }
        val published = modules.flatMap { module -> module.files().map { module to it.path } }
        assertEquals(published.size * 4, content.size)
        for ((module, file) in published) {
            val name = "com/example/${module.artifactId}/1.0.0/${file.fileName}"
            assertContentEquals(file.readBytes(), content.getValue(name))
            assertEquals(file.checksum("MD5"), content.getValue("$name.md5").decodeToString())
            assertEquals(file.checksum("SHA-1"), content.getValue("$name.sha1").decodeToString())
            val signature = dir.resolve("signature.asc").apply { writeBytes(content.getValue("$name.asc")) }
            assertNotNull(key.findSigner(file, signature), "The signature of $name must be valid")
        }
    }

    @Test
    fun `doesn't offer snapshots to Maven Central`() {
        repackAsKar(writeStandardLibrary(dir.resolve("standard"), version = "1.0.0-SNAPSHOT"), dir.resolve("kar"))

        val failure = assertFailsWith<KarPublishException> {
            createCentralBundle(findModules(dir.resolve("kar")), signer(TestKey()), dir.resolve("b.zip"), dir.resolve("s"))
        }

        assertContains(failure.message, "doesn't accept snapshots")
    }

    @Test
    fun `uploads a bundle and waits for approval by the user`() {
        val bundle = dir.resolve("bundle.zip").apply { writeText("content of the bundle") }
        withPortal("PENDING", "VALIDATING", "VALIDATED") { portal, requests ->
            val id = portal.upload(bundle, publishAutomatically = false)
            portal.waitFor(id, publishAutomatically = false, interval = Duration.ZERO)

            assertEquals("deployment-id", id)
            val upload = requests.first()
            assertEquals("POST", upload.method)
            assertEquals("/api/v1/publisher/upload?publishingType=USER_MANAGED", upload.pathAndQuery)
            assertEquals("Bearer " + Base64.encode("user:token".toByteArray()), upload.headers["authorization"])
            val boundary = upload.headers.getValue("content-type").removePrefix("multipart/form-data; boundary=")
            assertEquals(
                "--$boundary\r\n" +
                        "Content-Disposition: form-data; name=\"bundle\"; filename=\"bundle.zip\"\r\n" +
                        "Content-Type: application/octet-stream\r\n\r\n" +
                        "content of the bundle\r\n" +
                        "--$boundary--\r\n",
                upload.body.decodeToString(),
            )
            assertEquals(
                List(3) { "/api/v1/publisher/status?id=deployment-id" },
                requests.drop(1).map { it.pathAndQuery },
            )
        }
    }

    @Test
    fun `waits for the release if nobody has to approve it`() {
        val bundle = dir.resolve("bundle.zip").apply { writeText("content") }
        withPortal("VALIDATED", "PUBLISHING", "PUBLISHED") { portal, requests ->
            portal.waitFor(portal.upload(bundle, publishAutomatically = true), publishAutomatically = true, Duration.ZERO)

            assertEquals("/api/v1/publisher/upload?publishingType=AUTOMATIC", requests.first().pathAndQuery)
            assertEquals(4, requests.size)
        }
    }

    @Test
    fun `reports why Maven Central rejected a deployment`() {
        withPortal("FAILED") { portal, _ ->
            val failure = assertFailsWith<KarPublishException> { portal.waitFor("deployment-id", false, Duration.ZERO) }

            assertEquals(
                "Maven Central rejected the deployment deployment-id:\n" +
                        "pkg:maven/com.example/lib@1.0.0\n" +
                        "  - Missing signature\n" +
                        "  - Developers information is missing",
                failure.message,
            )
        }
    }

    @Test
    fun `asks for the status again after a temporary failure`() {
        val answers = ArrayDeque(listOf(503 to "", 429 to "", 200 to """{"deploymentState":"PUBLISHED"}"""))
        TestServer { answers.removeFirst().let { (status, body) -> status to body.toByteArray() } }.use { server ->
            portal(server).waitFor("deployment-id", publishAutomatically = true, interval = Duration.ZERO)

            assertEquals(3, server.requests.size)
        }
    }

    @Test
    fun `gives up on the status without asking for a second upload`() {
        TestServer { 503 to ByteArray(0) }.use { server ->
            val failure = assertFailsWith<KarPublishException> {
                portal(server).waitFor("deployment-id", publishAutomatically = true, interval = Duration.ZERO)
            }

            assertContains(failure.message, "has the deployment deployment-id")
            assertContains(failure.message, "HTTP status 503")
            assertEquals(20, server.requests.size)
        }
    }

    @Test
    fun `doesn't ask again if the token is refused`() {
        TestServer { 401 to "Invalid token".toByteArray() }.use { server ->
            assertFailsWith<KarPublishException> { portal(server).waitFor("deployment-id", true, Duration.ZERO) }

            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun `reports refused uploads without revealing the token`() {
        TestServer { 401 to "Invalid token".toByteArray() }.use { server ->
            val failure = assertFailsWith<KarPublishException> {
                portal(server).upload(dir.resolve("bundle.zip").apply { writeText("content") }, false)
            }
            assertEquals("Maven Central answered with HTTP status 401: Invalid token", failure.message)
        }
    }

    @Test
    fun `asks for a user token`() {
        val failure = assertFailsWith<KarPublishException> {
            CentralPortal.fromEnvironment(mapOf("KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME" to "user")::get)
        }
        assertContains(failure.message, "KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD")
    }

    private fun withPortal(vararg states: String, test: (CentralPortal, List<Request>) -> Unit) {
        val remainingStates = ArrayDeque(states.toList())
        TestServer { request ->
            if ("/upload?" in request.pathAndQuery) 201 to "deployment-id\n".toByteArray()
            else {
                val errors = """{"pkg:maven/com.example/lib@1.0.0":["Missing signature","Developers information is missing"]}"""
                val state = remainingStates.removeFirst()
                200 to """{"deploymentState":"$state","errors":${if (state == "FAILED") errors else "{}"}}""".toByteArray()
            }
        }.use { server -> test(portal(server), server.requests) }
    }

    private fun portal(server: TestServer) = CentralPortal.fromEnvironment(
        mapOf(
            "KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_API_URL" to "${server.url}/api/v1/",
            "KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME" to "user",
            "KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD" to "token",
        )::get
    )

    private fun signer(key: TestKey) = PgpSigner.fromEnvironment(mapOf("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored)::get)
}

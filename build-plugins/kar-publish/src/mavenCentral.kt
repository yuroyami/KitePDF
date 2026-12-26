package karpublish

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import java.util.zip.ZipOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.path.createParentDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.outputStream
import kotlin.io.path.relativeTo

/**
 * Packs [modules] into a zip file for Maven Central, with the signatures and checksums it asks for.
 *
 * See https://central.sonatype.org/publish/publish-portal-upload/
 */
internal fun createCentralBundle(modules: List<MavenModule>, signer: PgpSigner, bundle: Path, temporaryDir: Path) {
    modules.firstOrNull { it.isSnapshot }?.let {
        fail("Maven Central doesn't accept snapshots, so $it can't be published there.")
    }
    ZipOutputStream(bundle.createParentDirectories().outputStream().buffered()).use { zip ->
        for (module in modules) {
            for (file in module.files().map { it.path }) {
                val name = file.relativeTo(module.repository).invariantSeparatorsPathString
                val signature = temporaryDir.resolve("$name.asc")
                signer.sign(file, signature)
                zip.putEntry(name) { file.inputStream().use { it.copyTo(zip) } }
                zip.putEntry("$name.asc") { signature.inputStream().use { it.copyTo(zip) } }
                zip.putEntry("$name.md5") { zip.write(file.checksum("MD5").toByteArray()) }
                zip.putEntry("$name.sha1") { zip.write(file.checksum("SHA-1").toByteArray()) }
            }
        }
    }
}

/** So many status requests in a row can fail before the plugin gives up. */
private const val MAX_FAILED_STATUS_REQUESTS = 20

/**
 * Uploads bundles to Maven Central.
 *
 * See https://central.sonatype.org/publish/publish-portal-api/
 */
internal class CentralPortal(private val apiUrl: String, username: String, password: String) {
    private val authorization = "Bearer " + Base64.encode("$username:$password".toByteArray())
    private val client = HttpClient.newHttpClient()

    /** Returns the ID of the new deployment. */
    fun upload(bundle: Path, publishAutomatically: Boolean): String {
        val boundary = UUID.randomUUID().toString()
        val head = "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"bundle\"; filename=\"bundle.zip\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
        val body = BodyPublishers.concat(
            BodyPublishers.ofString(head),
            BodyPublishers.ofFile(bundle),
            BodyPublishers.ofString("\r\n--$boundary--\r\n"),
        )
        val publishingType = if (publishAutomatically) "AUTOMATIC" else "USER_MANAGED"
        val response = send("upload?publishingType=$publishingType", body) {
            header("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        return response.bodyOrFail().trim()
    }

    /**
     * Waits until the deployment is published, or until it only waits for the user's approval.
     *
     * A status request that fails for a temporary reason is repeated, because the deployment goes on without it.
     */
    fun waitFor(deploymentId: String, publishAutomatically: Boolean, interval: Duration = Duration.ofSeconds(3)) {
        var lastState: String? = null
        var failedRequests = 0
        while (true) {
            val status = try {
                requestStatus(deploymentId)
            } catch (e: IOException) {
                if (++failedRequests == MAX_FAILED_STATUS_REQUESTS) {
                    fail(
                        "Maven Central has the deployment $deploymentId, but its status is unknown: $e\n" +
                                "Don't upload it again before you look at https://central.sonatype.com/publishing/deployments"
                    )
                }
                println("Could not get the status from Maven Central, trying again: $e")
                Thread.sleep(interval.multipliedBy(minOf(failedRequests, 10).toLong()))
                continue
            }
            failedRequests = 0
            val state = status.getValue("deploymentState").jsonPrimitive.content
            if (state != lastState) println("Maven Central: $state")
            lastState = state
            when (state) {
                "PUBLISHED" -> return
                "VALIDATED" -> if (!publishAutomatically) return
                "FAILED" -> fail("Maven Central rejected the deployment $deploymentId:\n${describeErrors(status)}")
            }
            Thread.sleep(interval)
        }
    }

    /** Throws an [IOException] if it is worth trying again. */
    private fun requestStatus(deploymentId: String): JsonObject {
        val response = send("status?id=$deploymentId", BodyPublishers.noBody()) { timeout(Duration.ofMinutes(1)) }
        if (response.statusCode() == 429 || response.statusCode() >= 500) {
            throw IOException("HTTP status ${response.statusCode()}")
        }
        return Json.parseToJsonElement(response.bodyOrFail()).jsonObject
    }

    private fun send(
        pathAndQuery: String,
        body: HttpRequest.BodyPublisher,
        configure: HttpRequest.Builder.() -> Unit = {},
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI("${apiUrl.removeSuffix("/")}/publisher/$pathAndQuery"))
            .header("Authorization", authorization)
            .apply(configure)
            .POST(body)
            .build()
        return client.send(request, BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.bodyOrFail(): String {
        if (statusCode() !in 200..299) fail("Maven Central answered with HTTP status ${statusCode()}: ${body()}")
        return body()
    }

    private fun describeErrors(status: JsonObject): String =
        status["errors"]?.jsonObject.orEmpty().entries.joinToString("\n") { (component, messages) ->
            "$component\n" + messages.jsonArray.joinToString("\n") { "  - ${it.jsonPrimitive.content}" }
        }

    companion object {
        /** Takes the user token from the environment variables that the toolchain uses for its own publications. */
        fun fromEnvironment(environment: (String) -> String? = System::getenv): CentralPortal {
            fun read(name: String) = environment(name)?.takeIf { it.isNotBlank() } ?: fail(
                "Set KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME and KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD to a user " +
                        "token of Maven Central. See https://central.sonatype.org/publish/generate-portal-token/"
            )
            return CentralPortal(
                apiUrl = environment("KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_API_URL")?.takeIf { it.isNotBlank() }
                    ?: "https://central.sonatype.com/api/v1",
                username = read("KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME"),
                password = read("KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD"),
            )
        }
    }
}

package karpublish

import org.apache.maven.repository.internal.MavenRepositorySystemUtils
import org.eclipse.aether.RepositoryException
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.deployment.DeployRequest
import org.eclipse.aether.installation.InstallRequest
import org.eclipse.aether.repository.Authentication
import org.eclipse.aether.repository.LocalRepository
import org.eclipse.aether.supplier.RepositorySystemSupplier
import org.eclipse.aether.util.repository.AuthenticationBuilder
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import kotlin.io.path.walk
import org.eclipse.aether.repository.RemoteRepository as MavenRemoteRepository

/**
 * Finds the modules in a KAR publication. The root module comes last, because it refers to the others: anyone who can
 * already see the root module of an upload in progress must be able to get the rest, too.
 */
internal fun findModules(repository: Path): List<MavenModule> = repository.walk()
    .filter { it.name.endsWith(".module") }
    .map { file ->
        val versionDirectory = file.parent
        val artifactDirectory = versionDirectory.parent
        val group = artifactDirectory.parent.relativeTo(repository).joinToString(".") { it.name }
        MavenModule(repository, group, artifactDirectory.name, versionDirectory.name)
    }
    .sortedWith(compareBy({ it.file(".kar.xz").exists() }, { it.artifactId }))
    .toList()

private val repositorySystem: RepositorySystem by lazy { RepositorySystemSupplier().get() }

private fun newSession(localRepository: Path): RepositorySystemSession = MavenRepositorySystemUtils.newSession().apply {
    localRepositoryManager = repositorySystem.newLocalRepositoryManager(this, LocalRepository(localRepository.toFile()))
    // Respect the usual settings for HTTP proxies.
    setConfigProperty("aether.connector.http.useSystemProperties", true)
}

private fun MavenModule.toArtifacts(): List<Artifact> = files().map {
    DefaultArtifact(group, artifactId, it.classifier, it.extension, version).setFile(it.path.toFile())
}

internal fun installToMavenLocal(modules: List<MavenModule>, mavenLocal: Path) {
    val session = newSession(mavenLocal)
    for (module in modules) {
        val installed = module.copy(repository = mavenLocal)
        val replacesAnotherKar = installed.file(".kar.xz").exists() &&
                Files.mismatch(installed.file(".kar.xz"), module.file(".kar.xz")) != -1L

        repositorySystem.install(session, InstallRequest().apply { artifacts = module.toArtifacts() })

        if (replacesAnotherKar) {
            // The toolchain unpacks KARs right there. This file says that the result is valid, which it isn't anymore.
            installed.file(".kar.info").deleteIfExists()
            println(
                "This replaces an earlier KAR of $module. Kotlin Toolchain 0.15.0 doesn't notice that, so projects " +
                        "that have used the earlier one keep it. Publish with a new version to make them see your changes."
            )
        }
    }
}

/**
 * Uploads [modules] to a Maven repository, with a signature for each file if there is a [signer].
 */
internal fun deployToRepository(
    modules: List<MavenModule>,
    repository: RemoteRepository,
    signer: PgpSigner?,
    temporaryDir: Path,
) {
    // The library merges the version lists of the remote repository in the local one, so this must not be Maven Local.
    val session = newSession(localRepository = temporaryDir.resolve("local-repository"))
    val remoteRepository = MavenRemoteRepository.Builder("kar-publish", "default", repository.url)
        .setAuthentication(repository.credentials?.let(::readCredentials))
        .build()
    for (module in modules) {
        val artifacts = module.toArtifacts()
        val signatures = signer?.let { sign(artifacts, it, temporaryDir.resolve("signatures")) }.orEmpty()
        println("Uploading $module (${artifacts.size + signatures.size} files)")
        try {
            repositorySystem.deploy(session, DeployRequest().apply {
                this.repository = remoteRepository
                this.artifacts = artifacts + signatures
            })
        } catch (e: RepositoryException) {
            fail("Can't upload $module to ${repository.url}: ${e.message}")
        }
    }
}

private fun sign(artifacts: List<Artifact>, signer: PgpSigner, directory: Path): List<Artifact> = artifacts.map {
    val signature = directory.resolve("${it.file.name}.asc")
    signer.sign(it.file.toPath(), signature)
    DefaultArtifact(it.groupId, it.artifactId, it.classifier, "${it.extension}.asc", it.version)
        .setFile(signature.toFile())
}

private fun readCredentials(credentials: RepositoryCredentials): Authentication {
    if (!credentials.file.exists()) fail("The file with the repository credentials doesn't exist: ${credentials.file}")
    val properties = Properties().apply { credentials.file.inputStream().use { load(it) } }
    fun read(key: String) = properties.getProperty(key) ?: fail("There is no key '$key' in ${credentials.file}")
    return AuthenticationBuilder()
        .addUsername(read(credentials.usernameKey))
        .addPassword(read(credentials.passwordKey))
        .build()
}

/**
 * Finds the user's Maven Local the way that the toolchain, Gradle and Maven do.
 */
internal fun findMavenLocal(): Path {
    val userHome = Path(System.getProperty("user.home"))
    return System.getProperty("maven.repo.local")?.takeIf { it.isNotBlank() }?.let(::Path)
        ?: readLocalRepositorySetting(userHome.resolve(".m2/settings.xml"))
        ?: System.getenv("M2_HOME")?.takeIf { it.isNotBlank() }
            ?.let { readLocalRepositorySetting(Path(it).resolve("conf/settings.xml")) }
        ?: userHome.resolve(".m2/repository")
}

internal fun readLocalRepositorySetting(settingsXml: Path): Path? {
    if (!settingsXml.exists()) return null
    val settings = settingsXml.inputStream().use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
    val children = settings.documentElement.childNodes
    val value = (0..<children.length).map { children.item(it) }
        .filterIsInstance<Element>()
        .firstOrNull { it.tagName == "localRepository" }
        ?.textContent?.trim().orEmpty()
    val path = Regex("""\$\{([^}]+)}""").replace(value) { reference ->
        val name = reference.groupValues[1]
        (if (name.startsWith("env.")) System.getenv(name.removePrefix("env.")) else System.getProperty(name)).orEmpty()
    }
    return path.takeIf { it.isNotEmpty() }?.let(::Path)
}

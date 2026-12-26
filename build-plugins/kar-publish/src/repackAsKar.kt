package karpublish

import kotlinx.serialization.json.JsonObject
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** What [repackAsKar] stored in the KAR. */
internal class PackedKar(val file: Path, val platformNames: List<String>)

/** A platform whose klibs go into the KAR. Its [module] is the one that the standard format has for it. */
private class PackedPlatform(val name: String, val module: MavenModule, val metadata: JsonObject) {

    /** The published files with the platform's klib and the klibs of its cinterops. */
    val klibs: List<String> = metadata.variants
        .filterNot { it.variantAttributes.isSources || it.variantAttributes.isResources }
        .flatMap { it.fileUrls }
        .distinct()

    val resources: List<String> = metadata.variants
        .filter { it.variantAttributes.isResources }
        .flatMap { it.fileUrls }
        .distinct()
}

/**
 * Takes a library in the standard multiplatform format, whose root module is [standard], and writes the same library
 * with a KAR into [karRepository].
 *
 * The result has a root module with everything for the common code and the JS, Wasm and Native platforms. The modules
 * for JVM and Android are copied unchanged, because KARs don't cover these platforms.
 */
internal fun repackAsKar(standard: MavenModule, karRepository: Path): PackedKar {
    val rootMetadata = readModuleMetadata(standard.file(".module"))
    val (packedVariants, separateVariants) = rootMetadata.variants
        .filter { it.delegateArtifactId != null }
        .partition { platformNameInKar(it.variantAttributes) != null }
    if (packedVariants.isEmpty()) {
        fail(
            "$standard has no JS, Wasm or Native platform, so there is nothing to put into a KAR. " +
                    "JVM and Android libraries use the standard format: run './kotlin publish' instead."
        )
    }

    val platforms = packedVariants
        .associate { it.delegateArtifactId.orEmpty() to platformNameInKar(it.variantAttributes).orEmpty() }
        .map { (artifactId, name) ->
            val module = standard.copy(artifactId = artifactId)
            val metadataFile = module.file(".module")
            if (!metadataFile.exists()) fail(incompleteMessage(standard, listOf(name)))
            PackedPlatform(name, module, readModuleMetadata(metadataFile))
        }
    val incomplete = platforms.filter { platform -> !platform.hasMainKlib() }
    if (incomplete.isNotEmpty()) fail(incompleteMessage(standard, incomplete.map { it.name }))

    val root = standard.copy(repository = karRepository)
    root.directory.createDirectories()

    val kar = root.file(".kar.xz")
    writeKar(standard, platforms, kar)

    val platformModules = platforms.map { it.module }
    val sourcesJar = mergeJarsOf(listOf(standard) + platformModules, "-sources.jar", root)
    mergeJarsOf(platformModules, "-javadoc.jar", root)

    val metadata = karModuleMetadata(
        root = root,
        rootMetadata = rootMetadata,
        packedPlatforms = platforms.associate { it.module.artifactId to it.metadata },
        kar = describeFile(kar, name = "${root.artifactId}.kar.xz"),
        sources = sourcesJar?.let {
            describeFile(it, name = "${root.artifactId}-kotlin-${root.version}-sources.jar")
        },
    )
    root.file(".module").writeText(metadata.toModuleMetadataText())
    root.file(".pom").writeText(standard.file(".pom").readText().withKarPackaging())

    // Everything else stays as it is: files such as the tooling metadata, and the modules of the other platforms.
    val replaced = setOf(".jar", "-sources.jar", "-javadoc.jar", ".module", ".pom")
    standard.files().filter { it.suffix !in replaced }.forEach { it.path.copyTo(root.file(it.suffix)) }
    for (artifactId in separateVariants.mapNotNull { it.delegateArtifactId }.distinct()) {
        val source = standard.copy(artifactId = artifactId)
        if (!source.file(".module").exists()) fail("The toolchain didn't publish the module $source")
        val target = root.copy(artifactId = artifactId)
        target.directory.createDirectories()
        source.files().forEach { it.path.copyTo(target.file(it.suffix)) }
    }
    return PackedKar(kar, platforms.map { it.name })
}

private fun PackedPlatform.hasMainKlib() = klibs.any { module.directory.resolve(it) == module.file(".klib") }

private fun incompleteMessage(library: MavenModule, platforms: List<String>) =
    "$library has no klib for ${platforms.joinToString()}. Consumers reject a KAR that lacks a platform its " +
            "metadata promises, so build it on a machine that supports all platforms of the library, and make sure " +
            "that each of them has source files."

private fun writeKar(standard: MavenModule, platforms: List<PackedPlatform>, kar: Path) {
    KarWriter().use { writer ->
        // The root module's jar has a directory with metadata for each shared source set.
        writer.addZip(standard.file(".jar")) { path ->
            when {
                path == "META-INF/kotlin-project-structure-metadata.json" -> "metadata/${path.substringAfter('/')}"
                path.substringBefore('/') == "META-INF" -> null
                else -> "metadata/$path"
            }
        }
        for (platform in platforms) {
            for (klib in platform.klibs) {
                val file = platform.module.directory.resolve(klib)
                val directory = when (val cinterop = cinteropName(platform.module, klib)) {
                    null -> "platform/${platform.name}"
                    else -> "cinterop/${platform.name}/${standard.artifactId}-cinterop-$cinterop"
                }
                writer.addZip(file) { "$directory/$it" }
            }
            for (resources in platform.resources) {
                writer.addZip(platform.module.directory.resolve(resources)) { "resources/${platform.name}/$it" }
            }
        }
        writer.writeTo(kar)
    }
}

/** Returns `sqlite` for `library-linuxx64-1.0.0-cinterop-sqlite.klib`, and null for `library-linuxx64-1.0.0.klib`. */
private fun cinteropName(module: MavenModule, klib: String): String? {
    val suffix = klib.removePrefix("${module.artifactId}-${module.version}").removeSuffix(".klib")
    return when {
        suffix.isEmpty() -> null
        suffix.startsWith("-cinterop-") -> suffix.removePrefix("-cinterop-")
        else -> fail("Don't know where to put $klib in a KAR")
    }
}

/** Merges the jars that [modules] have with the given [suffix] into one for the [target] module, if there are any. */
private fun mergeJarsOf(modules: List<MavenModule>, suffix: String, target: MavenModule): Path? {
    val jars = modules.map { it.file(suffix) }.filter { it.exists() }
    return if (jars.isEmpty()) null else target.file(suffix).also { mergeJars(jars, it) }
}

/**
 * Declares a KAR as the main file of the module.
 *
 * A dependency on the `-jvm` module stays in the POM, so that Maven users can still depend on the root module with
 * `<type>pom</type>`.
 */
internal fun String.withKarPackaging(): String {
    val packaging = Regex("<packaging>[^<]*</packaging>")
    check(packaging.containsMatchIn(this)) { "The POM has no <packaging> element:\n$this" }
    return replaceFirst(packaging, "<packaging>kar.xz</packaging>")
}

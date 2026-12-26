package karpublish

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * One published module in [repository], a directory with the layout of a Maven repository.
 */
internal data class MavenModule(
    val repository: Path,
    val group: String,
    val artifactId: String,
    val version: String,
) {
    val isSnapshot: Boolean get() = version.endsWith("-SNAPSHOT")

    val directory: Path = repository.resolve(group.replace('.', '/')).resolve(artifactId).resolve(version)

    /**
     * The file whose name continues with [suffix] after `<artifactId>-<version>`, such as `.module` or `-sources.jar`.
     */
    fun file(suffix: String): Path = directory.resolve("$artifactId-$version$suffix")

    /**
     * All files that belong to the module, without the bookkeeping files that repositories keep next to them.
     */
    fun files(): List<PublishedFile> {
        if (!directory.exists()) return emptyList()
        val prefix = "$artifactId-$version"
        return directory.listDirectoryEntries()
            .filter { it.name.startsWith(prefix) }
            .sortedBy { it.name }
            .map { PublishedFile(path = it, suffix = it.name.removePrefix(prefix)) }
    }

    override fun toString(): String = "$group:$artifactId:$version"
}

/**
 * A file of a [MavenModule]. The [suffix] is the part of its name after `<artifactId>-<version>`.
 */
internal class PublishedFile(val path: Path, val suffix: String) {
    /** `sources` for `greeting-1.0.0-sources.jar`, and an empty string for `greeting-1.0.0.pom`. */
    val classifier: String = suffix.substringBefore('.').removePrefix("-")

    /** `jar` for `greeting-1.0.0-sources.jar`, and `kar.xz` for `greeting-1.0.0.kar.xz`. */
    val extension: String = suffix.substringAfter('.')
}

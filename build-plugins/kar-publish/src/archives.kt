package karpublish

import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.InputStream
import java.nio.file.Path
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.inputStream
import kotlin.io.path.name
import kotlin.io.path.outputStream

/**
 * Collects the content of a Kotlin Archive and writes it.
 *
 * The layout and the physical format are those of Kotlin 2.5.0's Gradle plugin (see `KarLayout` and
 * `PackKotlinArchiveTask` in the Kotlin repository):
 * ```
 * manifest.json
 * metadata/kotlin-project-structure-metadata.json
 * metadata/<source set>/…                  the unpacked metadata klib of a shared source set
 * metadata/<source set>-cinterop/…         its commonized cinterop klibs
 * platform/<platform>/…                    the unpacked klib of a platform, for example platform/iosArm64
 * cinterop/<platform>/<cinterop klib>/…    its unpacked cinterop klibs
 * resources/<platform>/…                   its multiplatform resources
 * swift-export/                            empty here
 * ```
 */
internal class KarWriter : AutoCloseable {
    private val files = HashMap<String, () -> InputStream>()
    private val directories = hashSetOf("cinterop", "metadata", "platform", "resources", "swift-export")
    private val openZips = mutableListOf<ZipFile>()

    init {
        addFile("manifest.json") { MANIFEST.byteInputStream() }
    }

    /**
     * Adds the files and directories of [zip] at the paths returned by [place], and leaves out those without a path.
     */
    fun addZip(zip: Path, place: (String) -> String?) {
        val zipFile = ZipFile(zip.toFile()).also { openZips += it }
        for (entry in zipFile.entries()) {
            val path = place(entry.name.removeSuffix("/")) ?: continue
            if (entry.isDirectory) addDirectory(path) else addFile(path) { zipFile.getInputStream(entry) }
        }
    }

    private fun addFile(path: String, open: () -> InputStream) {
        check(files.put(path, open) == null) { "Two different files would be stored as '$path' in the KAR" }
        addDirectory(path.substringBeforeLast('/', missingDelimiterValue = ""))
    }

    private fun addDirectory(path: String) {
        var directory = path
        while (directory.isNotEmpty() && directories.add(directory)) {
            directory = directory.substringBeforeLast('/', missingDelimiterValue = "")
        }
    }

    fun writeTo(kar: Path) {
        XZOutputStream(kar.outputStream().buffered(), LZMA2Options()).use { xz ->
            ZipOutputStream(xz).use { zip ->
                // Only the XZ layer compresses, so that it sees what the klibs of different platforms have in common.
                zip.setLevel(Deflater.NO_COMPRESSION)
                // Files with the same name are similar on all platforms, and compress better next to each other.
                val paths = (files.keys + directories).sortedWith(compareBy({ it.substringAfterLast('/') }, { it }))
                for (path in paths) {
                    val open = files[path]
                    if (open == null) zip.putEntry("$path/") {} else zip.putEntry(path) { open().use { it.copyTo(zip) } }
                }
            }
        }
    }

    override fun close() = openZips.forEach { it.close() }

    private companion object {
        const val MANIFEST = "{\n    \"version\": \"1.0\"\n}"
    }
}

/**
 * Merges [jars] into one, with a single copy of the files they share.
 */
internal fun mergeJars(jars: List<Path>, output: Path) {
    val zipFiles = jars.map { ZipFile(it.toFile()) }
    try {
        val sources = HashMap<String, ZipFile>()
        for (zipFile in zipFiles) {
            for (entry in zipFile.entries()) {
                val other = sources.putIfAbsent(entry.name, zipFile) ?: continue
                if (other.getEntry(entry.name).crc != entry.crc) {
                    println("WARNING: ${output.name} contains only one of several different versions of ${entry.name}")
                }
            }
        }
        ZipOutputStream(output.outputStream().buffered()).use { zip ->
            // By convention, a jar starts with its manifest.
            for (name in sources.keys.sortedWith(compareBy({ !it.startsWith("META-INF/") }, { it }))) {
                val zipFile = sources.getValue(name)
                zip.putEntry(name) { zipFile.getInputStream(zipFile.getEntry(name)).use { it.copyTo(zip) } }
            }
        }
    } finally {
        zipFiles.forEach { it.close() }
    }
}

/** A fixed time makes the result depend on nothing but the content. */
private val entryTime = LocalDateTime.of(1980, 1, 1, 0, 0)

internal fun ZipOutputStream.putEntry(name: String, writeContent: () -> Unit) {
    putNextEntry(ZipEntry(name).apply { timeLocal = entryTime })
    writeContent()
    closeEntry()
}

internal fun Path.checksum(algorithm: String): String {
    val digest = MessageDigest.getInstance(algorithm)
    inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString()
}

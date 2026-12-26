package karpublish

import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.pathString

/**
 * Publishes the toolchain module [moduleName] in the standard format to where [target] says.
 *
 * The toolchain doesn't give plugins access to klibs yet. So this runs its documented `publish mavenLocal` command in
 * a second process, and lets a directory of ours play the role of Maven Local. The toolchain skips what is up to date.
 */
internal fun publishInStandardFormat(moduleName: String, projectDir: Path, target: MavenModule) {
    target.repository.createDirectories()
    linkInstalledLibraries(findMavenLocal(), target)

    val command = listOf(
        findToolchainWrapper(projectDir).pathString,
        "publish", "mavenLocal", "--module", moduleName, "--non-transitive",
    )
    // The wrapper splits this variable the way a shell does, hence the quotes, and forward slashes on Windows as well.
    val redirectMavenLocal = "\"-Dmaven.repo.local=${target.repository.invariantSeparatorsPathString}\""
    val jvmOptions = listOfNotNull(System.getenv(JVM_OPTIONS), redirectMavenLocal).joinToString(" ")

    // One module at a time, even if several are packed: they share a build directory, and each run needs a lot of memory.
    // An interned string is the same object for all tasks, although each of them loads the classes of this plugin anew.
    var lacksMavenLocal = false
    val exitCode = synchronized("karpublish.publishInStandardFormat".intern()) {
        val process = ProcessBuilder(command)
            .directory(projectDir.toFile())
            .redirectErrorStream(true)
            .apply { environment()[JVM_OPTIONS] = jvmOptions }
            .start()
        process.outputStream.close()
        val outputCharset = Charset.forName(System.getProperty("native.encoding", "UTF-8"))
        process.inputStream.bufferedReader(outputCharset).forEachLine { line ->
            println(line)
            if ("does not have repository with id 'mavenLocal'" in line) lacksMavenLocal = true
        }
        process.waitFor()
    }
    if (lacksMavenLocal) {
        fail(
            "The plugin needs Maven Local as a repository of '$moduleName', no matter where you want to publish. " +
                    "Add this to its module.yaml:\n\n" +
                    "repositories:\n" +
                    "  - url: mavenLocal\n" +
                    "    publish: true\n"
        )
    }
    if (exitCode != 0) {
        fail(
            "'./kotlin publish mavenLocal --module $moduleName' failed, see its output above. " +
                    "The plugin repacks what this command publishes."
        )
    }
    if (!target.file(".module").exists()) {
        fail("The toolchain published something else than the expected module $target. Look for it in ${target.repository}")
    }
}

private const val JVM_OPTIONS = "KOTLIN_CLI_JAVA_OPTIONS"

private fun findToolchainWrapper(projectDir: Path): Path {
    System.getenv("KOTLIN_CLI_WRAPPER_PATH")?.takeIf { it.isNotBlank() }?.let { return Path(it) }
    val isWindows = System.getProperty("os.name").startsWith("Windows")
    return projectDir.resolve(if (isWindows) "kotlin.bat" else "kotlin")
}

/**
 * Makes libraries that exist nowhere but in [mavenLocal] available in the repository of [target].
 *
 * Otherwise, redirecting Maven Local would break modules that depend on such libraries.
 */
internal fun linkInstalledLibraries(mavenLocal: Path, target: MavenModule) {
    if (!mavenLocal.isDirectory()) return
    val targetGroupDirectory = target.directory.parent.parent

    Files.walkFileTree(mavenLocal, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            // Only installed libraries have this file, as opposed to those that Maven downloaded.
            if (!dir.resolve("maven-metadata-local.xml").exists()) return FileVisitResult.CONTINUE

            val copy = target.repository.resolve(mavenLocal.relativize(dir).pathString)
            // The toolchain is about to write into the target directory, which must never lead to the real Maven Local.
            when {
                target.directory.parent == copy -> {}
                target.directory.startsWith(copy) -> return FileVisitResult.CONTINUE
                copy.parent == targetGroupDirectory && copy.name.startsWith("${target.artifactId}-") ->
                    if (!isPlatformSuffix(copy.name.removePrefix("${target.artifactId}-"))) copyDirectory(dir, copy)
                else -> linkOrCopyDirectory(dir, copy)
            }
            return FileVisitResult.SKIP_SUBTREE
        }

        override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
    })
}

private val platformSuffix =
    Regex("jvm|android|js|wasm-(js|wasi)|(androidnative|ios|linux|macos|mingw|tvos|watchos)(simulator|device)?(arm|x)\\w+")

/** Whether the module `<library>-<suffix>` holds a platform of the library, such as `linuxx64` or `iossimulatorarm64`. */
internal fun isPlatformSuffix(suffix: String): Boolean = platformSuffix.matches(suffix)

private fun linkOrCopyDirectory(source: Path, copy: Path) {
    copy.createParentDirectories()
    try {
        copy.createSymbolicLinkPointingTo(source)
    } catch (_: IOException) {
        copyDirectory(source, copy) // Windows allows symbolic links only in developer mode
    }
}

@OptIn(ExperimentalPathApi::class)
private fun copyDirectory(source: Path, copy: Path) {
    copy.createParentDirectories()
    source.copyToRecursively(copy, followLinks = true, overwrite = true)
}

package karpublish

import java.nio.file.Path
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.writeText

/**
 * Writes a tiny library for JVM, Android, JS and Linux in the standard multiplatform format, the way the toolchain
 * publishes it.
 */
internal fun writeStandardLibrary(repository: Path, version: String = "1.0.0"): MavenModule {
    val root = MavenModule(repository, "com.example", "lib", version)
    root.directory.createDirectories()
    writeZip(
        root.file(".jar"),
        "META-INF/MANIFEST.MF" to "manifest",
        "META-INF/kotlin-project-structure-metadata.json" to "structure",
        "commonMain/default/manifest" to "common",
        "nativeMain-cinterop/com.example_lib-cinterop-c/default/manifest" to "commonized",
    )
    writeZip(root.file("-sources.jar"), "META-INF/MANIFEST.MF" to "manifest", "commonMain/Lib.kt" to "common source")
    root.file("-kotlin-tooling-metadata.json").writeText("tooling")
    root.file(".pom").writeText("<project><packaging>pom</packaging></project>")
    root.file(".module").writeText(
        moduleFile(
            variant("metadataApiElements", "kotlin-metadata", "common", files = listOf("lib-$version.jar")),
            variant("metadataSourcesElements", "kotlin-runtime", "common", category = "documentation"),
            variant("swiftPMDependenciesMetadataElements", "swiftPMDependenciesMetadata", null, files = listOf("swift.json")),
            variant("jvmApiElements-published", "java-api", "jvm", availableAt = "lib-jvm"),
            variant("androidApiElements-published", "java-api", "androidJvm", availableAt = "lib-android"),
            variant("jsApiElements-published", "kotlin-api", "js", availableAt = "lib-js"),
            variant("jsResourcesElements-published", "kotlin-multiplatformresourcesjs", "js", availableAt = "lib-js"),
            variant("jsSourcesElements-published", "kotlin-runtime", "js", "documentation", availableAt = "lib-js"),
            variant("linuxX64ApiElements-published", "kotlin-api", "native", availableAt = "lib-linuxx64"),
        )
    )

    val jvm = root.copy(artifactId = "lib-jvm")
    jvm.directory.createDirectories()
    jvm.file(".jar").writeText("classes")
    jvm.file(".pom").writeText("jvm pom")
    jvm.file(".module").writeText(moduleFile(variant("jvmApiElements-published", "java-api", "jvm")))
    jvm.directory.resolve("_remote.repositories").writeText("bookkeeping")

    val android = root.copy(artifactId = "lib-android")
    android.directory.createDirectories()
    android.file(".aar").writeText("android classes")
    android.file(".pom").writeText("android pom")
    android.file(".module").writeText(moduleFile(variant("androidApiElements-published", "java-api", "androidJvm")))

    val js = root.copy(artifactId = "lib-js")
    js.directory.createDirectories()
    writeZip(js.file(".klib"), "default/manifest" to "js klib")
    writeZip(js.file("-kotlin_resources.kotlin_resources.zip"), "files/text.txt" to "resource")
    writeZip(js.file("-sources.jar"), "META-INF/MANIFEST.MF" to "manifest", "commonMain/Lib.kt" to "common source", "jsMain/Js.kt" to "js source")
    writeZip(js.file("-javadoc.jar"), "README.md" to "no javadoc")
    js.file(".pom").writeText("js pom")
    val resources = "lib-js-$version-kotlin_resources.kotlin_resources.zip"
    js.file(".module").writeText(
        moduleFile(
            variant("jsApiElements-published", "kotlin-api", "js", files = listOf("lib-js-$version.klib"), dependency = "stdlib-js"),
            variant("jsResourcesElements-published", "kotlin-multiplatformresourcesjs", "js", files = listOf(resources)),
            variant("jsSourcesElements-published", "kotlin-runtime", "js", "documentation", files = listOf("lib-js-$version-sources.jar")),
        )
    )

    val linux = root.copy(artifactId = "lib-linuxx64")
    linux.directory.createDirectories()
    writeZip(linux.file(".klib"), "default/manifest" to "linux klib", "default/targets/linux_x64/included/" to "")
    writeZip(linux.file("-cinterop-c.klib"), "default/manifest" to "linux cinterop")
    linux.file(".pom").writeText("linux pom")
    val klibs = listOf("lib-linuxx64-$version.klib", "lib-linuxx64-$version-cinterop-c.klib")
    linux.file(".module").writeText(moduleFile(variant("linuxX64ApiElements-published", "kotlin-api", "native", files = klibs)))
    return root
}

private fun moduleFile(vararg variants: String) =
    """{ "formatVersion": "1.1", "component": { "module": "lib" }, "variants": [ ${variants.joinToString()} ] }"""

private fun variant(
    name: String,
    usage: String,
    platformType: String?,
    category: String = "library",
    files: List<String> = emptyList(),
    availableAt: String? = null,
    dependency: String? = null,
): String {
    val attributes = buildMap {
        put("org.gradle.category", category)
        put("org.gradle.usage", usage)
        platformType?.let { put("org.jetbrains.kotlin.platform.type", it) }
        if (platformType == "native") put("org.jetbrains.kotlin.native.target", "linux_x64")
        if (platformType == "native") put("artifactType", "org.jetbrains.kotlin.klib")
        if (platformType != "native") put("org.gradle.libraryelements", "jar")
    }
    return buildString {
        append("""{ "name": "$name", "attributes": { """)
        append(attributes.entries.joinToString { """"${it.key}": "${it.value}"""" })
        append(" }")
        if (dependency != null) append(""", "dependencies": [ { "group": "g", "module": "$dependency" } ]""")
        if (files.isNotEmpty()) append(files.joinToString(prefix = """, "files": [""", postfix = "]") { """{ "name": "x", "url": "$it" }""" })
        if (availableAt != null) append(""", "available-at": { "url": "x", "module": "$availableAt" }""")
        append(" }")
    }
}

internal fun writeZip(file: Path, vararg entries: Pair<String, String>): Path {
    ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, content) in entries) zip.putEntry(name) { zip.write(content.toByteArray()) }
    }
    return file
}

internal fun namesOf(files: List<PublishedFile>): List<String> = files.map { it.path.name }

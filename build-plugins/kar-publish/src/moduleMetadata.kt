package karpublish

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.name
import kotlin.io.path.readText

// Gradle Module Metadata (the published `.module` files) tells Gradle and the Kotlin Toolchain which file to use for
// which platform. Spec: https://github.com/gradle/gradle/blob/master/platforms/documentation/docs/src/docs/design/gradle-module-metadata-latest-specification.md

@OptIn(ExperimentalSerializationApi::class)
private val json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

internal fun readModuleMetadata(file: Path): JsonObject = json.parseToJsonElement(file.readText()).jsonObject

internal fun JsonObject.toModuleMetadataText(): String = json.encodeToString(JsonObject.serializer(), this) + "\n"

/** The variants of a module: one for each combination of platform and purpose (API, runtime, sources, resources). */
internal val JsonObject.variants: List<JsonObject>
    get() = this["variants"]?.jsonArray.orEmpty().map { it.jsonObject }

internal val JsonObject.variantName: String
    get() = getValue("name").jsonPrimitive.content

internal val JsonObject.variantAttributes: Map<String, String>
    get() = this["attributes"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content }

/** The URLs of the variant's files. They are plain file names, because the files are next to the `.module` file. */
internal val JsonObject.fileUrls: List<String>
    get() = this["files"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("url").jsonPrimitive.content }

/** The artifact ID of the module that a root variant delegates to, or null if the root module has the files itself. */
internal val JsonObject.delegateArtifactId: String?
    get() = this["available-at"]?.jsonObject?.getValue("module")?.jsonPrimitive?.content

internal val Map<String, String>.isResources: Boolean
    // `kotlin-multiplatformresources` for native platforms, `kotlin-multiplatformresourcesjs` for JS and Wasm
    get() = this["org.gradle.usage"].orEmpty().startsWith("kotlin-multiplatformresources")

internal val Map<String, String>.isSources: Boolean
    get() = this["org.gradle.category"] == "documentation"

/**
 * The name of the platform's directory inside a KAR, or null for platforms that aren't stored there (JVM and Android).
 */
internal fun platformNameInKar(variantAttributes: Map<String, String>): String? =
    when (val type = variantAttributes["org.jetbrains.kotlin.platform.type"]) {
        "js" -> "js"
        "wasm" -> "wasm" + variantAttributes.getValue("org.jetbrains.kotlin.wasm.target").capitalize()
        "native" -> nativePlatformName(variantAttributes.getValue("org.jetbrains.kotlin.native.target"))
        "jvm", "androidJvm", "common" -> null
        else -> fail("Can't pack a KAR for the unknown platform type '$type'")
    }

/** Turns `ios_simulator_arm64` into `iosSimulatorArm64`, and `android_arm64` into `androidNativeArm64`. */
private fun nativePlatformName(konanTarget: String): String {
    val words = konanTarget.split('_')
    val family = if (words.first() == "android") "androidNative" else words.first()
    return family + words.drop(1).joinToString("") { it.capitalize() }
}

private fun String.capitalize() = replaceFirstChar { it.uppercaseChar() }

/** Describes [file] the way variants list their files. */
internal fun describeFile(file: Path, name: String): JsonObject = buildJsonObject {
    put("name", name)
    put("url", file.name)
    put("size", file.fileSize())
    put("sha512", file.checksum("SHA-512"))
    put("sha256", file.checksum("SHA-256"))
    put("sha1", file.checksum("SHA-1"))
    put("md5", file.checksum("MD5"))
}

/**
 * Turns the metadata of a standard root module into that of a KAR publication.
 *
 * In the standard format, the root module delegates to one module per platform. With a KAR, only JVM and Android stay
 * separate. The variants of the platforms in [packedPlatforms] (metadata by artifact ID) move into the root module,
 * where they all point to the same [kar] and [sources].
 */
internal fun karModuleMetadata(
    root: MavenModule,
    rootMetadata: JsonObject,
    packedPlatforms: Map<String, JsonObject>,
    kar: JsonObject,
    sources: JsonObject?,
): JsonObject {
    val variants = rootMetadata.variants.map { variant ->
        val platformArtifactId = variant.delegateArtifactId
        val platform = packedPlatforms[platformArtifactId]
        when {
            platform != null -> {
                val platformVariant = platform.variants.singleOrNull { it.variantName == variant.variantName }
                    ?: fail("The published module $platformArtifactId has no variant '${variant.variantName}'")
                platformVariant.with(
                    "attributes" to karAttributes(platformVariant.variantAttributes),
                    "files" to filesOf(platformVariant, kar, sources),
                    // Without the capability of the replaced module, Gradle can't tell that a dependency on that
                    // module (from a library that uses an older, standard version) and this one exclude each other.
                    "capabilities" to JsonArray(
                        listOf(capability(root, root.artifactId), capability(root, platformArtifactId.orEmpty()))
                    ),
                )
            }

            variant.variantAttributes["org.jetbrains.kotlin.platform.type"] == "common" -> variant.with(
                "name" to JsonPrimitive(variant.variantName.removeSuffix("-published") + "-published"),
                "attributes" to karAttributes(variant.variantAttributes),
                "files" to filesOf(variant, kar, sources),
            )

            else -> variant
        }
    }
    return rootMetadata.with("variants" to JsonArray(variants))
}

private fun filesOf(variant: JsonObject, kar: JsonObject, sources: JsonObject?): JsonArray =
    if (variant.variantAttributes.isSources) JsonArray(listOfNotNull(sources)) else JsonArray(listOf(kar))

/** Adjusts the attributes to those that Kotlin's Gradle plugin publishes for a KAR. */
private fun karAttributes(attributes: Map<String, String>): JsonObject {
    val result = attributes.toSortedMap()
    // Both describe a plain klib, not an archive that has to be unpacked first.
    result.remove("artifactType")
    if (!attributes.isResources) result.remove("org.gradle.libraryelements")

    if (attributes["org.jetbrains.kotlin.platform.type"] == "js") result["org.jetbrains.kotlin.js.compiler"] = "ir"
    // This attribute is what makes consumers treat the file as a KAR.
    if (!attributes.isSources) result["org.jetbrains.kotlin.kar.compression.method"] = "xz"
    return JsonObject(result.mapValues { JsonPrimitive(it.value) })
}

private fun capability(root: MavenModule, name: String): JsonObject = buildJsonObject {
    put("group", root.group)
    put("name", name)
    put("version", root.version)
}

private fun JsonObject.with(vararg changes: Pair<String, JsonElement>): JsonObject = JsonObject(this + changes)

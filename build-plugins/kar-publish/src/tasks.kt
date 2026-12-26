package karpublish

import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.fileSize
import kotlin.io.path.name

/**
 * Builds the module and writes its KAR publication into [karRepository], which has the layout of a Maven repository.
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction(ExecutionAvoidance.Disabled) // The nested toolchain run finds out what has to be rebuilt.
fun packKar(
    moduleName: String,
    @Input(inferTaskDependency = false) projectDir: Path,
    group: String?,
    artifactId: String?,
    version: String?,
    @Output temporaryDir: Path,
    @Output karRepository: Path,
) {
    if (group == null || version == null) {
        fail("Set 'settings.publishing.group' and 'settings.publishing.version' in the module.yaml of '$moduleName'.")
    }
    temporaryDir.deleteRecursively()
    karRepository.deleteRecursively()
    try {
        val standard = MavenModule(temporaryDir, group, artifactId ?: moduleName, version)
        publishInStandardFormat(moduleName, projectDir, standard)
        val kar = repackAsKar(standard, karRepository)
        println("Packed ${kar.platformNames.sorted().joinToString()} into ${kar.file.name} (${kar.file.fileSize()} bytes)")
        println("The publication is in $karRepository")
    } finally {
        temporaryDir.deleteRecursively()
    }
}

@TaskAction(ExecutionAvoidance.Disabled)
fun publishKarToMavenLocal(@Input karRepository: Path) {
    val modules = findModules(karRepository)
    val mavenLocal = findMavenLocal()
    installToMavenLocal(modules, mavenLocal)
    println("Published ${modules.joinToString()} to Maven Local ($mavenLocal)")
}

@OptIn(ExperimentalPathApi::class)
@TaskAction(ExecutionAvoidance.Disabled)
fun publishKarToRepository(
    @Input karRepository: Path,
    @Input(inferTaskDependency = false) repository: RemoteRepository?,
    sign: Boolean,
    @Output temporaryDir: Path,
) {
    if (repository == null) {
        fail(
            "Tell the plugin in module.yaml where to upload the library:\n\n" +
                    "plugins:\n" +
                    "  kar-publish:\n" +
                    "    enabled: true\n" +
                    "    repository:\n" +
                    "      url: https://maven.example.com/releases\n"
        )
    }
    temporaryDir.deleteRecursively()
    val modules = findModules(karRepository)
    deployToRepository(modules, repository, if (sign) PgpSigner.fromEnvironment() else null, temporaryDir)
    println("Published ${modules.joinToString()} to ${repository.url}")
    if (modules.any { it.isSnapshot }) {
        println("Gradle can use this snapshot, but Kotlin Toolchain 0.15.0 can't download snapshots of KARs.")
    }
}

/**
 * Signs the publication and writes it into [bundle], the zip file that Maven Central takes as one deployment.
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction(ExecutionAvoidance.Disabled)
fun packKarForMavenCentral(
    @Input karRepository: Path,
    @Output temporaryDir: Path,
    @Output bundle: Path,
) {
    temporaryDir.deleteRecursively()
    bundle.deleteIfExists()
    val modules = findModules(karRepository)
    try {
        createCentralBundle(modules, PgpSigner.fromEnvironment(), bundle, temporaryDir)
    } finally {
        temporaryDir.deleteRecursively()
    }
    println("Packed ${modules.joinToString()} for Maven Central (${bundle.fileSize()} bytes)")
    println("The bundle is $bundle")
}

@TaskAction(ExecutionAvoidance.Disabled)
fun publishKarToMavenCentral(
    @Input bundle: Path,
    publishingMode: String,
) {
    val publishAutomatically = publishingMode == "auto"
    val portal = CentralPortal.fromEnvironment()

    println("Uploading $bundle to Maven Central")
    val deploymentId = portal.upload(bundle, publishAutomatically)
    println("Maven Central checks the upload now. Its deployment ID is $deploymentId")
    portal.waitFor(deploymentId, publishAutomatically)
    if (!publishAutomatically) {
        println("Release or drop the deployment at https://central.sonatype.com/publishing/deployments")
    }
}

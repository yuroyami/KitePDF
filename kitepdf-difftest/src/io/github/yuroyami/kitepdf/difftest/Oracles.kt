package io.github.yuroyami.kitepdf.difftest

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue

/** This value, or a skipped test when it is missing: an absent fixture reads SKIPPED, not PASSED (#44). */
public fun <T : Any> T?.orSkip(what: String): T {
    assumeTrue("$what is not available here, skipping.", this != null)
    return this!!
}

/**
 * This program, schema or font from outside, or a skipped test when it is missing. CI has them all and
 * sets KITEPDF_REQUIRE_ORACLES=1, which makes a missing one fail the test instead, so a run that lost its
 * tools does not go green with the oracle tests skipped (#688).
 */
public fun <T : Any> T?.orOracle(what: String): T {
    if (this == null && System.getenv("KITEPDF_REQUIRE_ORACLES") == "1") {
        throw AssertionError("$what is missing, and KITEPDF_REQUIRE_ORACLES=1 requires it")
    }
    return orSkip(what)
}

/** What a program from outside printed. Its output stays as bytes, because it can be an image. */
public class OracleRun(public val exitCode: Int, public val output: ByteArray, public val errors: String) {
    /** The output as UTF-8 text. */
    public val text: String get() = output.decodeToString()
}

/**
 * The programs, schemas and fonts from outside that check what KitePDF writes. Each call gives null for
 * what is not here, and [orOracle] turns that into a skipped test, or into a failed one on CI.
 */
public object Oracles {

    /** The program [name] on the `PATH`. */
    public fun program(name: String): File? =
        System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }.map { File(it, name) }.firstOrNull { it.isFile && it.canExecute() }

    /** A Python that has [modules]: the one of [PdfiumOracle], which CI sets with `PDFIUM_PYTHON`, or `python3`. */
    public fun python(vararg modules: String): File? =
        listOfNotNull(System.getenv("PDFIUM_PYTHON")?.let(::File), program("python3")).firstOrNull { python ->
            runCatching { run(python.path, "-I", "-c", "import ${modules.joinToString()}").exitCode == 0 }.getOrDefault(false)
        }

    /** The folder that the environment variable [variable] names, when it holds [file]. */
    public fun folder(variable: String, file: String): File? =
        System.getenv(variable)?.let(::File)?.takeIf { File(it, file).isFile }

    /**
     * The first of [names] among the fonts of MuPDF in `mupdf-master/resources/fonts`, which CI checks out,
     * and then among the fonts of the system. A test names more than one when any of them serves it.
     */
    public fun font(vararg names: String): File? = names.firstNotNullOfOrNull { fonts[it] }

    private val fonts: Map<String, File> by lazy {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "mupdf-master/resources/fonts").isDirectory }
        val folders = listOfNotNull(File("/usr/share/fonts"), root?.let { File(it, "mupdf-master/resources/fonts") })
        // A later folder wins.
        folders.flatMap { folder -> folder.walkTopDown().filter { it.isFile }.sortedByDescending { it.path } }.associateBy { it.name }
    }

    /** Runs [command]. The output goes through files, so that a full pipe cannot stop the program before its time is up. */
    public fun run(vararg command: String, timeoutSeconds: Long = 60): OracleRun {
        val out = File.createTempFile("kite-oracle-", ".out")
        val err = File.createTempFile("kite-oracle-", ".err")
        try {
            val process = ProcessBuilder(*command).redirectOutput(out).redirectError(err).start()
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw AssertionError("${command.joinToString(" ").take(200)} did not end in $timeoutSeconds s")
            }
            return OracleRun(process.exitValue(), out.readBytes(), err.readText())
        } finally {
            out.delete()
            err.delete()
        }
    }
}

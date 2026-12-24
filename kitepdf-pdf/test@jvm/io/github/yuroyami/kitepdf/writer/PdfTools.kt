package io.github.yuroyami.kitepdf.writer

import java.io.File
import java.util.concurrent.TimeUnit

/** Other programs that read a PDF, for tests of files that KitePDF wrote. */
internal object PdfTools {

    class Run(val exitCode: Int, val output: ByteArray, val errors: String)

    fun run(vararg command: String): Run {
        val out = File.createTempFile("kite-tool-", ".out")
        val err = File.createTempFile("kite-tool-", ".err")
        try {
            val process = ProcessBuilder(*command).redirectOutput(out).redirectError(err).start()
            check(process.waitFor(60, TimeUnit.SECONDS)) { process.destroyForcibly(); "${command.first()} did not end" }
            return Run(process.exitValue(), out.readBytes(), err.readText())
        } finally {
            out.delete()
            err.delete()
        }
    }

    fun has(name: String): Boolean = runCatching { run(name, if (name == "qpdf") "--version" else "-v") }.isSuccess

    /** Whether Python has [module]. */
    fun python(module: String): Boolean = runCatching { run("python3", "-I", "-c", "import $module").exitCode == 0 }.getOrDefault(false)
}

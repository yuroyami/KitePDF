package io.github.yuroyami.kitepdf.difftest

import java.io.File
import java.net.URL
import java.net.URLClassLoader

/**
 * EPUBCheck, the validator of the W3C, from the jar that the environment variable `KITEPDF_EPUBCHECK`
 * names, with its `lib` folder beside it. It runs in this JVM, because a start of its own takes
 * longer than a check.
 */
public object EpubCheck {

    private val jar: File? by lazy { System.getenv("KITEPDF_EPUBCHECK")?.let(::File)?.takeIf { it.isFile } }

    private val run: ((Array<String>) -> Unit)? by lazy {
        jar?.let { file ->
            val urls = (listOf(file) + File(file.parentFile, "lib").listFiles().orEmpty().filter { it.extension == "jar" }).map { it.toURI().toURL() }
            val loader = URLClassLoader(urls.toTypedArray<URL>(), ClassLoader.getPlatformClassLoader())
            val type = loader.loadClass("com.adobe.epubcheck.tool.EpubChecker")
            val method = type.getMethod("run", Array<String>::class.java)
            val call: (Array<String>) -> Unit = { args ->
                val thread = Thread.currentThread()
                val before = thread.contextClassLoader
                thread.contextClassLoader = loader
                try { method.invoke(type.getConstructor().newInstance(), args) } finally { thread.contextClassLoader = before }
            }
            call
        }
    }

    /** Skips the test when EPUBCheck is not here, or fails it on CI. */
    public fun require() { jar.orOracle("EPUBCheck (KITEPDF_EPUBCHECK)") }

    /** The errors and warnings about [book], each as its id, its message and the first place of it. */
    @Synchronized
    public fun findings(book: ByteArray): List<String> {
        require()
        val file = File.createTempFile("kitepdf", ".epub")
        val report = File.createTempFile("kitepdf", ".json")
        try {
            file.writeBytes(book)
            report.delete()
            run!!(arrayOf(file.path, "-q", "-j", report.path))
            check(report.isFile) { "EPUBCheck wrote no report" }
            val text = report.readText()
            check("\"checker\"" in text) { "this is no report of EPUBCheck" }
            return MESSAGE.findAll(text).filter { it.groupValues[2] in SEVERE }.map { m ->
                val place = PLACE.find(text, m.range.last)?.takeIf { it.range.first - m.range.last < 200 }
                "${m.groupValues[2]} ${m.groupValues[1]}: ${m.groupValues[3]}" + place?.let { " [${it.groupValues[1]}:${it.groupValues[2]}]" }.orEmpty()
            }.toList()
        } finally {
            file.delete()
            report.delete()
        }
    }

    private val SEVERE = setOf("FATAL", "ERROR", "WARNING")
    private val MESSAGE = Regex("\"ID\"\\s*:\\s*\"([^\"]+)\",\\s*\"severity\"\\s*:\\s*\"([A-Z]+)\",\\s*\"message\"\\s*:\\s*\"((?:[^\"\\\\]++|\\\\.)*+)\"")
    private val PLACE = Regex("\"path\"\\s*:\\s*\"([^\"]*)\",\\s*\"line\"\\s*:\\s*(-?\\d+)")
}

package io.github.yuroyami.kitepdf.nativerenderer.difftest

import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.toRaster
import io.github.yuroyami.kitepdf.nativerenderer.AwtPdfRasterizer
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfImage
import io.github.yuroyami.kitepdf.writer.StandardFont
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.Random
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.test.Test
import org.junit.Assume.assumeTrue

/**
 * Lightweight performance benchmark: the evidence behind the "efficient"
 * claim, which was previously unmeasured.
 *
 * Measures open/parse, render, text extraction, and write throughput on
 * representative inputs, and pits KitePDF's pure-Kotlin Flate codec against the
 * JVM's native `java.util.zip` for ratio and speed. Pure-Kotlin portability is
 * the design goal, so JDK zlib being faster / tighter is expected. The point
 * is to know by how much.
 *
 * Opt-in (it's slow + perf numbers are noisy in CI): run with
 *   KITEPDF_BENCH=true ./kotlin test -m kitepdf-native-renderer -p jvm --include-classes='*BenchmarkTest*'
 * (an environment variable, which reaches the test JVM without --jvm-args).
 * Writes `build/benchmark/report.md`.
 */
class BenchmarkTest {

    @Test
    fun benchmarks() {
        val enabled = System.getenv("KITEPDF_BENCH") == "true" || System.getProperty("kitepdf.bench") == "true"
        // Skipped, not passed, when nobody asked for it (#191).
        assumeTrue("Run with KITEPDF_BENCH=true to enable the performance benchmark.", enabled)
        val md = StringBuilder()
        md.appendLine("# KitePDF performance benchmark").appendLine()
        // bench keeps the fastest run, so the header names that statistic (#699).
        val scale = (System.getenv("KITEPDF_BENCH_SCALE")?.toIntOrNull() ?: 1).coerceAtLeast(1)
        md.appendLine("Fastest of the timed runs after warmup (warmups and runs times KITEPDF_BENCH_SCALE = $scale). Lower ms = faster.").appendLine()

        benchReadPath(md)
        benchPlainKotlin(md)
        benchWritePath(md)
        benchCodec(md)

        val out = File(System.getProperty("kitepdf.bench.out") ?: "build/benchmark").apply { mkdirs() }
        File(out, "report.md").writeText(md.toString())
        println("[bench] report: ${File(out, "report.md").absolutePath}")
        println(md.toString())
    }

    /* ─── Read path: open / render / extract ─────────────────────────────── */

    private fun benchReadPath(md: StringBuilder) {
        val docs = corpusFiles().take(4)
        md.appendLine("## Read path (real-world corpus)").appendLine()
        if (docs.isEmpty()) { md.appendLine("_no corpus found_").appendLine(); return }
        md.appendLine("| Doc | Size KB | open ms | render p0 ms | extractText p0 ms |")
        md.appendLine("|---|---:|---:|---:|---:|")
        for (f in docs) {
            val bytes = f.readBytes()
            val openMs = bench(3, 7) { KitePDF.open(bytes) }
            val doc = KitePDF.open(bytes)
            val page = doc.pages.firstOrNull()
            val renderMs = if (page != null) bench(2, 5) { AwtPdfRasterizer.renderToImage(page, scale = 96.0 / 72.0) } else Double.NaN
            val extractMs = if (page != null) bench(2, 5) { page.extractText() } else Double.NaN
            md.appendLine("| ${f.nameWithoutExtension.take(28)} | ${f.length() / 1024} | ${fmt(openMs)} | ${fmt(renderMs)} | ${fmt(extractMs)} |")
        }
        md.appendLine()
    }

    /* ─── The image of common code next to AWT's (#1387) ─────────────────── */

    private fun benchPlainKotlin(md: StringBuilder) {
        val text = corpusFiles().firstOrNull { it.nameWithoutExtension == "public-joss-10604" } ?: return
        val textPage = PdfDocument.open(text.readBytes()).pages[2]
        // An A4 page scanned at 300 dpi.
        val scan = PdfBuilder().page(595.0, 842.0) {
            drawImage(PdfImage.jpeg(AwtPdfRasterizer.encodeToJpeg(textPage, scale = 300.0 / 72.0)), 0.0, 0.0, 595.0, 842.0)
        }.build()
        // 60,000 pieces of contour lines, 3,000 filled plots.
        val random = Random(7)
        val map = PdfBuilder().page(842.0, 595.0) {
            repeat(3_000) {
                setFillRgb(random.nextDouble(), random.nextDouble(), random.nextDouble())
                rectangle(random.nextDouble() * 820, random.nextDouble() * 580, 14.0, 9.0).fill()
            }
            setLineWidth(0.3)
            repeat(1_500) {
                var x = random.nextDouble() * 842
                var y = random.nextDouble() * 595
                moveTo(x, y)
                repeat(40) { x += random.nextDouble() * 8 - 3; y += random.nextDouble() * 8 - 4; lineTo(x, y) }
                stroke()
            }
        }.build()
        md.appendLine("## A page at scale 2: common code next to AWT").appendLine()
        md.appendLine("| Page | KitePage.toRaster ms | AwtPdfRasterizer ms |")
        md.appendLine("|---|---:|---:|")
        for ((name, page) in listOf("text" to textPage, "scan" to PdfDocument.open(scan).pages[0], "map" to PdfDocument.open(map).pages[0])) {
            val own = bench(5, 9) { page.toRaster(scale = 2.0) }
            val awt = bench(5, 9) { AwtPdfRasterizer.renderToImage(page, scale = 2.0) }
            md.appendLine("| $name | ${fmt(own)} | ${fmt(awt)} |")
        }
        md.appendLine()
    }

    /* ─── Write path: from-scratch / incremental / rewrite ───────────────── */

    private fun benchWritePath(md: StringBuilder) {
        md.appendLine("## Write path").appendLine()
        md.appendLine("| Operation | ms | output KB |")
        md.appendLine("|---|---:|---:|")

        var built = ByteArray(0)
        val buildMs = bench(2, 5) {
            built = PdfBuilder().apply {
                repeat(50) { i ->
                    page { text(StandardFont.Helvetica, 12.0, 72.0, 720.0, "Generated page ${i + 1}, benchmark body line.") }
                }
            }.build()
        }
        md.appendLine("| PdfBuilder 50 pages (build) | ${fmt(buildMs)} | ${built.size / 1024} |")

        // Incremental edit + GC rewrite on a real doc (first corpus file, else the built one).
        val base = corpusFiles().firstOrNull()?.readBytes() ?: built
        val incMs = bench(2, 5) { KitePDF.open(base).edit().apply { setInfo(title = "bench") }.saveIncremental() }
        val rewriteMs = bench(2, 5) { KitePDF.open(base).edit().saveRewritten() }
        val incBytes = KitePDF.open(base).edit().apply { setInfo(title = "bench") }.saveIncremental()
        val rwBytes = KitePDF.open(base).edit().saveRewritten()
        md.appendLine("| Incremental setInfo + save | ${fmt(incMs)} | ${incBytes.size / 1024} |")
        md.appendLine("| Full GC rewrite (saveRewritten) | ${fmt(rewriteMs)} | ${rwBytes.size / 1024} |")
        md.appendLine()
    }

    /* ─── Codec: KitePDF Flate vs JDK java.util.zip ──────────────────────── */

    private fun benchCodec(md: StringBuilder) {
        md.appendLine("## Flate codec: KitePDF (pure-Kotlin) vs JDK java.util.zip").appendLine()
        // Payloads with the entropy of real PDF streams, not one repeated string (#189).
        for ((label, payload) in listOf("Content stream" to contentStreamPayload(), "Image samples" to imageSamplePayload())) {
            var kiteEnc = ByteArray(0)
            var jdkEnc = ByteArray(0)
            val kiteEncMs = bench(1, 3) { kiteEnc = Zlib.encode(payload) }
            val jdkEncMs = bench(1, 3) { jdkEnc = jdkDeflate(payload) }
            // Decode the JDK-compressed bytes, so both decoders read identical input.
            val kiteDecMs = bench(2, 5) { Zlib.decode(jdkEnc) }
            val jdkDecMs = bench(2, 5) { jdkInflate(jdkEnc) }

            fun pct(n: Int) = "%.1f%%".format(n * 100.0 / payload.size)
            md.appendLine("### $label, ${payload.size / 1024} KB").appendLine()
            md.appendLine("| Metric | KitePDF | JDK | Ratio (Kite/JDK) |")
            md.appendLine("|---|---:|---:|---:|")
            md.appendLine("| Compressed size | ${kiteEnc.size / 1024} KB (${pct(kiteEnc.size)}) | ${jdkEnc.size / 1024} KB (${pct(jdkEnc.size)}) | ${"%.2f×".format(kiteEnc.size.toDouble() / jdkEnc.size)} |")
            md.appendLine("| Encode time | ${fmt(kiteEncMs)} ms | ${fmt(jdkEncMs)} ms | ${"%.1f×".format(kiteEncMs / jdkEncMs)} |")
            md.appendLine("| Decode time | ${fmt(kiteDecMs)} ms | ${fmt(jdkDecMs)} ms | ${"%.1f×".format(kiteDecMs / jdkDecMs)} |")
            md.appendLine()
        }
        md.appendLine("_Encode ratio > 1× = larger output (KitePDF uses fixed-Huffman, no dynamic Huffman yet). " +
            "Time ratio > 1× = slower than native zlib (expected for pure-Kotlin)._")
        md.appendLine()
    }

    /** A content stream with varied coordinates, colours, text and image placements, as pages draw them. */
    private fun contentStreamPayload(): ByteArray {
        val rnd = java.util.Random(42)
        val words = listOf("the", "page", "render", "stream", "font", "glyph", "colour", "table", "figure", "chapter")
        fun n(max: Double) = String.format(Locale.ROOT, "%.2f", rnd.nextDouble() * max)
        val sb = StringBuilder()
        while (sb.length < 256 * 1024) {
            when (rnd.nextInt(4)) {
                0 -> sb.append("${n(612.0)} ${n(792.0)} m ${n(612.0)} ${n(792.0)} l S\n")
                1 -> {
                    val text = List(1 + rnd.nextInt(6)) { words[rnd.nextInt(words.size)] }.joinToString(" ")
                    sb.append("BT /F${rnd.nextInt(4)} ${8 + rnd.nextInt(10)} Tf ${n(612.0)} ${n(792.0)} Td ($text) Tj ET\n")
                }
                2 -> sb.append("${n(1.0)} ${n(1.0)} ${n(1.0)} rg ${n(612.0)} ${n(792.0)} ${n(200.0)} ${n(200.0)} re f\n")
                else -> sb.append("q ${n(300.0)} 0 0 ${n(300.0)} ${n(612.0)} ${n(792.0)} cm /Im${rnd.nextInt(8)} Do Q\n")
            }
        }
        return sb.toString().encodeToByteArray()
    }

    /** 8-bit RGB samples shaped like a photo: smooth ramps plus sensor noise. */
    private fun imageSamplePayload(): ByteArray {
        val rnd = java.util.Random(7)
        val out = ByteArray(256 * 1024)
        for (i in out.indices) {
            val px = i / 3
            val x = px % 256
            val y = px / 256
            val base = (x + y * (i % 3 + 1)) % 256
            out[i] = (base + rnd.nextInt(9) - 4).coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun jdkDeflate(data: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION).apply { setInput(data); finish() }
        val out = ByteArrayOutputStream(data.size / 2)
        val buf = ByteArray(16384)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun jdkInflate(zlib: ByteArray): ByteArray {
        val inf = Inflater().apply { setInput(zlib) }
        val out = ByteArrayOutputStream(zlib.size * 3)
        val buf = ByteArray(16384)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && inf.needsInput()) break
            out.write(buf, 0, n)
        }
        inf.end()
        return out.toByteArray()
    }

    /* ─── Harness helpers ────────────────────────────────────────────────── */

    private fun bench(warmup: Int, iters: Int, block: () -> Unit): Double {
        // JIT needs far more than 2 warmups to stabilize; KITEPDF_BENCH_SCALE
        // multiplies both counts for trustworthy local measurement (CI keeps the
        // fast default of 1). Min, not median, of the timed runs. The fastest
        // run is the one least perturbed by GC/scheduling, the cleanest estimate.
        val scale = (System.getenv("KITEPDF_BENCH_SCALE")?.toIntOrNull() ?: 1).coerceAtLeast(1)
        repeat(warmup * scale) { block() }
        val n = iters * scale
        var best = Double.MAX_VALUE
        repeat(n) {
            val t = System.nanoTime(); block(); val dt = (System.nanoTime() - t) / 1e6
            if (dt < best) best = dt
        }
        return best
    }

    private fun fmt(ms: Double): String = if (ms.isNaN()) "n/a" else "%.2f".format(ms)

    private fun corpusFiles(): List<File> {
        val dir = System.getProperty("kitepdf.corpus")?.let { File(it) } ?: Corpus.repoCorpus("pdf")
        return dir?.takeIf { it.isDirectory }
            ?.listFiles { f -> f.extension.equals("pdf", true) }
            ?.sortedBy { it.name } ?: emptyList()
    }
}

package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.difftest.MutoolAcceptance
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/** MuPDF shows the value of a merged field whose appearance was out of date (#1404). */
class MergedFormMuPdfTest {

    // CI provides its pinned oracle only through MUTOOL (#260).
    private fun mutool(): String? =
        listOfNotNull(System.getenv("MUTOOL"), "/opt/homebrew/bin/mutool", "/usr/local/bin/mutool", "mutool")
            .firstOrNull { runCatching { ProcessBuilder(it, "-v").start().waitFor() }.getOrNull() == 0 }

    private fun form(entries: String) = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R] $entries /DA (/Helv 10 Tf 0 g) /DR << /Font << /Helv 7 0 R >> >> >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R 5 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (city) /V (NEWCITY) /Rect [10 150 110 170] /F 4 /AP << /N 6 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Ch /Ff 131072 /T (choice) /Opt [[(b) (Beta)]] /V (b) /Rect [10 100 110 120] /F 4 /AP << /N 6 0 R >> >>",
            TestPdf.stream("BT /Helv 10 Tf 2 5 Td (STALECITY) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 100 20] /Resources << /Font << /Helv 7 0 R >> >>"),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        ),
    )

    @Test
    fun mutool_shows_the_value_of_a_merged_field() {
        val mutool = mutool()
        assumeTrue("mutool", mutool != null)
        val source = form("/NeedAppearances true")
        // The target has no flag of its own: with one, mutool draws each choice field itself, and writes /V, not the text of the option.
        for (target in listOf(TestPdf.onePage(""), form(""))) {
            val merged = File.createTempFile("kitepdf-merged", ".pdf")
            try {
                merged.writeBytes(PdfDocument.open(target).edit().apply { mergeDocument(PdfDocument.open(source)) }.saveRewritten())
                val run = MutoolAcceptance.run(File(mutool!!), "draw", "-F", "txt", "-o", "-", merged.path, "2")
                MutoolAcceptance.assertAccepted(run, "the merged form")
                assertTrue("NEWCITY" in run.stdout && "Beta" in run.stdout && "STALECITY" !in run.stdout, run.stdout)
            } finally {
                merged.delete()
            }
        }
    }
}

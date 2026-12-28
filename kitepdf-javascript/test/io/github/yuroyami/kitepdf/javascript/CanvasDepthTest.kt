package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** A canvas keeps what is on it however many drawings, clips and copies come after (#1245). */
class CanvasDepthTest {

    private suspend fun run(script: String): List<String> = logOf(
        scripted("<canvas id=\"c\" width=\"60\" height=\"60\"></canvas>", "var x = $('#c').getContext('2d'); function at(a, b) { return x.getImageData(a, b, 1, 1).data.join(); }\n$script"),
        policy = patient,
    )

    private val operations = listOf(
        "source-over", "source-atop", "destination-over", "destination-out", "lighter", "xor", "multiply", "screen", "overlay", "darken",
        "lighten", "color-dodge", "color-burn", "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity",
    )

    /** The operations on pixels give what the operations on shapes give, with and without a clip, on an opaque drawing. */
    @Test
    fun an_operation_gives_the_same_on_shapes_and_on_pixels(): TestResult = scriptTest {
        val script = """
            var ops = ['source-in', 'source-out', 'source-atop', 'destination-in', 'destination-atop', 'destination-over', 'xor', 'lighter', 'copy'];
            function draw(op, clip, pixels) {
              x.reset(); x.fillStyle = '#0000ff'; x.fillRect(5, 5, 30, 30); x.fillStyle = '#00ff00'; x.fillRect(20, 5, 5, 30);
              if (pixels) x.putImageData(x.getImageData(0, 0, 60, 60), 0, 0);
              if (clip) { x.beginPath(); x.rect(0, 0, 60, 22); x.clip(); }
              x.globalCompositeOperation = op; x.fillStyle = 'rgba(255, 0, 0, 0.5)'; x.fillRect(15, 15, 30, 30);
              return x.getImageData(0, 0, 60, 60).data;
            }
            ops.forEach(function (op) { [false, true].forEach(function (clip) {
              var a = draw(op, clip, false), b = draw(op, clip, true), most = 0, inked = 0;
              for (var i = 0; i < a.length; i += 4) {
                inked += b[i + 3] > 0 ? 1 : 0;
                // The colour of a pixel counts by its alpha.
                for (var k = 0; k < 4; k++) most = Math.max(most, k === 3 ? Math.abs(a[i + 3] - b[i + 3]) : Math.abs(a[i + k] * a[i + 3] - b[i + k] * b[i + 3]) / 255);
              }
              if (most > 3 || inked === 0) log(op + ' ' + clip + ' differs by ' + most + ', inked ' + inked);
            }); });
            log('done');
        """.trimIndent()
        assertEquals(listOf("done"), run(script))
    }

    /** Two translucent colours mix as Compositing and Blending Level 1, 9.1 says. */
    @Test
    fun translucent_pixels_mix_by_the_formulas(): TestResult = scriptTest {
        val script = """
            var want = { 'source-atop': [128, 0, 128, 153], 'destination-atop': [102, 0, 153, 128], xor: [102, 0, 153, 128], 'source-in': [255, 0, 0, 77],
              'source-out': [255, 0, 0, 51], 'destination-in': [0, 0, 255, 77], 'destination-over': [64, 0, 191, 204], lighter: [128, 0, 153, 255] };
            Object.keys(want).forEach(function (op) {
              x.reset(); x.fillStyle = 'rgba(0, 0, 255, 0.6)'; x.fillRect(5, 5, 30, 30); x.putImageData(x.getImageData(0, 0, 60, 60), 0, 0);
              x.globalCompositeOperation = op; x.fillStyle = 'rgba(255, 0, 0, 0.5)'; x.fillRect(5, 5, 30, 30);
              var got = x.getImageData(20, 20, 1, 1).data;
              if (want[op].some(function (v, i) { return Math.abs(v - got[i]) > 2; })) log(op + ' ' + got.join());
            });
            log('done');
        """.trimIndent()
        assertEquals(listOf("done"), run(script))
    }

    /** A drawing after an operation on pixels lies over it, and the page shows both. */
    @Test
    fun a_shape_draws_over_the_pixels(): TestResult = scriptTest {
        val script = """
            x.fillStyle = '#0000ff'; x.fillRect(0, 0, 20, 20); x.globalCompositeOperation = 'lighter'; x.fillStyle = '#100000';
            for (var i = 0; i < 40; i++) x.fillRect(0, 0, 20, 20);
            x.globalCompositeOperation = 'source-over'; x.fillStyle = '#00ff00'; x.fillRect(10, 10, 5, 5);
            x.globalCompositeOperation = 'xor'; x.fillRect(12, 12, 1, 1);
            log(at(2, 2) + ' ' + at(11, 11) + ' ' + at(12, 12)); x.clearRect(0, 0, 60, 60); log(at(2, 2));
        """.trimIndent()
        assertEquals(listOf("255,0,255,255 0,255,0,255 0,0,0,0", "0,0,0,0"), run(script))
    }

    @Test
    fun an_operation_changes_nothing_that_it_does_not_reach(): TestResult = scriptTest {
        val script = operations.joinToString("\n") { op ->
            """
            x.reset(); x.fillStyle = '#0000ff'; x.fillRect(0, 0, 20, 20); x.globalCompositeOperation = '$op'; x.fillStyle = '#ff0000';
            var seen = []; for (var i = 1; i <= 100; i++) { x.fillRect(30, 30 + i % 20, 5, 1); if (i === 8 || i === 100) seen.push(at(10, 10)); }
            log('$op ' + seen.join(' '));
            """.trimIndent()
        }
        assertEquals(operations.map { "$it 0,0,255,255 0,0,255,255" }, run(script))
    }

    @Test
    fun a_thousand_operations_keep_the_canvas(): TestResult = scriptTest {
        for (op in operations) {
            val script = """
            x.fillStyle = '#0000ff'; x.fillRect(0, 0, 20, 20); x.globalCompositeOperation = '$op'; x.fillStyle = '#ff0000';
            for (var i = 1; i <= 1000; i++) x.fillRect(30, 30 + i % 20, 5, 1);
            log(at(10, 10));
            """.trimIndent()
            assertEquals(listOf("0,0,255,255"), run(script), op)
        }
    }

    @Test
    fun a_fill_inside_a_hundred_clips_draws(): TestResult = scriptTest {
        val script = """
            x.fillStyle = '#ff0000';
            x.save(); for (var i = 0; i < 100; i++) { x.beginPath(); x.rect(0, 0, 60 - i / 10, 60); x.clip(); }
            x.fillRect(0, 0, 60, 60); log(at(10, 10) + ' ' + at(55, 10)); x.restore(); x.clearRect(0, 0, 60, 60);
            for (var i = 0; i < 100; i++) { x.beginPath(); x.arc(30, 30, 25 - i / 10, 0, 7); x.clip(); }
            x.fillRect(0, 0, 60, 60); log(at(30, 30) + ' ' + at(30, 8) + ' ' + at(1, 1));
        """.trimIndent()
        assertEquals(listOf("255,0,0,255 0,0,0,0", "255,0,0,255 0,0,0,0 0,0,0,0"), run(script))
    }

    /** Trails and zooms draw the canvas onto itself on each frame. */
    @Test
    fun a_canvas_that_draws_itself_keeps_its_picture(): TestResult = scriptTest {
        val script = "x.fillStyle = '#0000ff'; x.fillRect(0, 0, 20, 20); for (var i = 0; i < 40; i++) x.drawImage(x.canvas, 0, 0); log(at(10, 10));"
        assertEquals(listOf("0,0,255,255"), run(script))
    }

    /** The back buffer of an animation replaces the frame before, and one with a clear pixel does not. */
    @Test
    fun a_canvas_drawn_over_another_hides_it_only_where_it_is_opaque(): TestResult = scriptTest {
        val script = """
            var b = document.createElement('canvas'), y = b.getContext('2d'); b.width = b.height = 60;
            function under(fill) { x.reset(); x.fillStyle = '#0000ff'; x.fillRect(0, 0, 60, 60); y.reset(); if (fill) { y.fillStyle = '#ff0000'; y.fillRect(0, 0, 60, 60); } }
            function show(name, a) { x.drawImage.apply(x, [b].concat(a || [0, 0])); log(name + ' ' + at(5, 5) + ' ' + at(50, 50)); }
            under(true); show('opaque'); under(false); show('blank');
            under(true); y.clearRect(0, 0, 10, 10); show('cleared');
            under(true); y.globalCompositeOperation = 'destination-out'; y.fillRect(0, 0, 10, 10); show('erased');
            under(true); y.globalCompositeOperation = 'source-in'; y.fillStyle = '#00ff00'; y.fillRect(0, 0, 10, 10); show('source-in');
            under(true); y.putImageData(y.createImageData(10, 10), 0, 0); show('put');
            under(true); b.width = 60; show('sized');
            under(true); show('half', [0, 0, 30, 60]);
            under(true); show('wide source', [-20, -20, 100, 100, 0, 0, 60, 60]);
            under(true); x.globalAlpha = 0.5; show('alpha');
            under(true); x.beginPath(); x.rect(0, 0, 30, 30); x.clip(); show('clip');
            under(true); x.translate(20, 20); show('moved');
        """.trimIndent()
        val blue = "0,0,255,255"
        val red = "255,0,0,255"
        assertEquals(
            listOf(
                "opaque $red $red", "blank $blue $blue", "cleared $blue $red", "erased $blue $red", "source-in 0,255,0,255 $blue", "put $blue $red",
                "sized $blue $blue", "half $red $blue", "wide source $blue $blue", "alpha 128,0,128,255 128,0,128,255", "clip $red $blue", "moved $blue $red",
            ),
            run(script).map { it.replace(Regex("127|126"), "128") },
        )
    }

    private val many = "for (var i = 0; i < 4500; i++) { x.fillStyle = 'rgb(' + i % 256 + ',9,9)'; x.fillRect(i % 200, 60 + i % 90, 3, 3); }"

    /** What the page draws for a canvas that [script] draws on: the calls, and the failures. */
    private suspend fun shown(script: String): Pair<List<RecordingCanvas.Call>, List<String>> {
        val book = scripted("<canvas id=\"c\" width=\"200\" height=\"150\"></canvas>", "var x = $('#c').getContext('2d'); x.font = '12px serif';\n$script\nlog('ran');")
        val failures = ArrayList<String>()
        assertEquals(listOf("ran"), logOf(book, failures, patient))
        val canvas = RecordingCanvas()
        for (page in book.pages) page.renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.calls to failures
    }

    /** Without text outlines pixels cannot show a text, so only what is drawn between the texts becomes an image. */
    @Test
    fun text_stays_when_the_drawings_around_it_become_an_image(): TestResult = scriptTest {
        val label = "x.fillStyle = '#000'; x.fillText('FIRST', 5, 20);"
        val last = "x.fillStyle = '#000'; x.fillText('LAST', 5, 40);"
        val scripts = mapOf(
            "points after" to "$label $many $last",
            "in a clip" to "x.beginPath(); x.rect(0, 0, 190, 140); x.clip(); $label $many $last",
            "a sprite" to "var s = document.createElement('canvas'), page = x; s.width = 200; s.height = 150; x = s.getContext('2d'); " +
                "$label ${many.replace("4500", "1100")} $last page.drawImage(s, 0, 0);",
        ) + listOf("lighter", "xor", "source-atop", "destination-atop", "destination-in").associateWith { op ->
            "$label x.globalCompositeOperation = '$op'; x.fillStyle = '#030'; x.fillRect(0, 0, 200, 150); x.globalCompositeOperation = 'source-over'; $many $last"
        }
        for ((name, script) in scripts) {
            val (calls, failures) = shown(script)
            val said = calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().joinToString(" ") { it.text }
            assertTrue("FIRST" in said && "LAST" in said, "$name: $said")
            assertTrue(calls.size < 2000, "$name: ${calls.size} calls")
            assertEquals(emptyList(), failures, name)
        }
    }

    @Test
    fun a_canvas_that_loses_its_text_says_so(): TestResult = scriptTest {
        val (_, failures) = shown("for (var i = 0; i < 17000; i++) x.fillText('t', i % 150, i % 140);")
        assertEquals(1, failures.count { "without its text" in it }, "$failures")
    }
}

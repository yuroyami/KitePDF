package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orSkip
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The names and the descriptions of the pictures in an SVG are those of the accessibility tree of Chromium (#1390).
 * It needs Node with Playwright and its Chromium.
 */
class SvgChromiumNamesTest {
    private fun svg(content: String, root: String = "") =
        """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="100" viewBox="0 0 200 100" $root>$content</svg>"""

    private val box = """<rect width="20" height="20"/>"""

    // Chromium leaves some things to the standard: it takes the first title whatever its language, does not read
    // aria-label on a <text>, and lists what is inside a role="img". They have their tests in SvgReadingOrderTest.
    private val samples = listOf(
        svg("""<title>Network</title><desc>Four computers.</desc><g><title>Hub</title>$box</g><text x="5" y="50">Words</text>"""),
        svg("""<g aria-labelledby="t s" id="s" aria-label="and more"><title id="t">Title</title>$box</g>"""),
        svg("""<g aria-label="Label" aria-describedby="d"><title>Title</title><desc>Desc</desc>$box</g><text id="d" x="5" y="50">Described elsewhere</text>"""),
        svg("""<g aria-label="Label"><title>Title</title>$box</g>"""),
        svg("""<g aria-labelledby="g"><title>Title</title>$box</g><g id="g"><text x="5" y="40">Two <tspan>parts</tspan></text><text x="5" y="60">and more</text></g>"""),
        svg("""<g role="graphics-symbol" aria-label="Sun">$box</g><g role="graphics-object" aria-label="Sky">$box<text x="5" y="70">Seen</text></g>"""),
        svg("""<g role="none"><title>Nothing</title><text x="5" y="50">Words</text></g><g aria-hidden="true"><title>Hidden</title>$box</g>"""),
        svg("""<a href="#x" xlink:title="Go home">$box</a>"""),
        svg("""<defs><symbol id="i"><title>Star</title>$box</symbol></defs><use href="#i"/><use href="#i"><title>Own</title></use>"""),
        svg("""<rect width="9" height="9" visibility="hidden"><title>Unseen</title></rect><rect width="9" height="9"><title>Seen</title></rect>"""),
        svg(
            """<title id="ct">Order flow</title><desc id="cd">From cart to payment.</desc><g class="node">$box<text x="5" y="15"><tspan x="5">Cart</tspan></text></g>""",
            """role="graphics-document document" aria-roledescription="flowchart-v2" aria-labelledby="ct" aria-describedby="cd"""",
        ),
        svg("<title>Icon</title>$box", """role="img""""),
    )

    @Test
    fun the_names_are_those_that_chromium_gives() {
        val node = Oracles.program("node")?.takeIf { Oracles.run(it.path, "-e", "require('playwright')").exitCode == 0 }.orSkip("Node with Playwright")
        val files = samples.map { sample -> File.createTempFile("kite-svg-", ".html").also { it.writeText("<!DOCTYPE html><html lang=\"en\"><body>$sample</body></html>") } }
        try {
            val run = Oracles.run(node.path, "-e", SCRIPT, *files.map { it.path }.toTypedArray(), timeoutSeconds = 120)
            if ("Executable doesn't exist" in run.errors) null.orSkip<Any>("The Chromium of Playwright")
            assertEquals(0, run.exitCode, run.errors)
            val theirs = run.text.split("=\n").drop(1).map { it.lines().filter(String::isNotEmpty) }
            val ours = samples.map { sample ->
                SvgDocument.open(sample.encodeToByteArray()).pages.single().readingOrder().filter { it.role == KiteRole.IMAGE }.map { "${it.text}|${it.description.orEmpty()}" }
            }
            assertEquals(samples.size, theirs.size, run.text)
            for ((i, sample) in samples.withIndex()) assertEquals(theirs[i], ours[i], sample)
        } finally {
            files.forEach { it.delete() }
        }
    }

    private companion object {
        /** Prints "name|description" for each named element of each page that is no text. */
        val SCRIPT = """
            const { chromium } = require('playwright');
            (async () => {
              const browser = await chromium.launch();
              const page = await browser.newPage();
              const cdp = await page.context().newCDPSession(page);
              for (const file of process.argv.slice(1)) {
                await page.goto('file://' + file);
                const { nodes } = await cdp.send('Accessibility.getFullAXTree');
                const byId = new Map(nodes.map(n => [n.nodeId, n]));
                console.log('=');
                const walk = n => {
                  const role = n.role ? n.role.value : '';
                  const name = n.name ? n.name.value : '', description = n.description ? n.description.value : '';
                  if (!n.ignored && !['RootWebArea', 'StaticText', 'InlineTextBox'].includes(role) && (name || description)) console.log(name + '|' + description);
                  for (const c of n.childIds || []) if (byId.has(c)) walk(byId.get(c));
                };
                walk(nodes[0]);
              }
              await browser.close();
            })().catch(e => { console.error(String(e)); process.exit(1); });
        """.trimIndent()
    }
}

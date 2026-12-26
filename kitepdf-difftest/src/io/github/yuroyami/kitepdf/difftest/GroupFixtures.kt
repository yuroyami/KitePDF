package io.github.yuroyami.kitepdf.difftest

/**
 * One-page PDFs that each draw one transparency group, soft mask or blended image. The
 * tests of each backend render them and score the result against mutool, so a backend
 * that composites in its own way fails on its own.
 */
object GroupFixtures {

    fun all(): List<OracleFixture> = listOf(
        // Two overlapping red squares in a group at half alpha: the overlap is no darker than the rest.
        group("group-alpha", "/ca 0.5", budget = 0.005),
        // The same group multiplied onto a light blue backdrop.
        group("group-multiply", "/BM /Multiply", budget = 0.005),
        // Both at once.
        group("group-alpha-multiply", "/ca 0.5 /BM /Multiply", budget = 0.005),
        // An alpha soft mask whose group paints black at half alpha: the content shows at half alpha,
        // and the black of the mask group never reaches the page.
        oracleFixture(
            "soft-mask-alpha",
            "0.5 0.5 1 rg 0 0 200 200 re f /GS1 gs 1 0 0 rg 40 40 120 120 re f",
            "/ExtGState << /GS1 << /SMask << /S /Alpha /G 5 0 R >> >> >>",
            listOf(form("0 g /GH gs 0 0 200 200 re f", "/ExtGState << /GH << /ca 0.5 >> >>")),
            budget = 0.005,
        ),
        // A luminosity mask on a white backdrop: its group paints black in its own box, so the red
        // page shows everywhere except in that box (#68).
        oracleFixture(
            "soft-mask-backdrop",
            "/GS1 gs 1 0 0 rg 0 0 200 200 re f",
            "/ExtGState << /GS1 << /SMask << /S /Luminosity /BC [1] /G 5 0 R >> >> >>",
            listOf(
                pdfStream(
                    "0 g 40 40 80 80 re f".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [40 40 120 120] /Group << /S /Transparency /CS /DeviceGray >>",
                ),
            ),
            budget = 0.005,
        ),
        // A luminosity mask with an inverting transfer function: its group paints white in a square,
        // so the red page shows everywhere except in that square (#68).
        oracleFixture(
            "soft-mask-transfer",
            "/GS1 gs 1 0 0 rg 0 0 200 200 re f",
            "/ExtGState << /GS1 << /SMask << /S /Luminosity /G 5 0 R $INVERTER >> >> >>",
            listOf(form("1 g 40 40 80 80 re f", "")),
            budget = 0.005,
        ),
        // An alpha mask with the same transfer function: the square of the group hides the page.
        oracleFixture(
            "soft-mask-alpha-transfer",
            "/GS1 gs 1 0 0 rg 0 0 200 200 re f",
            "/ExtGState << /GS1 << /SMask << /S /Alpha /G 5 0 R $INVERTER >> >> >>",
            listOf(form("0 g 40 40 80 80 re f", "")),
            budget = 0.005,
        ),
        // An image multiplied onto the light blue backdrop: no quadrant keeps its own colour (#113).
        image("image-multiply", "/BM /Multiply", budget = 0.005),
        // The same image at half alpha.
        image("image-alpha-multiply", "/ca 0.5 /BM /Multiply", budget = 0.005),
        // A yellow square multiplied inside an isolated group, over a green page: the multiply sees the
        // group's transparent backdrop, so the square stays yellow (ISO 32000-1, 11.4.5, #125).
        isolation("group-isolated-multiply", isolated = true, budget = 0.005),
        // The same in a non-isolated group: the multiply sees the green page, so the square is green.
        isolation("group-non-isolated-multiply", isolated = false, budget = 0.005),
        // The non-isolated group painted at alpha 0.6: the square is still green, where an isolated
        // group would show yellow at 0.6 over green.
        isolation("group-non-isolated-multiply-alpha", isolated = false, budget = 0.005, alpha = 0.6),
        // A red and a blue square at half alpha in a knockout group, over a light yellow page: where
        // they overlap, the blue square replaces the red one (ISO 32000-1, 11.4.6, #125).
        knockout("group-knockout", isolated = true, budget = 0.005),
        // The same in a non-isolated knockout group: nothing inside blends, so the result is the same.
        knockout("group-knockout-non-isolated", isolated = false, budget = 0.005),
        // A non-isolated group that composites in Screen, whose yellow square multiplies onto the
        // light green page. The backdrop's part comes out before the Screen (ISO 32000-1, 11.4.8),
        // so the square is (191, 255, 127), where a group that ignored the page shows yellow (#308).
        oracleFixture(
            "group-non-isolated-screen",
            "0.5 1 0.5 rg 0 0 200 200 re f /GS1 gs /Fm1 Do",
            "/ExtGState << /GS1 << /BM /Screen >> >> /XObject << /Fm1 5 0 R >>",
            listOf(
                pdfStream(
                    "/GM gs 1 1 0 rg 40 40 120 120 re f".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I false >> " +
                        "/Resources << /ExtGState << /GM << /BM /Multiply >> >> >>",
                ),
            ),
            budget = 0.005,
        ),
        // A non-isolated knockout group over a green page: a red square, then a yellow one in
        // Multiply. The yellow square multiplies onto the page, not onto the red square it knocks
        // out (11.4.6), so where they overlap it is green (#308).
        oracleFixture(
            "group-knockout-non-isolated-multiply",
            "0 1 0 rg 0 0 200 200 re f /Fm1 Do",
            "/XObject << /Fm1 5 0 R >>",
            listOf(
                pdfStream(
                    "1 0 0 rg 20 20 100 100 re f /GM gs 1 1 0 rg 80 80 100 100 re f".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I false /K true >> " +
                        "/Resources << /ExtGState << /GM << /BM /Multiply >> >> >>",
                ),
            ),
            budget = 0.005,
        ),
        // All three at once over a page of two colours: a knockout group at alpha 0.7 in Overlay,
        // whose red square at half alpha is knocked out by a green one in Multiply at 0.8 (#308).
        oracleFixture(
            "group-knockout-non-isolated-overlay-alpha",
            "0.2 0.4 0.8 rg 0 0 100 200 re f 1 0.8 0.2 rg 100 0 100 200 re f /GS1 gs /Fm1 Do",
            "/ExtGState << /GS1 << /ca 0.7 /BM /Overlay >> >> /XObject << /Fm1 5 0 R >>",
            listOf(
                pdfStream(
                    "/GA gs 1 0 0 rg 20 20 120 120 re f /GM gs 0 0.8 0.3 rg 60 60 120 120 re f".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I false /K true >> " +
                        "/Resources << /ExtGState << /GA << /ca 0.5 >> /GM << /BM /Multiply /ca 0.8 >> >> >>",
                ),
            ),
            budget = 0.005,
        ),
    ) + lowerRight() + knockoutInMaskedGroup()

    /**
     * Paints in the lower right quarter of the page, inside boxes that a canvas may paint into a
     * bitmap of their size: a soft mask that several paints share, a group that blends at half
     * alpha, and a group nested in a knockout group (#1329, #1340).
     */
    fun lowerRight(): List<OracleFixture> = listOf(
        // Four fills under one luminosity mask, a gray gradient from bottom to top.
        oracleFixture(
            "lower-right-shared-mask",
            "/SM gs 1 0 0 rg 110 10 20 80 re f 130 10 20 80 re f 0 0 1 rg 150 10 20 80 re f 170 10 20 80 re f",
            "/ExtGState << /SM << /SMask << /S /Luminosity /G 5 0 R >> >> >>",
            listOf(gradientMask()),
            budget = 0.005,
        ),
        // The same mask through a transfer function that squares it. mutool applies the function to the
        // first paint after the gs operator only, where ISO 32000-1, 11.6.5.3 has it for every one, so
        // each fill sets the state again.
        oracleFixture(
            "lower-right-shared-mask-transfer",
            "/SM gs 1 0 0 rg 110 10 20 80 re f /SM gs 130 10 20 80 re f 0 0 1 rg /SM gs 150 10 20 80 re f /SM gs 170 10 20 80 re f",
            "/ExtGState << /SM << /SMask << /S /Luminosity /G 5 0 R /TR << /FunctionType 2 /Domain [0 1] /C0 [0] /C1 [1] /N 2 >> >> >> >>",
            listOf(gradientMask()),
            budget = 0.005,
        ),
        // A shading with the sh operator over a Multiply paint in a non-isolated group at half alpha.
        halfGroup("lower-right-group-shading", "/M gs 1 0.5 0.5 rg 110 10 80 80 re f /N gs q 110 10 40 80 re W n /G sh Q"),
        // A shading pattern in the same group.
        halfGroup("lower-right-group-pattern", "/M gs 1 0.5 0.5 rg 110 10 80 80 re f /N gs /Pattern cs /P scn 110 10 40 80 re f"),
        maskedMultiply(isolated = false),
        maskedMultiply(isolated = true),
        // A shading in a group nested in a knockout group replaces the paint before it.
        oracleFixture(
            "lower-right-knockout-shading",
            "0.8 1 0.8 rg 0 0 200 200 re f /Fm1 Do",
            "/XObject << /Fm1 5 0 R >>",
            listOf(
                pdfStream(
                    "1 0 0 rg 110 10 80 80 re f /H gs /Fm2 Do".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I true /K true >> " +
                        "/Resources << /ExtGState << /H << /ca 0.5 >> >> /XObject << /Fm2 6 0 R >> >>",
                ),
                pdfStream(
                    "/G sh".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [120 20 180 80] /Group << /S /Transparency /I true >> /Resources << $COLOUR_GRADIENT >>",
                ),
            ),
            budget = 0.005,
        ),
    )

    /**
     * A light green page, then a group at half alpha that paints a square, and a blue one over it
     * in Multiply under a gradient mask. The mask scales the paint, which still blends with the
     * square, and with the page when the group is not [isolated] (ISO 32000-1, 11.3.5, 11.4.5 and
     * 11.6.4.3, #1340).
     */
    fun maskedMultiply(isolated: Boolean): OracleFixture = oracleFixture(
        if (isolated) "lower-right-isolated-masked-multiply" else "lower-right-masked-multiply",
        "0.8 1 0.8 rg 0 0 200 200 re f /H gs /Fm1 Do",
        "/ExtGState << /H << /ca 0.5 >> >> /XObject << /Fm1 5 0 R >>",
        listOf(
            pdfStream(
                "/M gs 1 0.5 0.5 rg 110 10 80 80 re f /SM gs 0 0 1 rg 110 10 80 80 re f".toByteArray(),
                "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I $isolated >> " +
                    "/Resources << /ExtGState << /M << /BM /Multiply >> /SM << /SMask << /S /Luminosity /G 6 0 R >> >> >> >>",
            ),
            gradientMask(),
        ),
        budget = 0.005,
    )

    /** A light green page, then a non-isolated group at half alpha that draws [content], with a Multiply state and a gradient. */
    private fun halfGroup(name: String, content: String): OracleFixture = oracleFixture(
        name,
        "0.8 1 0.8 rg 0 0 200 200 re f /H gs /Fm1 Do",
        "/ExtGState << /H << /ca 0.5 >> >> /XObject << /Fm1 5 0 R >>",
        listOf(
            pdfStream(
                content.toByteArray(),
                "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I false >> " +
                    "/Resources << /ExtGState << /M << /BM /Multiply >> /N << /BM /Normal >> >> $COLOUR_GRADIENT >>",
            ),
        ),
        budget = 0.005,
    )

    /**
     * A masked Multiply paint in a group nested in a knockout group, over a paint of that nested
     * group: it blends with its own group's paint and not with the page.
     */
    private fun knockoutInMaskedGroup(): List<OracleFixture> = listOf(
        oracleFixture(
            "lower-right-knockout-masked-multiply",
            "0.8 1 0.8 rg 0 0 200 200 re f /Fm1 Do",
            "/XObject << /Fm1 5 0 R >>",
            listOf(
                pdfStream(
                    "1 1 0 rg 110 10 80 80 re f /Fm2 Do".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I true /K true >> /Resources << /XObject << /Fm2 7 0 R >> >>",
                ),
                gradientMask(),
                pdfStream(
                    "1 0.5 0.5 rg 120 20 60 60 re f /M gs /SM gs 0 0 1 rg 120 20 60 60 re f".toByteArray(),
                    "/Type /XObject /Subtype /Form /BBox [120 20 180 80] /Group << /S /Transparency /I true >> " +
                        "/Resources << /ExtGState << /M << /BM /Multiply >> /SM << /SMask << /S /Luminosity /G 6 0 R >> >> >> >>",
                ),
            ),
            budget = 0.005,
        ),
    )

    /** The group of a luminosity mask in the lower right quarter: black at the bottom, white at the top. */
    private fun gradientMask(): ByteArray = pdfStream(
        "/G sh".toByteArray(),
        "/Type /XObject /Subtype /Form /BBox [110 10 190 90] /Group << /S /Transparency /CS /DeviceGray >> " +
            "/Resources << /Shading << /G << /ShadingType 2 /ColorSpace /DeviceGray /Coords [0 20 0 80] /Extend [true true] " +
            "/Function << /FunctionType 2 /Domain [0 1] /C0 [0] /C1 [1] /N 1 >> >> >> >>",
    )

    /** A gradient from red at the bottom to blue at the top. */
    private const val COLOUR_GRADIENT_SHADING = "<< /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 20 0 80] /Extend [true true] " +
        "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >>"

    /** Resources that hold it as the shading /G and the pattern /P. */
    private const val COLOUR_GRADIENT = "/Shading << /G $COLOUR_GRADIENT_SHADING >> /Pattern << /P << /PatternType 2 /Shading $COLOUR_GRADIENT_SHADING >> >>"

    /** A green page, then a group, [isolated] or not and painted at [alpha], whose yellow square blends in Multiply. */
    private fun isolation(name: String, isolated: Boolean, budget: Double, alpha: Double = 1.0): OracleFixture = oracleFixture(
        name,
        if (alpha < 1.0) "0 1 0 rg 0 0 200 200 re f /GS1 gs /Fm1 Do" else "0 1 0 rg 0 0 200 200 re f /Fm1 Do",
        if (alpha < 1.0) "/XObject << /Fm1 5 0 R >> /ExtGState << /GS1 << /ca $alpha >> >>" else "/XObject << /Fm1 5 0 R >>",
        listOf(
            pdfStream(
                "/GM gs 1 1 0 rg 40 40 120 120 re f".toByteArray(),
                "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I $isolated >> " +
                    "/Resources << /ExtGState << /GM << /BM /Multiply >> >> >>",
            ),
        ),
        budget,
    )

    /** A light yellow page, then a knockout group, [isolated] or not, of two overlapping squares at half alpha. */
    private fun knockout(name: String, isolated: Boolean, budget: Double): OracleFixture = oracleFixture(
        name,
        "1 1 0.6 rg 0 0 200 200 re f /Fm1 Do",
        "/XObject << /Fm1 5 0 R >>",
        listOf(
            pdfStream(
                "/GA gs 1 0 0 rg 20 20 100 100 re f 0 0 1 rg 80 80 100 100 re f".toByteArray(),
                "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /I $isolated /K true >> " +
                    "/Resources << /ExtGState << /GA << /ca 0.5 >> >> >>",
            ),
        ),
        budget,
    )

    /** A /TR entry that inverts each mask value: 1 becomes 0 and 0 becomes 1. */
    private const val INVERTER = "/TR << /FunctionType 2 /Domain [0 1] /C0 [1] /C1 [0] /N 1 >>"

    /** Red, green, blue and yellow in a square of two by two pixels. */
    private val FOUR_COLOURS = byteArrayOf(-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, 0)

    /** A light blue page, then [FOUR_COLOURS] enlarged to 100 points under the graphics state [state]. */
    private fun image(name: String, state: String, budget: Double): OracleFixture = oracleFixture(
        name,
        "0.5 0.5 1 rg 0 0 200 200 re f q /GS1 gs 100 0 0 100 50 50 cm /Im1 Do Q",
        "/ExtGState << /GS1 << $state >> >> /XObject << /Im1 5 0 R >>",
        listOf(pdfStream(FOUR_COLOURS, "/Type /XObject /Subtype /Image /Width 2 /Height 2 /ColorSpace /DeviceRGB /BitsPerComponent 8")),
        budget,
    )

    /** A light blue page, then a group of two overlapping red squares drawn under the graphics state [state]. */
    private fun group(name: String, state: String, budget: Double): OracleFixture = oracleFixture(
        name,
        "0.5 0.5 1 rg 0 0 200 200 re f /GS1 gs /Fm1 Do",
        "/ExtGState << /GS1 << $state >> >> /XObject << /Fm1 5 0 R >>",
        listOf(form("1 0 0 rg 40 40 80 80 re f 80 80 80 80 re f", "")),
        budget,
    )

    /** A transparency group form over the whole page that paints [content] with [resources]. */
    private fun form(content: String, resources: String): ByteArray = pdfStream(
        content.toByteArray(),
        "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency >> /Resources << $resources >>",
    )
}

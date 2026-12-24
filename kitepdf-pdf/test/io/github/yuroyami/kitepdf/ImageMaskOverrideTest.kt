package io.github.yuroyami.kitepdf

import kotlin.test.Test

/** The `/SMask` of an image overrides the soft mask of the graphics state (ISO 32000-1, Table 89, #1076). */
class ImageMaskOverrideTest {

    private fun maskedImage(smask: String) = RasterPage(smallPage(
        "/G gs 100 0 0 100 0 0 cm /I Do",
        "/ExtGState << /G << /SMask << /S /Luminosity /G 5 0 R >> >> >> /XObject << /I 6 0 R >>",
        listOf(
            form("1 g 0 0 50 100 re f 0.4 g 50 0 50 100 re f", "/Group << /S /Transparency /CS /DeviceGray >>"),
            TestPdf.stream("FF000000FF00 0000FF000000>", "/Type /XObject /Subtype /Image /Width 2 /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceRGB /Filter /ASCIIHexDecode $smask"),
            TestPdf.stream("FF64>", "/Type /XObject /Subtype /Image /Width 2 /Height 1 /BitsPerComponent 8 /ColorSpace /DeviceGray /Filter /ASCIIHexDecode"),
        ),
    ))

    @Test
    fun an_image_with_its_own_soft_mask_ignores_that_of_the_state() {
        maskedImage("/SMask 7 0 R").expect(0x9BFF9B, 60, 80, "the image's mask alone")
        maskedImage("").expect(0x99FF99, 60, 80, "the state's mask alone")
        maskedImage("/SMask 99 0 R").expect(0x99FF99, 60, 80, "a missing mask overrides nothing")
    }

    /** Only a JPEG 2000 image carries its mask in its data, so `/SMaskInData` says nothing about another (Table 89). */
    @Test
    fun smask_in_data_counts_for_jpeg_2000_alone() {
        maskedImage("/SMaskInData 1").expect(0x99FF99, 60, 80, "the state's mask")
    }
}

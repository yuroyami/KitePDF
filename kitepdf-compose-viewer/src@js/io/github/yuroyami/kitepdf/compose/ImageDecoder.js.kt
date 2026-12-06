package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/**
 * Compose/JS uses Skiko (CanvasKit), which bundles Skia's image codecs,
 * so decoding is synchronous here too, no `createImageBitmap` Promise dance.
 * Falls back to null (→ placeholder rectangle) if Skia can't parse the bytes.
 */
internal actual fun decodeEncoded(bytes: ByteArray): ImageBitmap? = try {
    Image.makeFromEncoded(bytes).let { image ->
        // Closed once its pixels are in the bitmap, not when the collector finalizes it (#393).
        try {
            image.toComposeImageBitmap()
        } finally {
            image.close()
        }
    }
} catch (t: Throwable) {
    null
}

public actual fun ImageBitmap.encodeToPng(): ByteArray? = try {
    Image.makeFromBitmap(asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)?.bytes
} catch (t: Throwable) {
    null
}

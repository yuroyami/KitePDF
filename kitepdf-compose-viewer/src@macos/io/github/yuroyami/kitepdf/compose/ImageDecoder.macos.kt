package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

internal actual fun decodeEncoded(bytes: ByteArray): ImageBitmap? = try {
    // Compose Multiplatform on macOS ships Skiko; Skia loads JPEG natively.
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

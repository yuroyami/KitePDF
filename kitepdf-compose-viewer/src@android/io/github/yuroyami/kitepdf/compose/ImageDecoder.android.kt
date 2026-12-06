package io.github.yuroyami.kitepdf.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream

internal actual fun decodeEncoded(bytes: ByteArray): ImageBitmap? = try {
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
} catch (t: Throwable) {
    null
}

public actual fun ImageBitmap.encodeToPng(): ByteArray? = try {
    val out = ByteArrayOutputStream()
    if (asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
} catch (t: Throwable) {
    null
}

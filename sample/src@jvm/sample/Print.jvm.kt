package sample

import androidx.compose.runtime.Composable
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.nativerenderer.KitePrintable

// The print job blocks while it draws, so it runs off the UI thread.
@Composable
internal actual fun rememberPrintAction(): (KiteDocument) -> Unit = { doc ->
    Thread({ KitePrintable.print(doc) }, "sample-print").start()
}

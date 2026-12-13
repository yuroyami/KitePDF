package sample

import androidx.compose.runtime.Composable
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.nativerenderer.KiteApplePrint
import io.github.yuroyami.kitepdf.nativerenderer.print

@Composable
internal actual fun rememberPrintAction(): (KiteDocument) -> Unit = { doc ->
    KiteApplePrint.print(doc, jobName = "KitePDF sample")
}

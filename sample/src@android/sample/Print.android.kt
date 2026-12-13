package sample

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.nativerenderer.KitePrintAdapter

@Composable
internal actual fun rememberPrintAction(): (KiteDocument) -> Unit {
    val context = LocalContext.current
    return { doc -> KitePrintAdapter.print(context, doc, jobName = "KitePDF sample") }
}

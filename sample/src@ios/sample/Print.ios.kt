package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.nativerenderer.KiteApplePrint
import io.github.yuroyami.kitepdf.nativerenderer.printInBackground
import kotlinx.coroutines.launch

@Composable
internal actual fun rememberPrintAction(): (KiteDocument) -> Unit {
    val scope = rememberCoroutineScope()
    return { doc -> scope.launch { KiteApplePrint.printInBackground(doc, jobName = "KitePDF sample") } }
}

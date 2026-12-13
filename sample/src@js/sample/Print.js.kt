package sample

import androidx.compose.runtime.Composable
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.nativerenderer.KiteBrowserPrint

@Composable
internal actual fun rememberPrintAction(): (KiteDocument) -> Unit = { doc -> KiteBrowserPrint.print(doc) }

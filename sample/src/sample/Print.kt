package sample

import androidx.compose.runtime.Composable
import io.github.yuroyami.kitepdf.core.KiteDocument

/** Opens the platform's print dialog for a document, through kitepdf-native-renderer (#951). */
@Composable
internal expect fun rememberPrintAction(): (KiteDocument) -> Unit

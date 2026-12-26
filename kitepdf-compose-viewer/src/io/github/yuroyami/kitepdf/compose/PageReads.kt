package io.github.yuroyami.kitepdf.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * The pages of [document] for a thread that must keep drawing. A PDF whose bytes a network brings
 * finds a page when it is first asked for, with a read or more (#1058), so a page that is not at
 * hand is read by [load], and its slot is a placeholder until then.
 */
@OptIn(KiteRawApi::class)
internal class PageReads(private val document: KiteDocument) {

    private val remote = document as? PdfDocument

    /** Moves with each read that ends, so that a slot which has no page yet asks again. */
    private var ended by mutableIntStateOf(0)

    /** The pages that a slot has asked for, the last one asked for at the end. */
    private val wanted = MutableStateFlow<List<Int>>(emptyList())

    /** The page at [location] when no read is needed for it, else null. It asks for nothing. */
    fun pageAtHand(location: KiteLocation): KitePage? =
        if (remote == null || remote.isPageRead(location.page)) document.page(location) else null

    /** The page at [location], or null while [load] still has to read it. */
    fun page(location: KiteLocation): KitePage? = pageAtHand(location) ?: run {
        ended
        wanted.update { if (location.page in it) it else (it + location.page).takeLast(MAX_WANTED) }
        null
    }

    /** Reads the pages that slots ask for, for as long as a viewer shows the document. */
    suspend fun load() {
        if (remote == null) return
        while (true) {
            val index = wanted.first { it.isNotEmpty() }.last()
            val read = read(KiteLocation(0, index))
            // While the source is down, the slots that are still on the screen ask again after a pause.
            if (!read) delay(RETRY)
            backOnComposeThread()
            wanted.update { it - index }
            ended++
        }
    }

    /** Reads the page at [location] off the UI thread, with the entries that give its shape. False when the source failed. */
    suspend fun read(location: KiteLocation): Boolean = withContext(kitepdfRasterDispatcher()) {
        try {
            kitePageAspect(document.page(location))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // The document reports the failed read, and the slot keeps its placeholder.
        }
        pageAtHand(location) != null
    }

    internal companion object {
        /** More pages than a screen shows; a fling through hundreds drops the ones that it passed. */
        private const val MAX_WANTED = 32
        val RETRY = 1000.milliseconds
    }
}

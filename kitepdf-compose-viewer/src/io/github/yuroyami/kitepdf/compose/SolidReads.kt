package io.github.yuroyami.kitepdf.compose

import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteSolidPages
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Reads the sizes and the thumbnails of [pages] in runs over their shared data (#1433). One slot starts the run
 * and the others look now and then whether their page is there, so that the run blocks one thread and
 * the page on the screen draws on another.
 */
@OptIn(KiteRawApi::class)
internal class SolidReads private constructor(private val pages: KiteSolidPages) {
    private val sizeRun = Mutex()
    private val thumbnailRun = Mutex()

    /** Whether page [index] shares data with others, so that [awaitSize] can wait for it. */
    fun covers(index: Int): Boolean = pages.isShared(index)

    /** Returns once the size of [page] is known, which has to be one that [covers] names. */
    suspend fun awaitSize(page: KitePage): Unit = coroutineScope {
        while (!page.isSizeKnown) {
            start(sizeRun, { page.isSizeKnown }) { pages.readSizes() }
            delay(LOOK)
        }
        backOnComposeThread()
    }

    /** Returns once page [index] draws at [height] pixels without a read of the pages before it. A run that it starts belongs to [scope]. */
    suspend fun awaitThumbnail(index: Int, height: Int, scope: CoroutineScope) {
        while (!pages.hasThumbnail(index, height)) {
            scope.start(thumbnailRun, { pages.hasThumbnail(index, height) }) { pages.readThumbnails(height) { !isActive } }
            delay(LOOK)
        }
        backOnComposeThread()
    }

    private fun CoroutineScope.start(run: Mutex, found: () -> Boolean, read: CoroutineScope.() -> Unit) {
        if (!run.tryLock()) return
        launch(kitepdfRasterDispatcher()) {
            runCatching { read() }
            // The source failed the read, and a slot that still waits asks again after a pause (#1053).
            if (!found()) delay(PageReads.RETRY)
        }.invokeOnCompletion { run.unlock() }
    }

    companion object {
        private val LOOK = 50.milliseconds

        fun of(document: KiteDocument): SolidReads? = (document as? KiteSolidPages)?.takeIf { it.hasSharedPages }?.let(::SolidReads)
    }
}

@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RgbColor

/**
 * One comic page: one image entry. Sized 1 px = 1 pt (a comic has no physical
 * size; the viewer scales to fit). Decodes at render time, and keeps the decoded
 * scan in [decoded] for the next render.
 */
public class CbzPage internal constructor(
    private val readEntry: () -> ByteArray?,
    internal val entryName: String,
    /** The first bytes of the entry, enough for its image header. */
    private val readHeader: () -> ByteArray? = readEntry,
    /** The comic's decoded scans, so a page drawn again does not decode again. */
    private val decoded: CbzImageCache? = null,
    /** The immutable archive entry, kept distinct from entries of every other comic (#371). */
    private val imageIdentity: KiteImageIdentity = KiteImageIdentity(),
    /** What ComicInfo says of the page, and the language of the comic. */
    private val said: () -> Pair<CbzPageMetadata?, String?> = { null to null },
    /** True for a comic in a [io.github.yuroyami.kitepdf.core.KiteByteSource], where reading the size may wait for a network. */
    private val fromSource: Boolean = false,
    /** The source of the comic, which can fail a read and answer the next one; null for a comic in memory. */
    private val watched: KiteWatchedSource? = null,
    /** What reads the sizes of pages that share a compressed block, or null when this page has its own data (#1433). */
    private val solid: SolidPages? = null,
) : KitePage {

    /** Stands in when neither the header nor a full decode yields a size. */
    private val fallback = 800 to 1200

    /**
     * The size from the image header, which reads only the start of the entry, so a fling
     * through a comic does not inflate and check each scan to lay out its slot (#386).
     */
    private val sizeRead = lazilyFrom(watched) {
        if (solid != null) solid.sizeOf(entryName) ?: fallback
        else readHeader()?.let { ImageDims.upright(it, whole = false) }
            ?: readEntry()?.let { bytes -> ImageDims.upright(bytes, whole = true) ?: runCatching { KiteImageData.fromEncodedImage(bytes) }.getOrNull()?.let { it.width to it.height } }
            ?: fallback
    }
    private val size: Pair<Int, Int> by sizeRead

    override val isSizeKnown: Boolean
        get() = sizeRead.isInitialized() || if (solid != null) solid.isKnown(entryName) else !fromSource

    override val displayWidth: Double get() = size.first.toDouble()
    override val displayHeight: Double get() = size.second.toDouble()

    override fun displayToDeviceBase(): KiteMatrix = KiteMatrix.IDENTITY

    /** The animation of an animated scan, known once the page drew (#939). It outlives the decoded-scan cache. */
    @kotlin.concurrent.Volatile
    private var animation: io.github.yuroyami.kitepdf.core.render.KiteImageAnimation? = null

    @kotlin.concurrent.Volatile
    private var probed = false

    /** The scan's animation: read from the entry's header the first time, unless a render found it first. */
    override val animations: List<io.github.yuroyami.kitepdf.core.render.KiteImageAnimation>
        get() {
            if (!probed) {
                val since = watched?.failedReads
                probed = true
                if (animation == null) {
                    val found = readEntry()?.let { io.github.yuroyami.kitepdf.core.render.KiteImageAnimation.probe(it) }
                    if (animation == null) animation = found
                }
                // A failed read found nothing out (#1053).
                if (watched?.failedReads != since) probed = false
            }
            return animation?.let(::listOf) ?: emptyList()
        }

    /**
     * One picture, the whole page. Its text is the bookmark that ComicInfo gives the page, and blank without
     * one, because a scan has no words to read. Its `sourceType` is the type of the page, such as `FrontCover` (#1390).
     */
    override fun readingOrder(): List<KiteReadingItem> {
        val (page, language) = said()
        return listOf(
            KiteReadingItem(
                role = KiteRole.IMAGE,
                text = page?.bookmark?.trim().orEmpty(),
                sourceType = page?.type?.trim()?.takeIf { it.isNotEmpty() },
                language = language,
                bounds = KiteRectangle(0.0, 0.0, displayWidth, displayHeight),
            ),
        )
    }

    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix): Unit = render(canvas, deviceCtm, null)

    /** [renderTo] that stops between reading the entry and decoding it once [cancellation] reads true. */
    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation): Unit =
        render(canvas, deviceCtm, cancellation)

    private fun render(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?) {
        canvas.beginPage(displayWidth, displayHeight, deviceCtm)
        try {
            // An image decode reads the cancellation too, so one large scan cannot hold the render (#905).
            io.github.yuroyami.kitepdf.core.runCancellableDecodes(cancellation) { paint(canvas, deviceCtm, cancellation) }
        } finally {
            canvas.endPage()
        }
    }

    private fun paint(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?) {
        val small = if (decoded?.get(entryName) != null) null else {
            solid?.thumbnail(entryName, kotlin.math.ceil(kotlin.math.hypot(deviceCtm.c, deviceCtm.d) * displayHeight).toInt())?.takeIf { !it.isSkipped }
        }
        val image = if (small != null) small.image else decoded?.get(entryName) ?: run {
            val bytes = readEntry()
            if (cancellation?.isCancelled() == true) return
            bytes?.let { KiteImageData.fromEncodedImage(it, applyOrientation = true, convertColor = true, name = entryName) }?.withIdentity(imageIdentity)
                ?.also { decoded?.put(entryName, it) }
        }
        // A scan decoded again keeps the animation a player already holds.
        if (animation == null) animation = image?.animation
        if (image == null) {
            // A page that cannot decode shows a grey sheet rather than nothing (#129).
            val sheet = KitePath.Builder().apply { rectangle(0.0, 0.0, displayWidth, displayHeight) }.build()
            canvas.fillPath(sheet, deviceCtm, PLACEHOLDER, evenOdd = false)
        } else {
            // Backends map the image's unit square (row 0 at v=1) through the CTM,
            // so an upright page in this y-down display space needs the y-flip form.
            val ctm = deviceCtm.concat(
                KiteMatrix(displayWidth, 0.0, 0.0, -displayHeight, 0.0, displayHeight)
            )
            // An animated scan draws the frame its player is on (#939).
            canvas.drawImage(animation?.currentFrame(ctm) ?: image, ctm)
        }
    }

    private companion object {
        val PLACEHOLDER = RgbColor(0.9, 0.9, 0.9)
    }
}

/** [lazy], or for a [source] a value that is read again when it was built while a read failed (#1053). */
internal fun <T> lazilyFrom(source: KiteWatchedSource?, initializer: () -> T): Lazy<T> = source?.lazily(initializer) ?: lazy(initializer)

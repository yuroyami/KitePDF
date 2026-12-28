package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.withLock

/**
 * The decoded samples of a book's pictures, the ones drawn last, within [maxBytes]. A picture that
 * takes more alone is not kept. When the pictures of one page take more than fits, those kept stay,
 * so that a page painted again and again does not decode all of them each time. A book holds one of
 * these, and its images decode through it (see [KiteImageData.fromEncodedImage]).
 */
@KiteRawApi
public class KiteDecodedImages(private val maxBytes: Long) {
    private val lock = KiteLock()
    private val images = LinkedHashMap<KitePackedImage, KiteImageData>()
    private var bytes = 0L

    /** Counts the uses, to tell which picture was drawn before another. */
    private var uses = 0L

    /** The bytes of the samples kept now. */
    public val retainedBytes: Long get() = lock.withLock { bytes }

    internal fun find(key: KitePackedImage): KiteImageData? = lock.withLock {
        images.remove(key)?.also {
            images[key] = it
            key.askedAt = ++uses
        }
    }

    internal fun keep(key: KitePackedImage, image: KiteImageData) {
        val size = image.retainedBytes()
        if (size > maxBytes) return
        lock.withLock {
            images.remove(key)?.let { bytes -= it.retainedBytes() }
            // Even the picture used longest ago was used since this one was asked for last. So a page that
            // does not fit is drawn again, and to put this one in would only push out the next one to draw.
            val isRepeat = key.askedAt > 0 && bytes + size > maxBytes && images.keys.first().askedAt > key.askedAt
            key.askedAt = ++uses
            if (isRepeat) return
            images[key] = image
            bytes += size
            val oldest = images.entries.iterator()
            while (bytes > maxBytes && oldest.hasNext()) {
                bytes -= oldest.next().value.retainedBytes()
                oldest.remove()
            }
        }
    }
}

/** An image file whose samples only a draw needs. [KiteImageData.unpacked] decodes it, through [cache]. */
internal class KitePackedImage(private val bytes: ByteArray, private val name: String?, private val cache: KiteDecodedImages) {
    /** When its samples were asked for last, by the count of the cache, whose lock guards it, or 0. */
    var askedAt: Long = 0

    /** The bytes this holds: the file. */
    val encodedSize: Int get() = bytes.size

    /** The image with its samples, or null when they do not decode now, as when memory runs out. */
    fun decode(): KiteImageData? = cache.find(this)
        ?: KiteImageData.decodeFile(bytes, applyOrientation = true, convertColor = true, name, quiet = true)
            ?.takeIf { it.kind == KiteImageData.Kind.RAW }?.also { cache.keep(this, it) }
}

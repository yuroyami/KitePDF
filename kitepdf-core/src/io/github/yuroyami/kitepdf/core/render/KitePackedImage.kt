package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.withLock

/**
 * The decoded samples of a book's pictures, the ones drawn last, within [maxBytes]. A picture that
 * takes more alone is not kept. A book holds one of these, and its images decode through it (see
 * [KiteImageData.fromEncodedImage]).
 */
@KiteRawApi
public class KiteDecodedImages(private val maxBytes: Long) {
    private val lock = KiteLock()
    private val images = LinkedHashMap<KitePackedImage, KiteImageData>()
    private var bytes = 0L

    /** The bytes of the samples kept now. */
    public val retainedBytes: Long get() = lock.withLock { bytes }

    internal fun find(key: KitePackedImage): KiteImageData? = lock.withLock {
        images.remove(key)?.also { images[key] = it }
    }

    internal fun keep(key: KitePackedImage, image: KiteImageData) {
        val size = image.retainedBytes()
        if (size > maxBytes) return
        lock.withLock {
            images.put(key, image)?.let { bytes -= it.retainedBytes() }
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
    /** The bytes this holds: the file. */
    val encodedSize: Int get() = bytes.size

    /** The image with its samples, or null when they do not decode now, as when memory runs out. */
    fun decode(): KiteImageData? = cache.find(this)
        ?: KiteImageData.decodeFile(bytes, applyOrientation = true, convertColor = true, name, quiet = true)
            ?.takeIf { it.kind == KiteImageData.Kind.RAW }?.also { cache.keep(this, it) }
}

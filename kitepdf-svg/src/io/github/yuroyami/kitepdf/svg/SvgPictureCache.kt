package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.render.KiteImageAnimation
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitepdf.core.withLock

/**
 * The pictures that one SVG read, by the `href` that names them, the least recently used dropped
 * first once they pass [maxBytes] (#1298). Every draw of one `href` shares one decode and one
 * identity, which a canvas keys its own bitmaps by. Safe from any thread.
 */
internal class SvgPictureCache(private val maxBytes: Long) {
    private val lock = KiteLock()

    /** Oldest use first. */
    private val pictures = LinkedHashMap<String, SvgPicture>()
    private var bytes = 0L
    private val identities = HashMap<String, KiteImageIdentity>()
    private val moving = LinkedHashMap<String, KiteImageAnimation>()

    /** The animations of the pictures drawn so far. They outlive the pictures, since a player may hold one. */
    val animations: List<KiteImageAnimation> get() = lock.withLock { moving.values.toList() }

    /** The picture at [href], read by [read] when it is not here. One that cannot be read is asked for again. */
    fun get(href: String, read: () -> SvgPicture?): SvgPicture? {
        // Taken out and put back, so the entry moves to the newest end.
        lock.withLock { pictures.remove(href)?.let { pictures[href] = it; return it } }
        // The read runs outside the lock: a decode is slow, and one that is cancelled throws.
        val fresh = read() ?: return null
        return lock.withLock {
            pictures[href]?.let { return it }
            val picture = fresh.withIdentity(identities.getOrPut(href) { KiteImageIdentity() })
            // A picture larger than the whole budget is not kept, so it cannot push every other one out.
            if (picture.bytes <= maxBytes) {
                pictures[href] = picture
                bytes += picture.bytes
                val oldest = pictures.entries.iterator()
                while (bytes > maxBytes && oldest.hasNext()) {
                    val entry = oldest.next()
                    if (entry.key == href) continue
                    bytes -= entry.value.bytes
                    oldest.remove()
                }
            }
            picture
        }
    }

    /** The animation of the picture at [href], the same one for every draw, or null for a still picture. */
    fun animationOf(href: String, picture: SvgPicture): KiteImageAnimation? {
        val own = picture.bitmap?.animation ?: return null
        return lock.withLock { moving.getOrPut(href) { own } }
    }
}

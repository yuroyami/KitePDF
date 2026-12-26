package io.github.yuroyami.kitepdf.core

import kotlin.concurrent.Volatile

/**
 * A [KiteByteSource] that counts the reads that [source] fails, for the readers of a format (#1053).
 *
 * The salvage of a damaged file takes a failed read for bytes that are wrong, and goes on without
 * them. Damage is for good, but a lost connection is often back at the next read, so a result that
 * was built while [failedReads] changed must not enter a cache. Each failure also raises a warning
 * of kind [KiteWarningKind.Source].
 */
@KiteRawApi
public class KiteWatchedSource(private val source: KiteByteSource) : KiteByteSource {

    /** How many reads have failed so far. Two readers of it only ask whether it moved. */
    @Volatile
    public var failedReads: Int = 0
        private set

    private val lock = KiteLock()

    override val size: Long get() = source.size

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int = try {
        source.read(position, into, offset, length)
    } catch (e: Exception) {
        lock.withLock { failedReads++ }
        // Not the message, which can hold the address of the file and its credentials.
        kiteWarn(KiteWarningKind.Source) { "source: the read at $position failed (${e::class.simpleName}); it is read again when next needed" }
        throw e
    }

    /** As [lazy], but a value that was built while a read failed is built again when next asked. */
    public fun <T> lazily(initializer: () -> T): Lazy<T> = Reread(this, initializer)

    private class Reread<T>(private val watched: KiteWatchedSource, private val initializer: () -> T) : Lazy<T> {
        @Volatile
        private var held: Lazy<T> = lazy(initializer)

        override val value: T
            get() {
                val now = held
                if (now.isInitialized()) return now.value
                val before = watched.failedReads
                val built = now.value
                if (watched.failedReads != before && held === now) held = lazy(initializer)
                return built
            }

        override fun isInitialized(): Boolean = held.isInitialized()
    }
}

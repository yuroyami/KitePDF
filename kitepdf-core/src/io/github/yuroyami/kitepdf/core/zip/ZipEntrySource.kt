package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.archivekodec.codec.ByteSource
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteResourceSource
import io.github.yuroyami.kitepdf.core.withLock

/** What [StoredEntrySource] and [DecodedEntrySource] share: the check of the slice, the end and the close. */
internal abstract class ZipEntrySource(final override val size: Long) : KiteResourceSource {
    private val lock = KiteLock()
    private var closed = false

    final override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        require(position >= 0 && offset >= 0 && length >= 0 && offset <= into.size - length) { "zip: bad destination slice" }
        return lock.withLock {
            check(!closed) { "zip: the entry is closed" }
            when {
                position >= size -> -1
                length == 0 -> 0
                else -> readAt(position, into, offset, minOf(length.toLong(), size - position).toInt())
            }
        }
    }

    final override fun close() = lock.withLock {
        if (!closed) release()
        closed = true
    }

    /** At least one byte from [position], which is inside the entry. */
    protected abstract fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int

    protected open fun release() {}
}

/** An entry that is stored as it is (APPNOTE 6.3.10, 4.4.5, method 0), so each read goes to its place in the archive. */
internal class StoredEntrySource(size: Long, private val raw: (position: Long, into: ByteArray, offset: Int, length: Int) -> Int) :
    ZipEntrySource(size) {
    override fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        val n = raw(position, into, offset, length)
        check(n > 0) { "zip: the archive ends inside an entry" }
        return n
    }
}

/**
 * A compressed entry, which decodes from its start only. A read behind the last one decodes it again
 * from there, and one further on decodes what is between and drops it. [archive] is the lock of the
 * reader that [open] reads from. It is held for one piece at a time, so that a long way to a place
 * does not hold up the rest of the document.
 */
internal class DecodedEntrySource(size: Long, private val archive: KiteLock, private val open: () -> ByteSource) :
    ZipEntrySource(size) {
    private var decoder: ByteSource? = null
    private var at = 0L

    override fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position < at) release()
        if (at < position) {
            val dropped = ByteArray(minOf(PIECE.toLong(), position - at).toInt())
            while (at < position) next(dropped, 0, minOf(dropped.size.toLong(), position - at).toInt())
        }
        return next(into, offset, minOf(length, PIECE))
    }

    private fun next(into: ByteArray, offset: Int, length: Int): Int = archive.withLock {
        val from = decoder ?: open().also { decoder = it }
        val n = try {
            from.read(into, offset, length)
        } catch (failure: Throwable) {
            // The decoder is of no more use, and the next read may find a source that works again.
            letGo()
            throw failure
        }
        check(n > 0) { "zip: the data of an entry ends before its size" }
        at += n
        n
    }

    override fun release() = archive.withLock { letGo() }

    private fun letGo() {
        decoder?.close()
        decoder = null
        at = 0
    }

    private companion object {
        const val PIECE = 64 * 1024
    }
}

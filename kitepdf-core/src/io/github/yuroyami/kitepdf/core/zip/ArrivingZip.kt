package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.withLock

/**
 * A ZIP that arrives in pieces, front to back, as a download brings it (#1437). [append] takes the pieces from
 * one thread at a time. What it gave out so far can be read from any thread meanwhile.
 */
@KiteRawApi
public class ArrivingZip(private val password: String = "") {
    private val lock = KiteLock()
    private val blocks = ArrayList<ByteArray>()
    private var arrived = 0L

    private val salvage = ZipSalvage { position, length ->
        ByteArray(length).takeIf { readAt(position, it, 0, length) == length }
    }

    /** How many bytes arrived. */
    public val size: Long get() = lock.withLock { arrived }

    /** How many files are whole in what arrived. */
    public val entryCount: Int get() = salvage.entries

    /** Takes [length] bytes of [bytes] from [offset]. True when a file became whole with them. */
    public fun append(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Boolean {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) { "$length bytes from $offset are not in ${bytes.size}" }
        var done = 0
        lock.withLock {
            while (done < length) {
                val within = (arrived % BLOCK).toInt()
                if (within == 0) blocks += ByteArray(BLOCK)
                val n = minOf(length - done, BLOCK - within)
                bytes.copyInto(blocks.last(), within, offset + done, offset + done + n)
                arrived += n
                done += n
            }
        }
        val before = salvage.entries
        salvage.scan(arrived)
        return salvage.entries > before
    }

    /** What arrived so far, which stays as it is while more arrives. */
    public fun source(): KiteByteSource = Snapshot(size)

    /** A reader of the files that are whole so far. */
    public fun wholeEntries(): ZipReader = ZipReader.arriving(source(), password, salvage)

    private fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        var done = 0
        while (done < length) {
            val at = position + done
            val block = lock.withLock { if (at < arrived) blocks[(at / BLOCK).toInt()] else null } ?: break
            val within = (at % BLOCK).toInt()
            val n = minOf(length - done, BLOCK - within)
            block.copyInto(into, offset + done, within, within + n)
            done += n
        }
        return done
    }

    private inner class Snapshot(override val size: Long) : KiteByteSource {
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position >= size) return -1
            return readAt(position, into, offset, minOf(length.toLong(), size - position).toInt())
        }
    }

    private companion object {
        const val BLOCK = 256 * 1024
    }
}

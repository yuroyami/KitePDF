@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.ByteArrayRandomAccessSource
import io.github.yuroyami.archivekodec.archive.RandomAccessSource
import io.github.yuroyami.archivekodec.archive.asByteSource
import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.base.ArchiveIOException
import io.github.yuroyami.archivekodec.codec.CodecId
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/** The file of a comic, as an array or as a source. */
internal class ComicFile private constructor(private val bytes: ByteArray?, val source: KiteWatchedSource?) {
    constructor(bytes: ByteArray) : this(bytes, null)
    constructor(source: KiteByteSource) : this(null, source as? KiteWatchedSource ?: KiteWatchedSource(source))

    val size: Long = bytes?.size?.toLong() ?: source!!.size

    /** A view for one archive reader. Two readers of one source take turns through [lock], since the source may not be safe from two threads. */
    fun open(lock: KiteLock): RandomAccessSource = if (bytes != null) ByteArrayRandomAccessSource(bytes) else SharedSource(source!!, lock)

    /** Up to the first [length] bytes; fewer where the file is shorter or the source fails. */
    fun head(length: Int): ByteArray {
        if (bytes != null) return bytes.copyOf(minOf(bytes.size, length))
        val out = ByteArray(minOf(size, length.toLong()).toInt())
        var got = 0
        while (got < out.size) {
            val n = runCatching { source!!.read(got.toLong(), out, got, out.size - got) }.getOrDefault(-1)
            if (n <= 0) break
            got += n
        }
        return out.copyOf(got)
    }

    fun zip(password: String, parts: KiteFileParts?): ZipReader =
        if (bytes != null) ZipReader(bytes, password, parts) else ZipReader(source!!, password, parts)

    /** What kind of archive the file is, as [CbzDocument.archiveKindOf] names it, or null for a ZIP and for any other file. */
    fun kind(): String? = CbzDocument.kindBySignature(head(KIND_HEAD_BYTES)) ?: "TAR".takeIf { isPackedTar() }

    /**
     * Whether a compressor's output holds a TAR, which its first block says (#1436). One that holds
     * anything else, such as an `.svgz`, is no comic.
     */
    private fun isPackedTar(): Boolean {
        val codec = compressionOf(head(KIND_HEAD_BYTES))?: return false
        val decoder = Codecs.REGISTRY.decoder(codec) ?: return false
        return runCatching {
            val unpacked = decoder.source(open(KiteLock()).asByteSource())
            try {
                val block = ByteArray(TAR_MAGIC_END)
                var got = 0
                while (got < block.size) {
                    val n = unpacked.read(block, got, block.size - got)
                    if (n <= 0) break
                    got += n
                }
                CbzDocument.isTar(block)
            } finally {
                unpacked.close()
            }
        }.getOrDefault(false)
    }

    internal companion object {
        /** How much of a file the signatures take: up to the one of a TAR at offset 257. */
        const val KIND_HEAD_BYTES = 512
        private const val TAR_MAGIC_END = 262

        fun compressionOf(head: ByteArray): CodecId? {
            fun starts(vararg sig: Int) = head.size >= sig.size && sig.indices.all { (head[it].toInt() and 0xFF) == sig[it] }
            return when {
                starts(0x1F, 0x8B) -> CodecId.GZIP
                starts(0x42, 0x5A, 0x68) -> CodecId.BZIP2
                starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> CodecId.XZ
                starts(0x28, 0xB5, 0x2F, 0xFD) -> CodecId.ZSTD
                else -> null
            }
        }
    }

    /** A [KiteByteSource] as ArchiveKodec reads it. Closing it leaves [source] open, since the caller owns it. */
    class SharedSource(private val source: KiteByteSource, private val lock: KiteLock) : RandomAccessSource {
        override val size: Long = source.size

        override fun read(offset: Long, into: ByteArray, intoOffset: Int, length: Int): Int {
            if (length == 0) return 0
            if (offset >= size) return -1
            return try {
                lock.withLock { source.read(offset, into, intoOffset, length) }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                throw ArchiveIOException("the source failed at byte $offset", e, offset)
            }
        }
    }
}

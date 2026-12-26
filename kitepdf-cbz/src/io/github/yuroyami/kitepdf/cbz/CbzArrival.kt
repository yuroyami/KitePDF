@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.zip.ArrivingZip

/**
 * Opens a CBZ while its file still arrives, so that its first page shows before the last byte is there (#1437).
 * `KiteDoc.openUrlArriving` of kitepdf-net does this for a URL. Use this class with a network client of your own:
 *
 * ```kotlin
 * val arrival = CbzArrival()
 * while (true) {
 *     val piece = connection.nextBytes() ?: break
 *     arrival.append(piece)
 *     arrival.document?.let(::show)      // not null from the first page on, and always the same object
 * }
 * show(arrival.finish())
 * ```
 *
 * The [document] takes each page as it arrives. The pages have the order of their names, so a page can come
 * before others that are there already. [CbzDocument.isComplete] is false until [finish] or [fail], and
 * [CbzDocument.onRevision] tells of each change. The viewer follows it and keeps the page on the screen.
 *
 * The file stays in memory. Call [append], [finish] and [fail] from one thread at a time. The document can be
 * read from any thread meanwhile.
 *
 * @param password of an encrypted comic, or "" for none.
 */
public class CbzArrival(private val password: String = "") {
    private val zip = ArrivingZip(password)
    private var ended = false

    /** What a page list was last made of. */
    private var pagesSeen = 0

    /** How many files there were when [append] last made a list of them. */
    private var entriesSeen = 0

    /**
     * The comic with the pages that arrived so far. Null until the first page is whole, and to the end for a file
     * that does not show from its first bytes that it is a CBZ, which [finish] opens.
     */
    @kotlin.concurrent.Volatile
    public var document: CbzDocument? = null
        private set

    /** How many bytes arrived. */
    public val size: Long get() = zip.size

    /** The bytes that arrived so far. It stays as it is when more arrive. */
    public fun source(): KiteByteSource = zip.source()

    /**
     * Takes the next [length] bytes of the file, from [offset] of [bytes], and keeps a copy of them.
     *
     * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when the first page is there, is
     *   locked, and the password is wrong or missing.
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun append(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        check(!ended) { "the file has ended" }
        if (!zip.append(bytes, offset, length)) return
        // Each new list costs as much as all files before it, so a comic of very many small files takes some at a time.
        if (document != null && zip.entryCount - entriesSeen < zip.entryCount / 128) return
        entriesSeen = zip.entryCount
        val archive = ZipComicArchive(zip.wholeEntries())
        val names = CbzDocument.pageNames(archive)
        if (names.size == pagesSeen) return
        val open = document
        if (open != null) {
            open.arrived(archive, names, complete = false)
        } else {
            // A book has pictures too. Its first file is no picture, so it opens when all of it is there.
            if (archive.names.any { !isJunkEntry(it) && it !in names }) return
            archive.requireReadable(names)
            document = CbzDocument.arriving(archive, names)
        }
        pagesSeen = names.size
    }

    /**
     * Says that the file is all there, compares the pages with its list of files, and gives the comic: the
     * same [document] as before, or, when nothing showed until now, one that opens as [CbzDocument.open] does.
     *
     * @throws KiteFormatException when nothing showed until now and the file does not open.
     * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException in the same case, for a locked comic.
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun finish(): CbzDocument {
        if (ended) return document ?: throw KiteFormatException("the comic did not arrive", KiteFailureReason.CutOff)
        ended = true
        val open = document ?: return CbzDocument.open(zip.source(), password).also { document = it }
        val whole = ZipComicArchive(io.github.yuroyami.kitepdf.core.zip.ZipReader(zip.source(), password))
        val names = CbzDocument.pageNames(whole)
        // A list of files that cannot be read takes away no page that is on the screen.
        if (names.isEmpty()) {
            val archive = ZipComicArchive(zip.wholeEntries())
            open.arrived(archive, CbzDocument.pageNames(archive), complete = true, failure = whole.zip.failure)
        } else {
            open.arrived(whole, names, complete = true)
        }
        return open
    }

    /**
     * Says that the rest of the file does not come, because of [cause]. The [document] keeps the pages that
     * arrived, is complete, and gives [cause] as its [CbzDocument.arrivalFailure].
     */
    public fun fail(cause: KiteFormatException) {
        if (ended) return
        ended = true
        val archive = ZipComicArchive(zip.wholeEntries())
        document?.arrived(archive, CbzDocument.pageNames(archive), complete = true, failure = cause)
    }
}

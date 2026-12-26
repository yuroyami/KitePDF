package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/** The archive a comic reads its pages from: a ZIP (CBZ), or a RAR, 7z, TAR or LHA (CBR, CB7, CBT). */
internal interface ComicArchive {
    /** The entry names, in archive order. */
    val names: Collection<String>

    /** The bytes of [name], or null when it is absent or unreadable. */
    fun read(name: String): ByteArray?

    /** The first [maxBytes] bytes of [name], or null when it is absent or unreadable. */
    fun readPrefix(name: String, maxBytes: Int): ByteArray?

    /** The length of [name] in bytes, or null when the archive does not say. */
    fun sizeOf(name: String): Long?

    /**
     * Throws when the comic whose pages are [pages], in their order, cannot be shown: a
     * [KiteWrongPasswordException] when one is locked and the password does not open it.
     */
    fun requireReadable(pages: List<String>)

    /** Whether the end of the archive is missing, so that some pages can be. */
    val isCutOff: Boolean get() = false

    /** Whether [name] has the same data in [other], as far as the lists of files say. */
    fun isSame(name: String, other: ComicArchive): Boolean = false

    /** What reads the pages in one run, or null where each page reads by itself. */
    val solid: SolidPages? get() = null
}

/** A CBZ, through KitePDF's lenient [ZipReader]. */
internal class ZipComicArchive(val zip: ZipReader) : ComicArchive {
    override val names: Collection<String> get() = zip.names
    override fun read(name: String): ByteArray? = zip.read(name)
    override fun readPrefix(name: String, maxBytes: Int): ByteArray? = zip.readPrefix(name, maxBytes)
    override fun sizeOf(name: String): Long? = zip.entry(name)?.uncompressedSize?.takeIf { it >= 0 }

    override val isCutOff: Boolean get() = zip.isCutOff

    override fun isSame(name: String, other: ComicArchive): Boolean {
        val mine = zip.entry(name) ?: return false
        val theirs = (other as? ZipComicArchive)?.zip?.entry(name) ?: return false
        return mine.crc32 == theirs.crc32 && mine.uncompressedSize == theirs.uncompressedSize
    }

    override fun requireReadable(pages: List<String>) {
        // The list of files of a ZIP reads without its password, so a locked comic opened with blank pages (#1431).
        // One entry is enough: a comic has one password. A locked page that is damaged stays a blank page.
        val problem = pages.firstOrNull(zip::isLocked)?.let(zip::whyUnreadable) ?: return
        if (problem is KiteWrongPasswordException || (problem as? KiteFormatException)?.reason == KiteFailureReason.Unsupported) throw problem
    }
}

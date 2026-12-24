package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.isBlobUrl
import io.github.yuroyami.kitepdf.epub.isRemoteUrl
import io.github.yuroyami.kitepdf.epub.script.Nfc

/** Zip paths, and the URLs that name them in the files of a book (EPUB 3.3, 4.2). */
internal object EpubPaths {

    private const val HEX = "0123456789ABCDEF"

    /**
     * [path] as a URL string: every byte of its UTF-8 that a URL path cannot hold as itself is a
     * percent escape (RFC 3986, 3.3). A colon is one too, which a first step would read as a scheme.
     */
    fun encode(path: String): String {
        val out = StringBuilder(path.length)
        for (b in path.encodeToByteArray()) {
            val c = (b.toInt() and 0xFF).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "/-._~!$'()*+,;=@") out.append(c)
            else out.append('%').append(HEX[c.code shr 4]).append(HEX[c.code and 15])
        }
        return out.toString()
    }

    fun dirOf(path: String): String = path.substringBeforeLast('/', "")
    fun nameOf(path: String): String = path.substringAfterLast('/')

    /** The URL of the file at [target] in a file at [from], without a fragment. */
    fun relative(from: String, target: String): String {
        val home = dirOf(from).split('/').filter { it.isNotEmpty() }
        val to = target.split('/')
        var same = 0
        while (same < home.size && same < to.size - 1 && home[same] == to[same]) same++
        return "../".repeat(home.size - same) + encode(to.drop(same).joinToString("/"))
    }

    /** Whether [href] names nothing in the container: a URL with a scheme, a `//host` or a blob. */
    fun isOutside(href: String): Boolean {
        val h = href.trim()
        return isRemoteUrl(h) || KiteDataUrl.isDataUrl(h) || isBlobUrl(h) || h.startsWith("//") || SCHEME.containsMatchIn(h)
    }

    /** The zip path that [href] names in the file at [from], or null for one outside the container. */
    fun resolve(from: String, href: String): String? {
        val h = href.trim()
        if (isOutside(h)) return null
        val path = h.substringBefore('#').substringBefore('?')
        if (path.isEmpty()) return from
        return EpubDocument.resolvePath(dirOf(from), path)
    }

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    /**
     * Refuses a path that OCF does not allow (EPUB 3.3, 4.2.3): a name over 255 bytes, a path over
     * 65,535, a name that ends with a full stop, and the characters that file systems cannot hold. A space is allowed, but validators warn of it,
     * so a new name has none.
     */
    fun requireName(path: String) {
        require(path.isNotEmpty() && !path.startsWith('/') && !path.endsWith('/')) { "'$path' is not a file path in a book" }
        require(path.encodeToByteArray().size <= 65_535) { "The path is longer than a book can hold" }
        for (step in path.split('/')) {
            require(step.isNotEmpty() && step != "." && step != "..") { "'$path' has an empty step or a step up" }
            require(step.encodeToByteArray().size <= 255) { "The name '$step' is longer than 255 bytes" }
            require(!step.endsWith('.')) { "The name '$step' ends with a full stop, which a book does not allow" }
            for (c in step) require(!isForbidden(c) && !c.isWhitespace()) { "The name '$step' holds a space or a character that a file name in a book should not have" }
        }
        require(path != "mimetype" && !path.startsWith("META-INF/", ignoreCase = true)) { "$path is a file of the container, not of the book" }
    }

    private fun isForbidden(c: Char): Boolean = c in "\"*:<>?\\|" || c.code < 0x20 || c.code in 0x7F..0x9F ||
        c.code in 0xE000..0xF8FF || c.code in 0xFFF0..0xFFFF || c.code in 0xFDD0..0xFDEF

    /** [name] with everything that [requireName] refuses, and every space, as a hyphen. */
    fun safeName(name: String): String {
        val out = name.map { if (isForbidden(it) || it.isWhitespace() || it == '/' || it == '%' || it == '#') '-' else it }.joinToString("")
        return out.trimEnd('.').take(80).ifEmpty { "file" }
    }

    /**
     * What two names have in common that a file system takes for one: their normalized characters
     * without their case, as OCF compares them (EPUB 3.3, 4.2.3).
     */
    fun fold(path: String): String = Nfc.normalize(path).lowercase()
}

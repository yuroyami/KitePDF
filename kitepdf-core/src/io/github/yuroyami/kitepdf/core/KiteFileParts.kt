package io.github.yuroyami.kitepdf.core

/**
 * The other files of a comic that is split into several, such as `comic.part1.rar` and
 * `comic.part2.rar` (#1432). An app passes it to `open` with the file that the reader picked.
 *
 * ```kotlin
 * val folder = File("comics")
 * val parts = KiteFileParts("comic.part1.rar") { name -> File(folder, name).takeIf { it.exists() }?.let(::KiteFileSource) }
 * val comic = CbzDocument.open(KiteFileSource(File(folder, "comic.part1.rar")), parts = parts)
 * ```
 *
 * The names follow the programs that split an archive: `name.7z.001`, `name.7z.002` and so on,
 * `name.part1.rar`, `name.part2.rar`, the older `name.rar`, `name.r00`, `name.r01`, and `name.z01`,
 * `name.z02`, `name.zip`. A comic extension (`cbr`, `cbz`) counts as its archive's own.
 *
 * @property fileName the name of the file that `open` gets, without its folder.
 * @param open gives the file with a name, or null when there is none. The caller keeps each source
 *   open while it uses the document, and closes it after, as it does with the first one.
 */
public class KiteFileParts(
    public val fileName: String,
    private val open: (name: String) -> KiteByteSource?,
) {
    private val dot = fileName.lastIndexOf('.')
    private val stem = if (dot > 0) fileName.substring(0, dot) else fileName
    private val extension = if (dot > 0) fileName.substring(dot + 1) else ""

    /** For `name.7z.007`: its number. Only an archive is cut like that, so `report.2024` is a file of its own. */
    private val number: Int? = extension.takeIf { it.length in 2..9 && it.all(::isDigit) && stem.substringAfterLast('.', "").lowercase() in ARCHIVES }?.toInt()

    /** For `name.part2.rar`: where the digits start in [stem]. */
    private val partAt: Int = run {
        val marker = stem.lastIndexOf(".part", ignoreCase = true)
        val digits = if (marker > 0) stem.substring(marker + 5) else ""
        if (isRar(extension) && digits.length in 1..9 && digits.all(::isDigit)) marker + 5 else -1
    }

    /** For `name.z03` and `name.r03`: the letter. */
    private val oldLetter: Char? = extension.takeIf { it.length >= 3 && it.drop(1).all(::isDigit) && it[0].lowercaseChar() in 'r'..'z' }?.get(0)

    /** The part called [name], or null when there is none. */
    @KiteRawApi
    public fun part(name: String): KiteByteSource? = open(name)

    /**
     * The file that a reader has to start with: the first part, or for a split ZIP the last one, which
     * holds its list of files. It is [fileName] when that is the one, or when the name says nothing.
     */
    @KiteRawApi
    public val startName: String
        get() = when {
            number != null -> stem + "." + "1".padStart(extension.length, '0')
            partAt >= 0 -> stem.substring(0, partAt) + "1".padStart(stem.length - partAt, '0') + "." + extension
            oldLetter == 'z' || oldLetter == 'Z' -> "$stem." + cased("zip")
            oldLetter != null -> "$stem." + cased("rar")
            else -> fileName
        }

    /** The name of part [index], where 0 is [startName], or null when [fileName] has no parts by its name. */
    @KiteRawApi
    public fun nameOf(index: Int): String? {
        val start = startName
        if (index == 0) return start
        if (index < 0) return null
        if (start != fileName) return KiteFileParts(start, open).nameOf(index)
        return when {
            number != null -> stem + "." + (number + index).toString().padStart(extension.length, '0')
            partAt >= 0 -> stem.substring(0, partAt) + (stem.substring(partAt).toInt() + index).toString().padStart(stem.length - partAt, '0') + "." + extension
            extension.equals("zip", true) || extension.equals("cbz", true) -> "$stem." + cased("z") + index.toString().padStart(2, '0')
            isRar(extension) -> {
                // name.r00 to name.r99, then name.s00.
                val letter = 'r' + (index - 1) / 100
                if (letter > 'z') null else "$stem." + cased(letter.toString()) + ((index - 1) % 100).toString().padStart(2, '0')
            }
            else -> null
        }
    }

    private fun cased(name: String): String = if (extension.any { it.isLetter() } && extension.none { it.isLowerCase() }) name.uppercase() else name

    private fun isRar(extension: String): Boolean = extension.equals("rar", true) || extension.equals("cbr", true)

    private fun isDigit(c: Char): Boolean = c in '0'..'9'

    override fun toString(): String = "KiteFileParts($fileName)"

    private companion object {
        val ARCHIVES = setOf("7z", "cb7", "zip", "cbz", "rar", "cbr", "tar", "cbt", "exe", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst")
    }
}

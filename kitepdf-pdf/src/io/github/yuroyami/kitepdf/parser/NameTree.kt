package io.github.yuroyami.kitepdf.parser

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.missingAsNull

/**
 * Walker for PDF name trees (ISO 32000-1 §7.9.6). A name tree is a
 * balanced B-tree whose leaves are `/Names` arrays of `[key1 value1 key2
 * value2 …]` pairs. Non-leaf nodes carry `/Kids` arrays plus an optional
 * `/Limits [min max]` for skip-search; we don't bother with limits since
 * full-tree walks are cheap and correctness beats micro-optimisation here.
 *
 * Used for /Names /Dests, /Names /JavaScript, /Names /EmbeddedFiles, etc.
 */
internal object NameTreeWalker {

    /**
     * Walk a name-tree root and collect every leaf pair into a
     * key-preserving map. Insertion order is preserved (LinkedHashMap), so
     * callers that care about author-supplied order get it for free.
     */
    fun collect(root: PdfDictionary, refs: IndirectResolver): LinkedHashMap<String, PdfObject> {
        val out = LinkedHashMap<String, PdfObject>()
        walk(root, refs, out, depth = 0, seen = HashSet())
        return out
    }

    private fun walk(
        node: PdfDictionary,
        refs: IndirectResolver,
        out: MutableMap<String, PdfObject>,
        depth: Int,
        seen: HashSet<PdfReference>,
    ) {
        if (depth > MAX_DEPTH) return
        val names = node.getArray("Names", refs)
        if (names != null) {
            var i = 0
            while (i + 1 < names.size) {
                val key = (missingAsNull { names[i].resolve(refs) } as? PdfString)?.asText()
                if (key != null) out[key] = names[i + 1]
                i += 2
            }
        }
        val kids = node.getArray("Kids", refs) ?: return
        for (kid in kids) {
            // A tree visits each node once (ISO 32000-1, 7.9.6 and 7.9.7). The depth cap alone let
            // a node that lists itself twice double the calls at every level, 2^65 in all (#967).
            if (kid is PdfReference && !seen.add(kid)) continue
            val kidDict = when (kid) {
                is PdfReference -> refs.resolve(kid) as? PdfDictionary
                is PdfDictionary -> kid
                else -> null
            } ?: continue
            walk(kidDict, refs, out, depth + 1, seen)
        }
    }

    private const val MAX_DEPTH = 64
}

/**
 * Walker for PDF *number* trees (ISO 32000-1 §7.9.7). Same shape as a name
 * tree, but keys are integers (used for /PageLabels, /StructTreeRoot /ParentTree).
 */
internal object NumberTreeWalker {

    fun collect(root: PdfDictionary, refs: IndirectResolver): LinkedHashMap<Int, PdfObject> {
        val out = LinkedHashMap<Int, PdfObject>()
        walk(root, refs, out, depth = 0, seen = HashSet())
        return out
    }

    private fun walk(
        node: PdfDictionary,
        refs: IndirectResolver,
        out: MutableMap<Int, PdfObject>,
        depth: Int,
        seen: HashSet<PdfReference>,
    ) {
        if (depth > MAX_DEPTH) return
        val nums = node.getArray("Nums", refs)
        if (nums != null) {
            var i = 0
            while (i + 1 < nums.size) {
                val key = nums[i].asLongOrNull()?.toInt()
                if (key != null) out[key] = nums[i + 1]
                i += 2
            }
        }
        val kids = node.getArray("Kids", refs) ?: return
        for (kid in kids) {
            // A tree visits each node once (ISO 32000-1, 7.9.6 and 7.9.7). The depth cap alone let
            // a node that lists itself twice double the calls at every level, 2^65 in all (#967).
            if (kid is PdfReference && !seen.add(kid)) continue
            val kidDict = when (kid) {
                is PdfReference -> refs.resolve(kid) as? PdfDictionary
                is PdfDictionary -> kid
                else -> null
            } ?: continue
            walk(kidDict, refs, out, depth + 1, seen)
        }
    }

    private const val MAX_DEPTH = 64
}

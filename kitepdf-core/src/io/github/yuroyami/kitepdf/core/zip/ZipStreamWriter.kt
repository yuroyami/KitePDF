package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * Writes a ZIP archive to [sink] part by part. Each part is gone from memory once [put] returns, so an
 * archive of any length needs the memory of its largest part. [ZipPackage] is for an archive whose parts
 * change before it is written.
 *
 * The parts look as those of [ZipPackage]: the sizes stand before the bytes, and the time is 1980-01-01.
 */
@KiteRawApi
public class ZipStreamWriter(sink: KiteByteSink) {
    private val out = ZipRecordWriter(sink)
    private val names = HashSet<String>()
    private var finished = false

    /**
     * Writes the part [name]. [compress] is as in [ZipPackage.put].
     *
     * @throws IllegalArgumentException when there is a part [name] already, or [ZipPackage.put] refuses the name.
     */
    public fun put(name: String, bytes: ByteArray, compress: Boolean? = null) {
        check(!finished) { "The archive is finished" }
        ZipPackage.requireSafeName(name)
        require(names.add(name)) { "There is a part called $name already" }
        val (time, date) = ZipPackage.dosTime(null)
        ZipPackage.newEntry(out, name, bytes, compress, time, date)
    }

    /** Writes the directory of the archive. Nothing can follow. */
    public fun finish() {
        check(!finished) { "The archive is finished" }
        finished = true
        out.finish(ByteArray(0))
    }
}

package io.github.yuroyami.kitepdf.core.compression

import io.github.yuroyami.archivekodec.accel.node.NodeCodecs
import io.github.yuroyami.archivekodec.base.ArchiveException

internal actual fun systemZlib(data: ByteArray, maxOutputBytes: Int): ByteArray? =
    if (!NodeCodecs.isAvailable) null else try {
        NodeCodecs.ZLIB.decompress(data, Flate.limits(maxOutputBytes))
    } catch (_: ArchiveException) {
        null
    }

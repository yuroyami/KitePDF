package io.github.yuroyami.kitepdf.core.compression

import io.github.yuroyami.archivekodec.accel.apple.AppleCodecs
import io.github.yuroyami.archivekodec.base.ArchiveException

internal actual fun systemZlib(data: ByteArray, maxOutputBytes: Int): ByteArray? =
    try {
        AppleCodecs.ZLIB.decompress(data, Flate.limits(maxOutputBytes))
    } catch (_: ArchiveException) {
        null
    }

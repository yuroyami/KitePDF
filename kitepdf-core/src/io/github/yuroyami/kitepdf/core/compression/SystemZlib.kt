package io.github.yuroyami.kitepdf.core.compression

/**
 * The zlib stream [data] as the zlib of the system decodes it, or null when it has to go to the Kotlin decoder: there
 * is no system zlib here, the stream is damaged or has bytes after its end, or it holds more than [maxOutputBytes].
 */
internal expect fun systemZlib(data: ByteArray, maxOutputBytes: Int): ByteArray?

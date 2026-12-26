package io.github.yuroyami.kitepdf.compose

import platform.posix.usleep

internal actual fun pauseThread(): Boolean {
    usleep(PAUSE_MICROS)
    return true
}

private const val PAUSE_MICROS = 5_000u

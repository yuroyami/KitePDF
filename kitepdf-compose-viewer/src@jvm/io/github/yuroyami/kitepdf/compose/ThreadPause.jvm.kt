package io.github.yuroyami.kitepdf.compose

internal actual fun pauseThread(): Boolean {
    Thread.sleep(PAUSE_MS)
    return true
}

private const val PAUSE_MS = 5L

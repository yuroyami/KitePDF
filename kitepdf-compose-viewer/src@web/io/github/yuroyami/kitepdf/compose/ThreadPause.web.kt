package io.github.yuroyami.kitepdf.compose

/** One thread on this target, so nothing would happen meanwhile. */
internal actual fun pauseThread(): Boolean = false

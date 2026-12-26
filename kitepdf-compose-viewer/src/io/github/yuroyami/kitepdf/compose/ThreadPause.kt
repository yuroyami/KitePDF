package io.github.yuroyami.kitepdf.compose

/**
 * Blocks this thread for a few milliseconds and returns true, or returns false at once where the
 * thread is the only one. Call it on a lane of [newScriptLane], where blocking is allowed.
 */
internal expect fun pauseThread(): Boolean

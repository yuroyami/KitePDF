package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException

/** Raised when bytes are not a readable EPUB: no container, no OPF, empty spine. */
public class EpubFormatException : KiteFormatException {
    public constructor(message: String, cause: Throwable? = null) : super(message, cause)

    /** A failure whose [reason] is known (#1449). */
    public constructor(message: String, reason: KiteFailureReason, cause: Throwable? = null) : super(message, reason, cause)
}

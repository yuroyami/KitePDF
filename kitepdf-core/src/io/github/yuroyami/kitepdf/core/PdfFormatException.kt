package io.github.yuroyami.kitepdf.core

/** Raised for any structural PDF error: bad header, truncated stream, malformed xref, etc. */
public class PdfFormatException : KiteFormatException {
    public constructor(message: String, cause: Throwable? = null) : super(message, cause)

    /** A failure whose [reason] is known (#1449). */
    public constructor(message: String, reason: KiteFailureReason, cause: Throwable? = null) : super(message, reason, cause)
}

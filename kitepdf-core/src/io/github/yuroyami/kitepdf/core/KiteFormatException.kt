package io.github.yuroyami.kitepdf.core

/**
 * Common supertype for "these bytes are not a well-formed document of the
 * format this handler reads" failures. Format handlers throw a subtype
 * ([PdfFormatException], EpubFormatException, ...) with a precise message;
 * callers that prefer null-on-failure use the handler's `openOrNull`.
 */
public open class KiteFormatException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {

    /**
     * What is wrong with the file, so that an app can offer the next step without reading [message].
     * [KiteFailureReason.Damaged] where nothing more is known.
     */
    public var reason: KiteFailureReason = KiteFailureReason.Damaged
        private set

    /** A failure whose [reason] is known (#1449). */
    public constructor(message: String, reason: KiteFailureReason, cause: Throwable? = null) : this(message, cause) {
        this.reason = reason
    }
}

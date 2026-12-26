package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.archivekodec.base.ArchiveErrorKind
import io.github.yuroyami.archivekodec.base.ArchiveException
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException

/**
 * The reason behind [error], which a reader of ArchiveKodec threw, from its kind and not from its text
 * (#1449). An error that is none of the library's own comes from the source, so it is a failed read.
 */
@KiteRawApi
public fun archiveFailureReason(error: Throwable): KiteFailureReason = when (error) {
    is KiteFormatException -> error.reason
    is KiteWrongPasswordException -> error.reason
    is ArchiveException -> when (error.kind) {
        ArchiveErrorKind.UNSUPPORTED -> KiteFailureReason.Unsupported
        ArchiveErrorKind.LIMIT, ArchiveErrorKind.SIZE -> KiteFailureReason.TooLarge
        ArchiveErrorKind.PASSWORD -> KiteFailureReason.PasswordNeeded
        ArchiveErrorKind.IO, ArchiveErrorKind.CLOSED -> KiteFailureReason.ReadFailed
        else -> KiteFailureReason.Damaged
    }
    else -> KiteFailureReason.ReadFailed
}

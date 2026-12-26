package io.github.yuroyami.kitepdf.core

/**
 * Why a file did not open: [KiteFormatException.reason] and [KiteWrongPasswordException.reason] (#1449).
 * A later version can add an entry, so give a `when` over it an `else` branch.
 */
public enum class KiteFailureReason {
    /** The file is of a known format and its contents are wrong. */
    Damaged,

    /** The end of the file is missing, as after a download that stopped. A new download helps. */
    CutOff,

    /** The format, or a feature of it such as an encryption method, is not one that KitePDF reads. */
    Unsupported,

    /** The file, or a part of it, is over a limit that keeps a hostile file from filling the memory. */
    TooLarge,

    /** The file is locked, and the password is missing or wrong. */
    PasswordNeeded,

    /** The file is one of several parts, and another one is needed. The message names it. */
    PartMissing,

    /** The bytes could not be read: the file, the source or the network failed. A new try can help. */
    ReadFailed,
}

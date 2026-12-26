package karpublish

/**
 * A problem that the user can fix.
 *
 * The toolchain reports a failed task by printing its exception, so this one consists of nothing but the message.
 */
internal class KarPublishException(override val message: String) : Exception(message, null, false, false) {
    override fun toString(): String = message
}

internal fun fail(message: String): Nothing = throw KarPublishException(message)

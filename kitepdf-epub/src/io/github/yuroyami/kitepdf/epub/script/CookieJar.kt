package io.github.yuroyami.kitepdf.epub.script

/**
 * The cookies of a book's origin, as `document.cookie` sets and reads them (RFC 6265, 5; #1250).
 * They live as long as the session. No request ever carries one, so the domain, the path and the
 * `Secure` and `SameSite` attributes make no difference and are read past.
 *
 * Each call takes the time in milliseconds since the epoch, which is what `Date.now()` answers the
 * script, so a cookie expires when the script's own clock says so.
 */
internal class CookieJar {

    private class Cookie(val value: String, val expiresAt: Long)

    /** By name, in the order in which the cookies were made, which a new value keeps (RFC 6265, 5.4, step 2). */
    private val cookies = LinkedHashMap<String, Cookie>()

    /** What `document.cookie` answers: each cookie that has not expired. */
    fun read(time: Long): String {
        cookies.values.removeAll { it.expiresAt <= time }
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value.value}" }
    }

    /** Takes [line] as an assignment to `document.cookie` does (RFC 6265, 5.2 and 5.3). */
    fun set(line: String, time: Long) {
        val parts = line.split(';')
        val pair = parts[0]
        val eq = pair.indexOf('=')
        val name = pair.substring(0, eq.coerceAtLeast(0)).trim()
        if (name.isEmpty()) return
        val value = pair.substring(eq + 1).trim()
        if (name.length + value.length > MAX_COOKIE) return
        var expires: Long? = null
        var maxAge: Long? = null
        for (part in parts.drop(1)) {
            val at = part.indexOf('=')
            val argument = if (at < 0) "" else part.substring(at + 1).trim()
            when ((if (at < 0) part else part.substring(0, at)).trim().lowercase()) {
                "expires" -> parseDate(argument)?.let { expires = it }
                "max-age" -> ageMillis(argument)?.let { maxAge = it }
                // A script may not make a cookie that scripts cannot see (RFC 6265, 5.3, step 10).
                "httponly" -> return
            }
        }
        // Max-Age wins over Expires, and a session cookie lasts as long as the session.
        val until = maxAge?.let { if (it <= 0) Long.MIN_VALUE else time + it } ?: expires ?: Long.MAX_VALUE
        if (until <= time) {
            cookies.remove(name)
            return
        }
        if (name !in cookies && cookies.size >= MAX_COOKIES) cookies.remove(cookies.keys.first())
        cookies[name] = Cookie(value, until)
    }

    /** Max-Age in milliseconds, at most [MAX_AGE_SECONDS], or null for what is no whole number (RFC 6265, 5.2.2). */
    private fun ageMillis(text: String): Long? {
        val digits = text.removePrefix("-")
        if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
        if (text.startsWith("-")) return 0
        return minOf(digits.toLongOrNull() ?: Long.MAX_VALUE, MAX_AGE_SECONDS) * 1000
    }

    companion object {
        /** The most characters a cookie's name and value have, and the most cookies, as browsers limit them. */
        private const val MAX_COOKIE = 4096
        private const val MAX_COOKIES = 180
        private const val MAX_AGE_SECONDS = 400L * 24 * 60 * 60
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        /** A cookie date in milliseconds since the epoch, or null for a text that is none (RFC 6265, 5.1.1). */
        fun parseDate(text: String): Long? {
            var time: List<Int>? = null
            var day: Int? = null
            var month: Int? = null
            var year: Int? = null
            for (token in text.split { !it.isLetterOrDigit() && it != ':' }) {
                val digits = token.takeWhile { it in '0'..'9' }
                when {
                    time == null && timeOf(token) != null -> time = timeOf(token)
                    day == null && digits.length in 1..2 && ':' !in token -> day = digits.toInt()
                    month == null && token.take(3).lowercase() in MONTHS -> month = MONTHS.indexOf(token.take(3).lowercase()) + 1
                    year == null && digits.length in 2..4 && ':' !in token -> year = digits.toInt()
                }
            }
            val (h, m, s) = time ?: return null
            val y = (year ?: return null).let { if (it in 70..99) it + 1900 else if (it in 0..69) it + 2000 else it }
            val mo = month ?: return null
            val d = day ?: return null
            if (y < 1601 || d !in 1..31 || h > 23 || m > 59 || s > 59) return null
            return (daysFromEpoch(y, mo, d) * 86_400 + h * 3600 + m * 60 + s) * 1000
        }

        /** The hour, minute and second of a token such as `08:49:37`, each of one or two digits. */
        private fun timeOf(token: String): List<Int>? {
            val parts = token.split(':')
            if (parts.size != 3) return null
            return parts.mapIndexed { i, p ->
                val digits = p.takeWhile { it in '0'..'9' }
                if (digits.length !in 1..2 || i < 2 && digits.length != p.length) return null
                digits.toInt()
            }
        }

        private inline fun String.split(delimiter: (Char) -> Boolean): List<String> {
            val out = ArrayList<String>()
            var from = 0
            for (i in 0..length) {
                if (i < length && !delimiter(this[i])) continue
                if (i > from) out += substring(from, i)
                from = i + 1
            }
            return out
        }

        /** Days from 1 January 1970 to a date of the Gregorian calendar. */
        private fun daysFromEpoch(year: Int, month: Int, day: Int): Long {
            val y = if (month <= 2) year - 1L else year.toLong()
            val era = y / 400
            val yearOfEra = y - era * 400
            val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
            return era * 146_097 + yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - 719_468
        }
    }
}

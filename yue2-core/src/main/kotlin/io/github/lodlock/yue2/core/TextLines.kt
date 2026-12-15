package io.github.lodlock.yue2.core

/**
 * Line splitting with the same boundaries as Python's `str.splitlines()`, so line numbers and
 * header checks match the upstream tools byte for byte (CRLF files included).
 */
internal object TextLines {
    private fun isBreak(c: Char): Boolean = when (c) {
        '\n', '\r', '\u000B', '\u000C', '\u001C', '\u001D', '\u001E', '\u0085', ' ', ' ' -> true
        else -> false
    }

    /** Each element is (line without its terminator, the terminator). */
    fun split(text: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (isBreak(c)) {
                val end = if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i + 2 else i + 1
                out.add(text.substring(start, i) to text.substring(i, end))
                start = end
                i = end
            } else {
                i++
            }
        }
        if (start < text.length) out.add(text.substring(start) to "")
        return out
    }

    fun lines(text: String): List<String> = split(text).map { it.first }
}

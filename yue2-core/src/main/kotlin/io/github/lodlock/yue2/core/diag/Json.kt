package io.github.lodlock.yue2.core.diag

/** A small dependency-free JSON writer for diagnostics and reports. */
public object Json {
    public fun write(value: Any?): String = StringBuilder().also { append(it, value) }.toString()

    public fun append(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(value)
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> if (value.isFinite()) sb.append(value) else string(sb, value.toString())
            is Float -> if (value.isFinite()) sb.append(value) else string(sb, value.toString())
            is Number -> sb.append(value.toString())
            is CharSequence -> string(sb, value.toString())
            is Enum<*> -> string(sb, value.name)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    string(sb, k.toString())
                    sb.append(':')
                    append(sb, v)
                }
                sb.append('}')
            }
            is IntArray -> append(sb, value.asList())
            is LongArray -> append(sb, value.asList())
            is DoubleArray -> append(sb, value.asList())
            is Array<*> -> append(sb, value.asList())
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (v in value) {
                    if (!first) sb.append(',')
                    first = false
                    append(sb, v)
                }
                sb.append(']')
            }
            else -> string(sb, value.toString())
        }
    }

    private fun string(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ' || c == ' ' || c == ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }
}

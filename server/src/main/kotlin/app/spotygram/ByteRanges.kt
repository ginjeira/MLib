package app.spotygram

/**
 * HTTP byte-range parsing for media responses (RFC 9110).
 *
 * A multi-range request is answered with the first satisfiable range; that is
 * permitted and avoids multipart/byteranges in this small server. A range is
 * only 416-worthy when the header is a valid `bytes` unit but no listed range
 * can be satisfied. Unknown units and malformed ranges are ignored (the whole
 * file is served with 200), as required by RFC 9110 for an unsatisfiable or
 * unsupported Range header.
 */
object ByteRanges {
    sealed interface Result {
        data object None : Result

        data class Valid(val start: Long, val end: Long) : Result {
            val length: Long get() = end - start + 1
        }

        data object Invalid : Result
    }

    private sealed interface Single {
        data class Ok(val start: Long, val end: Long) : Single
        data object Unsatisfiable : Single
        data object Malformed : Single
    }

    fun parse(header: String?, size: Long): Result {
        if (header.isNullOrBlank()) return Result.None
        val trimmed = header.trim()
        val equals = trimmed.indexOf('=')
        // Unknown or missing units are not range requests for us: ignore the
        // header and let the caller send the full 200 response.
        if (equals <= 0) return Result.None
        if (!trimmed.substring(0, equals).trim().equals("bytes", ignoreCase = true)) {
            return Result.None
        }
        if (size <= 0) return Result.Invalid
        val spec = trimmed.substring(equals + 1)
        if (spec.isBlank()) return Result.None
        var unsatisfiable = false
        for (part in spec.split(',')) {
            when (val single = parseSingle(part.trim(), size)) {
                is Single.Ok -> return Result.Valid(single.start, single.end)
                Single.Unsatisfiable -> unsatisfiable = true
                Single.Malformed -> Unit
            }
        }
        // 416 is reserved for a valid `bytes` header whose ranges are all
        // unsatisfiable. If every part was malformed, ignore the header.
        return if (unsatisfiable) Result.Invalid else Result.None
    }

    private fun parseSingle(text: String, size: Long): Single {
        if (text.isEmpty()) return Single.Malformed
        val dash = text.indexOf('-')
        if (dash < 0 || text.indexOf('-', dash + 1) >= 0) return Single.Malformed
        val startText = text.substring(0, dash).trim()
        val endText = text.substring(dash + 1).trim()
        if (startText.isEmpty()) {
            if (endText.isEmpty()) return Single.Malformed
            val suffix = number(endText) ?: return Single.Malformed
            if (suffix <= 0) return Single.Unsatisfiable
            val length = suffix.coerceAtMost(size)
            return Single.Ok(size - length, size - 1)
        }
        val start = number(startText) ?: return Single.Malformed
        if (start !in 0 until size) return Single.Unsatisfiable
        val end =
            if (endText.isEmpty()) {
                size - 1
            } else {
                val parsed = number(endText) ?: return Single.Malformed
                if (parsed < start) return Single.Unsatisfiable
                parsed
            }
        return Single.Ok(start, end.coerceAtMost(size - 1))
    }

    /** Overflowing decimal digits clamp to [Long.MAX_VALUE] instead of failing. */
    private fun number(text: String): Long? {
        if (text.isEmpty()) return null
        if (!text.all { it in '0'..'9' }) return null
        return text.toLongOrNull() ?: Long.MAX_VALUE
    }
}

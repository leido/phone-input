// SPDX-License-Identifier: GPL-3.0-or-later
//
// Derived from NectarLink (© Bee / thtbee), GPL-3.0-or-later:
// core/.../UtteranceJoiner.chunkUtf8 (android/app/src/main/kotlin/app/nectarlink/android/ui/remote/RemoteMath.kt)
package dev.phoneinput.feature.remote

/**
 * Splits [text] on Unicode code-point boundaries into chunks of at most
 * [maxBytes] UTF-8 bytes (`docs/protocol/remote.md` §3: 1–256 bytes), dropping
 * control characters.
 */
object TextChunker {
    const val MAX_REMOTE_TEXT_BYTES = 256

    /**
     * What [sendTyped] sends, piece by piece: runs of printable ASCII in
     * chunks of at most [maxBytes], and every other character on its own.
     * A PC types text outside its keyboard layout one key at a time (Linux:
     * `wtype`), and it drops keys when a whole sentence arrives at once, so
     * the caller paces these pieces.
     */
    fun typedPieces(text: String, maxBytes: Int = MAX_REMOTE_TEXT_BYTES): List<String> {
        val pieces = mutableListOf<String>()
        val ascii = StringBuilder()
        fun flush() {
            if (ascii.isNotEmpty()) {
                for (chunk in chunk(ascii.toString(), maxBytes)) pieces.add(chunk)
                ascii.setLength(0)
            }
        }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = text[i]
            if (cp in 0x20..0x7E) {
                if (ascii.length >= maxBytes) flush()
                ascii.append(ch)
            } else {
                flush()
                if (!ch.isISOControl() && ch != '\u0000') pieces.add(String(Character.toChars(cp)))
            }
            i += Character.charCount(cp)
        }
        flush()
        return pieces
    }

    fun chunk(text: String, maxBytes: Int = MAX_REMOTE_TEXT_BYTES): List<String> {
        require(maxBytes >= 4) { "maxBytes must fit at least one UTF-8 code point" }
        val filtered = text.filter { !it.isISOControl() && it != '\u0000' }
        if (filtered.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var start = 0
        var currentBytes = 0
        var i = 0
        while (i < filtered.length) {
            val codePoint = Character.codePointAt(filtered, i)
            val charCount = Character.charCount(codePoint)
            val utf8Bytes = when {
                codePoint <= 0x7F -> 1
                codePoint <= 0x7FF -> 2
                codePoint <= 0xFFFF -> 3
                else -> 4
            }
            if (currentBytes + utf8Bytes > maxBytes && i > start) {
                chunks.add(filtered.substring(start, i))
                start = i
                currentBytes = 0
            }
            currentBytes += utf8Bytes
            i += charCount
        }
        if (start < filtered.length) {
            chunks.add(filtered.substring(start))
        }
        return chunks
    }
}

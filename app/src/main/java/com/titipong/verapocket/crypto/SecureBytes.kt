package com.titipong.verapocket.crypto

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Arrays

object SecureBytes {
    private val secureRandom = SecureRandom()

    const val MAX_PASSWORD_BYTES = 128

    fun randomBytes(size: Int): ByteArray {
        val out = ByteArray(size)
        secureRandom.nextBytes(out)
        return out
    }

    fun wipe(bytes: ByteArray?) {
        if (bytes != null) {
            Arrays.fill(bytes, 0.toByte())
        }
    }

    fun wipe(chars: CharArray?) {
        if (chars != null) {
            Arrays.fill(chars, '\u0000')
        }
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    /**
     * Encodes a password CharArray into UTF-8 bytes without creating an immutable String on the heap.
     * Truncates to VeraCrypt's maximum 128-byte non-system password length if exceeded.
     */
    fun encodePasswordUtf8(password: CharArray): ByteArray {
        if (password.isEmpty()) return ByteArray(0)
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val maxAllocated = (password.size.toLong() * 4L).coerceAtMost(512L).toInt()
        val byteBuffer = ByteBuffer.allocate(maxAllocated)
        val charBuffer = CharBuffer.wrap(password)
        encoder.encode(charBuffer, byteBuffer, true)
        encoder.flush(byteBuffer)
        val encodedLen = byteBuffer.position().coerceAtMost(MAX_PASSWORD_BYTES)
        val result = ByteArray(encodedLen)
        byteBuffer.flip()
        byteBuffer.get(result, 0, encodedLen)
        if (byteBuffer.hasArray()) {
            Arrays.fill(byteBuffer.array(), 0.toByte())
        }
        return result
    }
}

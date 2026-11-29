package com.titipong.verapocket.crypto

import java.io.InputStream

/**
 * Implements VeraCrypt Keyfile Pool mixing (src/Volume/Keyfile.cpp).
 * Order of keyfiles does not matter because bytewise modular addition commutes.
 */
object KeyfileProcessor {
    const val LEGACY_POOL_SIZE = 64
    const val EXTENDED_POOL_SIZE = 128
    const val MAX_KEYFILE_READ_BYTES = 1024 * 1024 // 1 MiB per VeraCrypt spec

    fun applyKeyfiles(passwordBytes: ByteArray, keyfileStreams: List<() -> InputStream>): ByteArray {
        if (keyfileStreams.isEmpty()) {
            return passwordBytes.copyOf()
        }

        val poolSize = if (passwordBytes.size <= LEGACY_POOL_SIZE) {
            LEGACY_POOL_SIZE
        } else {
            EXTENDED_POOL_SIZE
        }

        val pool = ByteArray(poolSize)
        val copyLen = passwordBytes.size.coerceAtMost(poolSize)
        System.arraycopy(passwordBytes, 0, pool, 0, copyLen)

        val readBuffer = ByteArray(8192)
        try {
            for (openStream in keyfileStreams) {
                val rollingCrc = VeraCryptCrc32.RollingPoolCrc32()
                var poolPos = 0
                var processedBytes = 0

                openStream().use { input ->
                    while (processedBytes < MAX_KEYFILE_READ_BYTES) {
                        val toRead = minOf(readBuffer.size, MAX_KEYFILE_READ_BYTES - processedBytes)
                        val read = input.read(readBuffer, 0, toRead)
                        if (read <= 0) break

                        for (i in 0 until read) {
                            val crc = rollingCrc.process(readBuffer[i])
                            pool[poolPos] = (pool[poolPos].toInt() + (crc ushr 24)).toByte()
                            poolPos++
                            pool[poolPos] = (pool[poolPos].toInt() + (crc ushr 16)).toByte()
                            poolPos++
                            pool[poolPos] = (pool[poolPos].toInt() + (crc ushr 8)).toByte()
                            poolPos++
                            pool[poolPos] = (pool[poolPos].toInt() + crc).toByte()
                            poolPos++

                            if (poolPos >= poolSize) {
                                poolPos = 0
                            }
                            processedBytes++
                            if (processedBytes >= MAX_KEYFILE_READ_BYTES) break
                        }
                    }
                }

                require(processedBytes > 0) { "Keyfile cannot be empty (0 bytes)" }
            }
            return pool
        } finally {
            SecureBytes.wipe(readBuffer)
        }
    }
}

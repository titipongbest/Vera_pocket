package com.titipong.verapocket.crypto

import org.bouncycastle.crypto.Digest
import org.bouncycastle.crypto.digests.Blake2sDigest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.digests.WhirlpoolDigest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object VeraCryptKdf {
    const val SALT_SIZE_BYTES = 64
    const val MAX_DERIVED_KEY_BYTES = 192 // Up to 3-cipher XTS cascade (6 * 32 bytes)

    fun deriveHeaderKeys(
        passwordBytes: ByteArray,
        salt: ByteArray,
        hash: VeraCryptHash,
        pim: Int,
        outputBytes: Int = MAX_DERIVED_KEY_BYTES,
        overrideIterations: Int? = null,
        abortFlag: AtomicBoolean? = null
    ): ByteArray {
        require(salt.size == SALT_SIZE_BYTES) { "VeraCrypt salt must be 64 bytes" }
        checkNotAborted(abortFlag)

        if (hash.isArgon2) {
            val argonOutBytes = minOf(outputBytes, 64)
            val iterations = overrideIterations ?: hash.iterationCount(pim)
            val memKiB = if (overrideIterations != null) 8 * 1024 else hash.argon2MemoryKiB(pim)
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withIterations(iterations)
                .withMemoryAsKB(memKiB)
                .withParallelism(1)
                .build()
            val out = ByteArray(argonOutBytes)
            val gen = Argon2BytesGenerator()
            gen.init(params)
            gen.generateBytes(passwordBytes, out, 0, argonOutBytes)
            checkNotAborted(abortFlag)
            return out
        }

        val iterations = overrideIterations ?: hash.iterationCount(pim)
        require(iterations > 0) { "PBKDF2 iterations must be positive" }

        // Use Android BoringSSL / JCA hardware-accelerated native HmacSHA512 & HmacSHA256 when available
        val jcaAlg = when (hash) {
            VeraCryptHash.SHA_512 -> "HmacSHA512"
            VeraCryptHash.SHA_256 -> "HmacSHA256"
            else -> null
        }

        if (jcaAlg != null) {
            val nativeResult = runCatching {
                pbkdf2JcaNative(jcaAlg, passwordBytes, salt, iterations, outputBytes, abortFlag)
            }
            if (nativeResult.isSuccess) {
                return nativeResult.getOrThrow()
            }
            if (nativeResult.exceptionOrNull() is CancellationException) {
                throw nativeResult.exceptionOrNull()!!
            }
        }

        return pbkdf2BouncyCastle(createDigest(hash), passwordBytes, salt, iterations, outputBytes, abortFlag)
    }

    /**
     * RFC 2898 PBKDF2-HMAC backed by native BoringSSL/JCA [Mac] (hardware ARMv8 SHA-2 accelerated on Android).
     * Supports raw arbitrary password bytes (required for VeraCrypt keyfile pool) and cooperative cancellation.
     */
    private fun pbkdf2JcaNative(
        macAlgorithm: String,
        passwordBytes: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int,
        abortFlag: AtomicBoolean?
    ): ByteArray {
        val mac = Mac.getInstance(macAlgorithm)
        // JCA SecretKeySpec forbids 0-length key; RFC 2104 treats empty HMAC key identically to all-zero key
        val effectiveKey = if (passwordBytes.isEmpty()) ByteArray(1) else passwordBytes
        mac.init(SecretKeySpec(effectiveKey, macAlgorithm))

        val hLen = mac.macLength
        val blockCount = (dkLen + hLen - 1) / hLen
        val derived = ByteArray(blockCount * hLen)
        val u = ByteArray(hLen)
        val t = ByteArray(hLen)
        val intBlock = ByteArray(4)

        try {
            for (blockIndex in 1..blockCount) {
                checkNotAborted(abortFlag)
                intBlock[0] = ((blockIndex ushr 24) and 0xFF).toByte()
                intBlock[1] = ((blockIndex ushr 16) and 0xFF).toByte()
                intBlock[2] = ((blockIndex ushr 8) and 0xFF).toByte()
                intBlock[3] = (blockIndex and 0xFF).toByte()

                mac.update(salt)
                mac.update(intBlock)
                mac.doFinal(u, 0)
                System.arraycopy(u, 0, t, 0, hLen)

                for (iter in 1 until iterations) {
                    if ((iter and 0x7FF) == 0) {
                        checkNotAborted(abortFlag)
                    }
                    mac.update(u, 0, hLen)
                    mac.doFinal(u, 0)
                    for (j in 0 until hLen) {
                        t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                    }
                }
                System.arraycopy(t, 0, derived, (blockIndex - 1) * hLen, hLen)
            }
            return derived.copyOf(dkLen)
        } finally {
            SecureBytes.wipe(u)
            SecureBytes.wipe(t)
            SecureBytes.wipe(derived)
        }
    }

    /**
     * Cooperative-cancellable RFC 2898 PBKDF2-HMAC using BouncyCastle HMac (for BLAKE2s-256 & Whirlpool).
     */
    private fun pbkdf2BouncyCastle(
        digest: Digest,
        passwordBytes: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int,
        abortFlag: AtomicBoolean?
    ): ByteArray {
        val hmac = HMac(digest)
        hmac.init(KeyParameter(passwordBytes))
        val hLen = hmac.macSize
        val blockCount = (dkLen + hLen - 1) / hLen
        val derived = ByteArray(blockCount * hLen)
        val u = ByteArray(hLen)
        val t = ByteArray(hLen)
        val intBlock = ByteArray(4)

        try {
            for (blockIndex in 1..blockCount) {
                checkNotAborted(abortFlag)
                intBlock[0] = ((blockIndex ushr 24) and 0xFF).toByte()
                intBlock[1] = ((blockIndex ushr 16) and 0xFF).toByte()
                intBlock[2] = ((blockIndex ushr 8) and 0xFF).toByte()
                intBlock[3] = (blockIndex and 0xFF).toByte()

                hmac.update(salt, 0, salt.size)
                hmac.update(intBlock, 0, 4)
                hmac.doFinal(u, 0)
                System.arraycopy(u, 0, t, 0, hLen)

                for (iter in 1 until iterations) {
                    if ((iter and 0x7FF) == 0) {
                        checkNotAborted(abortFlag)
                    }
                    hmac.update(u, 0, hLen)
                    hmac.doFinal(u, 0)
                    for (j in 0 until hLen) {
                        t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                    }
                }
                System.arraycopy(t, 0, derived, (blockIndex - 1) * hLen, hLen)
            }
            return derived.copyOf(dkLen)
        } finally {
            SecureBytes.wipe(u)
            SecureBytes.wipe(t)
            SecureBytes.wipe(derived)
        }
    }

    private fun checkNotAborted(abortFlag: AtomicBoolean?) {
        if ((abortFlag != null && abortFlag.get()) || Thread.currentThread().isInterrupted) {
            throw CancellationException("Key derivation aborted")
        }
    }

    private fun createDigest(hash: VeraCryptHash): Digest = when (hash) {
        VeraCryptHash.SHA_512 -> SHA512Digest()
        VeraCryptHash.SHA_256 -> SHA256Digest()
        VeraCryptHash.BLAKE2S_256 -> Blake2sDigest(256)
        VeraCryptHash.WHIRLPOOL -> WhirlpoolDigest()
        VeraCryptHash.ARGON2ID -> error("Argon2id handled separately")
    }
}

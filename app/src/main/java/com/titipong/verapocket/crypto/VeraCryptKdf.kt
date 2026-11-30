package com.titipong.verapocket.crypto

import org.bouncycastle.crypto.Digest
import org.bouncycastle.crypto.digests.Blake2sDigest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.digests.WhirlpoolDigest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter

object VeraCryptKdf {
    const val SALT_SIZE_BYTES = 64
    const val MAX_DERIVED_KEY_BYTES = 192 // Up to 3-cipher XTS cascade (6 * 32 bytes)

    fun deriveHeaderKeys(
        passwordBytes: ByteArray,
        salt: ByteArray,
        hash: VeraCryptHash,
        pim: Int,
        outputBytes: Int = MAX_DERIVED_KEY_BYTES,
        overrideIterations: Int? = null
    ): ByteArray {
        require(salt.size == SALT_SIZE_BYTES) { "VeraCrypt salt must be 64 bytes" }

        if (hash.isArgon2) {
            // VeraCrypt Argon2id uses fixed 64-byte header key derivation (`ARGON2_HEADER_KEYDATA_SIZE = 64`)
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
            return out
        }

        val iterations = overrideIterations ?: hash.iterationCount(pim)
        require(iterations > 0) { "PBKDF2 iterations must be positive" }

        val generator = PKCS5S2ParametersGenerator(createDigest(hash))
        generator.init(passwordBytes, salt, iterations)
        val param = generator.generateDerivedMacParameters(outputBytes * 8) as KeyParameter
        return param.key.copyOf(outputBytes)
    }

    private fun createDigest(hash: VeraCryptHash): Digest = when (hash) {
        VeraCryptHash.SHA_512 -> SHA512Digest()
        VeraCryptHash.SHA_256 -> SHA256Digest()
        VeraCryptHash.BLAKE2S_256 -> Blake2sDigest(256)
        VeraCryptHash.WHIRLPOOL -> WhirlpoolDigest()
        VeraCryptHash.ARGON2ID -> error("Argon2id handled separately")
    }
}

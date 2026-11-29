package com.titipong.verapocket.crypto

import org.bouncycastle.crypto.Digest
import org.bouncycastle.crypto.digests.Blake2sDigest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.digests.WhirlpoolDigest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter

object VeraCryptKdf {
    const val SALT_SIZE_BYTES = 64

    fun deriveHeaderKeys(
        passwordBytes: ByteArray,
        salt: ByteArray,
        hash: VeraCryptHash,
        pim: Int,
        outputBytes: Int = 64,
        overrideIterations: Int? = null
    ): ByteArray {
        require(salt.size == SALT_SIZE_BYTES) { "VeraCrypt salt must be 64 bytes" }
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
    }
}

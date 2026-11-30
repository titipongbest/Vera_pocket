package com.titipong.verapocket.crypto

enum class PrimitiveBlockCipher {
    AES,
    SERPENT,
    TWOFISH
}

/**
 * All 8 official VeraCrypt XTS encryption algorithms (single & cascade).
 * [encryptionChain] is ordered from first applied cipher during encryption to last,
 * matching `c_cipher_tab` in VeraCrypt `src/Common/Crypto.c`.
 */
enum class VeraCryptCipher(
    val displayName: String,
    val encryptionChain: List<PrimitiveBlockCipher>
) {
    AES_256("AES-256", listOf(PrimitiveBlockCipher.AES)),
    SERPENT_256("Serpent-256", listOf(PrimitiveBlockCipher.SERPENT)),
    TWOFISH_256("Twofish-256", listOf(PrimitiveBlockCipher.TWOFISH)),
    AES_TWOFISH("AES(Twofish)", listOf(PrimitiveBlockCipher.TWOFISH, PrimitiveBlockCipher.AES)),
    AES_TWOFISH_SERPENT(
        "AES(Twofish(Serpent))",
        listOf(PrimitiveBlockCipher.SERPENT, PrimitiveBlockCipher.TWOFISH, PrimitiveBlockCipher.AES)
    ),
    SERPENT_AES("Serpent(AES)", listOf(PrimitiveBlockCipher.AES, PrimitiveBlockCipher.SERPENT)),
    SERPENT_TWOFISH_AES(
        "Serpent(Twofish(AES))",
        listOf(PrimitiveBlockCipher.AES, PrimitiveBlockCipher.TWOFISH, PrimitiveBlockCipher.SERPENT)
    ),
    TWOFISH_SERPENT("Twofish(Serpent)", listOf(PrimitiveBlockCipher.SERPENT, PrimitiveBlockCipher.TWOFISH));

    val primaryKeyTotalBytes: Int get() = encryptionChain.size * 32
    val xtsTotalKeyBytes: Int get() = primaryKeyTotalBytes * 2

    companion object {
        val singleCiphers = listOf(AES_256, SERPENT_256, TWOFISH_256)
    }
}

enum class VeraCryptHash(val displayName: String, val isArgon2: Boolean = false) {
    SHA_512("SHA-512"),
    SHA_256("SHA-256"),
    BLAKE2S_256("BLAKE2s-256"),
    WHIRLPOOL("Whirlpool"),
    ARGON2ID("Argon2id", isArgon2 = true);

    /**
     * Exact iteration count for non-system VeraCrypt file containers (`Pkcs5.c`):
     * - PBKDF2 default (PIM <= 0): 500,000 iterations; custom PIM (> 0): 15,000 + (PIM * 1,000).
     * - Argon2id: default PIM = 12 -> t_cost = 6, m_cost = 416 MiB.
     */
    fun iterationCount(pim: Int): Int {
        if (isArgon2) {
            val effPim = if (pim <= 0) 12 else pim
            return if (effPim <= 31) {
                3 + ((effPim - 1) / 3)
            } else {
                13 + (effPim - 31)
            }
        }
        if (pim <= 0) return 500_000
        val computed = 15_000L + (pim.toLong() * 1_000L)
        require(computed in 1L..Int.MAX_VALUE.toLong()) { "Invalid PIM value: $pim" }
        return computed.toInt()
    }

    fun argon2MemoryKiB(pim: Int): Int {
        val effPim = if (pim <= 0) 12 else pim
        val mib = (64 + (effPim - 1) * 32).coerceAtMost(1024)
        return mib * 1024
    }

    companion object {
        val pbkdf2Hashes = listOf(SHA_512, SHA_256, BLAKE2S_256, WHIRLPOOL)
    }
}

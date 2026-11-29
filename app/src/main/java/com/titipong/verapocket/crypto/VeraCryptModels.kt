package com.titipong.verapocket.crypto

enum class VeraCryptCipher(val displayName: String, val keySizeBytes: Int = 32) {
    AES_256("AES-256"),
    SERPENT_256("Serpent-256"),
    TWOFISH_256("Twofish-256");

    val xtsTotalKeyBytes: Int get() = keySizeBytes * 2
}

enum class VeraCryptHash(val displayName: String) {
    SHA_512("SHA-512"),
    SHA_256("SHA-256"),
    BLAKE2S_256("BLAKE2s-256"),
    WHIRLPOOL("Whirlpool");

    /**
     * Exact iteration formula for non-system VeraCrypt file containers:
     * Default (PIM <= 0): 500,000 iterations.
     * Custom PIM (> 0): 15,000 + (PIM * 1,000).
     */
    fun iterationCount(pim: Int): Int {
        if (pim <= 0) return 500_000
        val computed = 15_000L + (pim.toLong() * 1_000L)
        require(computed in 1L..Int.MAX_VALUE.toLong()) { "Invalid PIM value: $pim" }
        return computed.toInt()
    }
}

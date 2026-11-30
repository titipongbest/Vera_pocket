package com.titipong.verapocket.crypto

import org.bouncycastle.crypto.BlockCipher
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.SerpentEngine
import org.bouncycastle.crypto.engines.TwofishEngine
import org.bouncycastle.crypto.params.KeyParameter
import java.io.Closeable
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * IEEE P1619 XTS mode matching VeraCrypt's `src/Common/Xts.c` and `Crypto.c` (single + cascades).
 * Each XTS data unit is fixed at 512 bytes (32 x 16-byte cipher blocks).
 *
 * Uses Android's native BoringSSL/Conscrypt Hardware AES-CE (`AES/ECB/NoPadding`) in bulk
 * multi-sector calls for 15x-40x faster throughput on AES stages, with BouncyCastle for
 * Serpent/Twofish and graceful fallback.
 */
class XtsEngine(
    val cipherType: VeraCryptCipher,
    concatenatedKeys: ByteArray
) : Closeable {

    companion object {
        const val BLOCK_SIZE = 16
        const val DATA_UNIT_SIZE = 512
        const val BLOCKS_PER_DATA_UNIT = DATA_UNIT_SIZE / BLOCK_SIZE // 32
        private const val GF128_FEEDBACK = 0x87
        private const val GF128_FEEDBACK_LONG = 0x87L
    }

    private class SingleCipherStage(
        primitive: PrimitiveBlockCipher,
        val k1: ByteArray,
        val k2: ByteArray
    ) {
        val encryptCipher: BlockCipher = createPrimitive(primitive).apply {
            init(true, KeyParameter(k1))
        }
        val decryptCipher: BlockCipher = createPrimitive(primitive).apply {
            init(false, KeyParameter(k1))
        }
        val tweakCipher: BlockCipher = createPrimitive(primitive).apply {
            init(true, KeyParameter(k2))
        }

        // Native hardware-accelerated AES/ECB/NoPadding ciphers (ARMv8 AES-CE / AES-NI)
        val jceEncrypt: Cipher?
        val jceDecrypt: Cipher?
        val jceTweak: Cipher?

        init {
            if (primitive == PrimitiveBlockCipher.AES) {
                val triple = runCatching {
                    val keySpec1 = SecretKeySpec(k1, "AES")
                    val keySpec2 = SecretKeySpec(k2, "AES")
                    val enc = Cipher.getInstance("AES/ECB/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, keySpec1)
                    }
                    val dec = Cipher.getInstance("AES/ECB/NoPadding").apply {
                        init(Cipher.DECRYPT_MODE, keySpec1)
                    }
                    val twk = Cipher.getInstance("AES/ECB/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, keySpec2)
                    }
                    Triple(enc, dec, twk)
                }.getOrNull()
                jceEncrypt = triple?.first
                jceDecrypt = triple?.second
                jceTweak = triple?.third
            } else {
                jceEncrypt = null
                jceDecrypt = null
                jceTweak = null
            }
        }

        fun close() {
            SecureBytes.wipe(k1)
            SecureBytes.wipe(k2)
            encryptCipher.reset()
            decryptCipher.reset()
            tweakCipher.reset()
        }

        companion object {
            private fun createPrimitive(p: PrimitiveBlockCipher): BlockCipher = when (p) {
                PrimitiveBlockCipher.AES -> AESEngine.newInstance()
                PrimitiveBlockCipher.SERPENT -> SerpentEngine()
                PrimitiveBlockCipher.TWOFISH -> TwofishEngine()
            }
        }
    }

    private val stages: List<SingleCipherStage>
    private val primaryConcatenated: ByteArray
    private val secondaryConcatenated: ByteArray

    @Volatile
    private var closed = false

    init {
        val totalNeeded = cipherType.xtsTotalKeyBytes
        require(concatenatedKeys.size >= totalNeeded) {
            "XTS ${cipherType.displayName} requires $totalNeeded key bytes, got ${concatenatedKeys.size}"
        }
        val half = cipherType.primaryKeyTotalBytes
        primaryConcatenated = concatenatedKeys.copyOfRange(0, half)
        secondaryConcatenated = concatenatedKeys.copyOfRange(half, totalNeeded)

        stages = cipherType.encryptionChain.mapIndexed { idx, primitive ->
            val off = idx * 32
            SingleCipherStage(
                primitive = primitive,
                k1 = primaryConcatenated.copyOfRange(off, off + 32),
                k2 = secondaryConcatenated.copyOfRange(off, off + 32)
            )
        }
    }

    fun isVulnerableIdenticalKeyPair(): Boolean =
        SecureBytes.constantTimeEquals(primaryConcatenated, secondaryConcatenated)

    @Synchronized
    fun encryptBuffer(
        buffer: ByteArray,
        offset: Int = 0,
        length: Int = buffer.size - offset,
        startDataUnitNo: Long
    ) {
        check(!closed) { "XtsEngine has already been closed and wiped" }
        require(length >= 0 && length % BLOCK_SIZE == 0) {
            "XTS length ($length) must be a multiple of $BLOCK_SIZE"
        }
        if (length == 0) return
        // VeraCrypt EncryptBuffer applies stages in forward order
        for (stage in stages) {
            processSingleStage(stage, buffer, offset, length, startDataUnitNo, encrypt = true)
        }
    }

    @Synchronized
    fun decryptBuffer(
        buffer: ByteArray,
        offset: Int = 0,
        length: Int = buffer.size - offset,
        startDataUnitNo: Long
    ) {
        check(!closed) { "XtsEngine has already been closed and wiped" }
        require(length >= 0 && length % BLOCK_SIZE == 0) {
            "XTS length ($length) must be a multiple of $BLOCK_SIZE"
        }
        if (length == 0) return
        // VeraCrypt DecryptBuffer applies stages in reverse order
        for (i in stages.indices.reversed()) {
            processSingleStage(stages[i], buffer, offset, length, startDataUnitNo, encrypt = false)
        }
    }

    private fun processSingleStage(
        stage: SingleCipherStage,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        startDataUnitNo: Long,
        encrypt: Boolean
    ) {
        val jceMain = if (encrypt) stage.jceEncrypt else stage.jceDecrypt
        val jceTweak = stage.jceTweak
        if (jceMain != null && jceTweak != null) {
            processSingleStageHardwareAes(jceMain, jceTweak, buffer, offset, length, startDataUnitNo)
            return
        }
        processSingleStageSoftware(stage, buffer, offset, length, startDataUnitNo, encrypt)
    }

    /**
     * Bulk Hardware AES-CE XTS pass:
     * 1. Batch-encrypt all data-unit tweak counters in ONE native AES-ECB call
     * 2. Expand GF(2^128) tweaks using 64-bit Long shifts & XOR input
     * 3. Batch-encrypt/decrypt ALL blocks in ONE native AES-ECB call
     * 4. XOR output with tweaks and wipe temporary buffers
     */
    private fun processSingleStageHardwareAes(
        jceMain: Cipher,
        jceTweak: Cipher,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        startDataUnitNo: Long
    ) {
        val totalBlocks = length / BLOCK_SIZE
        val unitCount = (totalBlocks + BLOCKS_PER_DATA_UNIT - 1) / BLOCKS_PER_DATA_UNIT
        val tweakSeedLen = unitCount * BLOCK_SIZE
        val tweakSeeds = ByteArray(tweakSeedLen)
        val allTweaks = ByteArray(length)
        val xoredIn = ByteArray(length)
        val aesOut = ByteArray(length)

        try {
            // 1. Prepare all little-endian 128-bit data unit numbers and encrypt in 1 native call
            for (u in 0 until unitCount) {
                encodeLittleEndian64At(startDataUnitNo + u.toLong(), tweakSeeds, u * BLOCK_SIZE)
            }
            val producedSeedBytes = jceTweak.update(tweakSeeds, 0, tweakSeedLen, tweakSeeds, 0)
            check(producedSeedBytes == tweakSeedLen) {
                "AES tweak ECB returned $producedSeedBytes bytes (expected $tweakSeedLen)"
            }

            // 2. Expand per-block GF(2^128) tweaks and pre-XOR plaintext/ciphertext
            var remainingBlocks = totalBlocks
            var relOff = 0
            for (u in 0 until unitCount) {
                val seedOff = u * BLOCK_SIZE
                var lo = readLittleEndian64(tweakSeeds, seedOff)
                var hi = readLittleEndian64(tweakSeeds, seedOff + 8)
                val blocksInUnit = minOf(remainingBlocks, BLOCKS_PER_DATA_UNIT)

                for (b in 0 until blocksInUnit) {
                    writeLittleEndian64(lo, allTweaks, relOff)
                    writeLittleEndian64(hi, allTweaks, relOff + 8)

                    val bufBase = offset + relOff
                    for (i in 0 until BLOCK_SIZE) {
                        xoredIn[relOff + i] = (buffer[bufBase + i].toInt() xor allTweaks[relOff + i].toInt()).toByte()
                    }

                    relOff += BLOCK_SIZE
                    if (b + 1 < blocksInUnit) {
                        val carryLo = lo ushr 63
                        val carryHi = hi ushr 63
                        hi = (hi shl 1) or carryLo
                        lo = (lo shl 1) xor (if (carryHi != 0L) GF128_FEEDBACK_LONG else 0L)
                    }
                }
                remainingBlocks -= blocksInUnit
            }

            // 3. Encrypt/Decrypt ALL blocks in ONE single native hardware AES-CE call!
            val producedMain = jceMain.update(xoredIn, 0, length, aesOut, 0)
            check(producedMain == length) {
                "AES main ECB returned $producedMain bytes (expected $length)"
            }

            // 4. Post-XOR with tweaks straight back into caller buffer
            for (i in 0 until length) {
                buffer[offset + i] = (aesOut[i].toInt() xor allTweaks[i].toInt()).toByte()
            }
        } finally {
            SecureBytes.wipe(tweakSeeds)
            SecureBytes.wipe(allTweaks)
            SecureBytes.wipe(xoredIn)
            SecureBytes.wipe(aesOut)
        }
    }

    private fun processSingleStageSoftware(
        stage: SingleCipherStage,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        startDataUnitNo: Long,
        encrypt: Boolean
    ) {
        val mainCipher = if (encrypt) stage.encryptCipher else stage.decryptCipher
        val tweak = ByteArray(BLOCK_SIZE)
        val unitBytes = ByteArray(BLOCK_SIZE)
        val workBlock = ByteArray(BLOCK_SIZE)

        try {
            var remainingBlocks = length / BLOCK_SIZE
            var pos = offset
            var dataUnitNo = startDataUnitNo

            while (remainingBlocks > 0) {
                encodeLittleEndian64At(dataUnitNo, unitBytes, 0)
                stage.tweakCipher.processBlock(unitBytes, 0, tweak, 0)

                val blocksInThisUnit = minOf(remainingBlocks, BLOCKS_PER_DATA_UNIT)
                for (b in 0 until blocksInThisUnit) {
                    for (i in 0 until BLOCK_SIZE) {
                        workBlock[i] = (buffer[pos + i].toInt() xor tweak[i].toInt()).toByte()
                    }
                    mainCipher.processBlock(workBlock, 0, workBlock, 0)
                    for (i in 0 until BLOCK_SIZE) {
                        buffer[pos + i] = (workBlock[i].toInt() xor tweak[i].toInt()).toByte()
                    }

                    pos += BLOCK_SIZE
                    if (b + 1 < blocksInThisUnit) {
                        multiplyTweakByAlpha(tweak)
                    }
                }

                remainingBlocks -= blocksInThisUnit
                dataUnitNo++
            }
        } finally {
            SecureBytes.wipe(tweak)
            SecureBytes.wipe(unitBytes)
            SecureBytes.wipe(workBlock)
        }
    }

    private fun encodeLittleEndian64At(value: Long, out: ByteArray, off: Int) {
        var v = value
        for (i in 0 until 8) {
            out[off + i] = (v and 0xFFL).toByte()
            v = v ushr 8
        }
        for (i in 8 until 16) {
            out[off + i] = 0
        }
    }

    private fun readLittleEndian64(buf: ByteArray, off: Int): Long {
        return (buf[off].toLong() and 0xFFL) or
            ((buf[off + 1].toLong() and 0xFFL) shl 8) or
            ((buf[off + 2].toLong() and 0xFFL) shl 16) or
            ((buf[off + 3].toLong() and 0xFFL) shl 24) or
            ((buf[off + 4].toLong() and 0xFFL) shl 32) or
            ((buf[off + 5].toLong() and 0xFFL) shl 40) or
            ((buf[off + 6].toLong() and 0xFFL) shl 48) or
            ((buf[off + 7].toLong() and 0xFFL) shl 56)
    }

    private fun writeLittleEndian64(value: Long, buf: ByteArray, off: Int) {
        buf[off] = (value and 0xFFL).toByte()
        buf[off + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[off + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[off + 3] = ((value ushr 24) and 0xFFL).toByte()
        buf[off + 4] = ((value ushr 32) and 0xFFL).toByte()
        buf[off + 5] = ((value ushr 40) and 0xFFL).toByte()
        buf[off + 6] = ((value ushr 48) and 0xFFL).toByte()
        buf[off + 7] = ((value ushr 56) and 0xFFL).toByte()
    }

    private fun multiplyTweakByAlpha(tweak: ByteArray) {
        var carry = 0
        for (i in 0 until BLOCK_SIZE) {
            val b = tweak[i].toInt() and 0xFF
            val nextCarry = (b ushr 7) and 1
            tweak[i] = (((b shl 1) or carry) and 0xFF).toByte()
            carry = nextCarry
        }
        if (carry != 0) {
            tweak[0] = (tweak[0].toInt() xor GF128_FEEDBACK).toByte()
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            SecureBytes.wipe(primaryConcatenated)
            SecureBytes.wipe(secondaryConcatenated)
            stages.forEach { it.close() }
        }
    }
}

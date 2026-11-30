package com.titipong.verapocket.crypto

import org.bouncycastle.crypto.BlockCipher
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.SerpentEngine
import org.bouncycastle.crypto.engines.TwofishEngine
import org.bouncycastle.crypto.params.KeyParameter
import java.io.Closeable

/**
 * IEEE P1619 XTS mode matching VeraCrypt's `src/Common/Xts.c` and `Crypto.c` (single + cascades).
 * Each XTS data unit is fixed at 512 bytes (32 x 16-byte cipher blocks).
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
        val mainCipher = if (encrypt) stage.encryptCipher else stage.decryptCipher
        val tweak = ByteArray(BLOCK_SIZE)
        val unitBytes = ByteArray(BLOCK_SIZE)
        val workBlock = ByteArray(BLOCK_SIZE)

        try {
            var remainingBlocks = length / BLOCK_SIZE
            var pos = offset
            var dataUnitNo = startDataUnitNo

            while (remainingBlocks > 0) {
                encodeLittleEndian64(dataUnitNo, unitBytes)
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

    private fun encodeLittleEndian64(value: Long, out16: ByteArray) {
        var v = value
        for (i in 0 until 8) {
            out16[i] = (v and 0xFFL).toByte()
            v = v ushr 8
        }
        for (i in 8 until 16) {
            out16[i] = 0
        }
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

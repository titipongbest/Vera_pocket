package com.titipong.verapocket.crypto

import org.bouncycastle.crypto.BlockCipher
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.SerpentEngine
import org.bouncycastle.crypto.engines.TwofishEngine
import org.bouncycastle.crypto.params.KeyParameter
import java.io.Closeable

/**
 * IEEE P1619 XTS mode matching VeraCrypt's src/Common/Xts.c.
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

    private val primaryKey: ByteArray
    private val secondaryKey: ByteArray
    private val encryptCipher: BlockCipher
    private val decryptCipher: BlockCipher
    private val tweakCipher: BlockCipher

    @Volatile
    private var closed = false

    init {
        val keyLen = cipherType.keySizeBytes
        require(concatenatedKeys.size >= keyLen * 2) {
            "XTS requires ${keyLen * 2} key bytes, got ${concatenatedKeys.size}"
        }
        primaryKey = concatenatedKeys.copyOfRange(0, keyLen)
        secondaryKey = concatenatedKeys.copyOfRange(keyLen, keyLen * 2)

        encryptCipher = newBlockCipher(cipherType).apply {
            init(true, KeyParameter(primaryKey))
        }
        decryptCipher = newBlockCipher(cipherType).apply {
            init(false, KeyParameter(primaryKey))
        }
        tweakCipher = newBlockCipher(cipherType).apply {
            init(true, KeyParameter(secondaryKey))
        }
    }

    fun isVulnerableIdenticalKeyPair(): Boolean =
        SecureBytes.constantTimeEquals(primaryKey, secondaryKey)

    /**
     * Encrypts [length] bytes in-place starting at [offset], aligned to 16-byte blocks.
     * For volume headers (448 bytes), [startDataUnitNo] is 0.
     * For volume sectors at host byte offset H, [startDataUnitNo] is H / 512.
     */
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
        processBuffer(buffer, offset, length, startDataUnitNo, encrypt = true)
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
        processBuffer(buffer, offset, length, startDataUnitNo, encrypt = false)
    }

    private fun processBuffer(
        buffer: ByteArray,
        offset: Int,
        length: Int,
        startDataUnitNo: Long,
        encrypt: Boolean
    ) {
        val mainCipher = if (encrypt) encryptCipher else decryptCipher
        val tweak = ByteArray(BLOCK_SIZE)
        val unitBytes = ByteArray(BLOCK_SIZE)
        val workBlock = ByteArray(BLOCK_SIZE)

        try {
            var remainingBlocks = length / BLOCK_SIZE
            var pos = offset
            var dataUnitNo = startDataUnitNo

            while (remainingBlocks > 0) {
                encodeLittleEndian64(dataUnitNo, unitBytes)
                tweakCipher.processBlock(unitBytes, 0, tweak, 0)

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

    /**
     * Multiply 128-bit little-endian polynomial in GF(2^128) by alpha (x),
     * modulo x^128 + x^7 + x^2 + x + 1 (feedback byte 0x87).
     */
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
            SecureBytes.wipe(primaryKey)
            SecureBytes.wipe(secondaryKey)
            encryptCipher.reset()
            decryptCipher.reset()
            tweakCipher.reset()
        }
    }

    private fun newBlockCipher(type: VeraCryptCipher): BlockCipher = when (type) {
        VeraCryptCipher.AES_256 -> AESEngine.newInstance()
        VeraCryptCipher.SERPENT_256 -> SerpentEngine()
        VeraCryptCipher.TWOFISH_256 -> TwofishEngine()
    }
}

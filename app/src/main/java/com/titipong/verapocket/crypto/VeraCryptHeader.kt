package com.titipong.verapocket.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * VeraCrypt Volume Header v5 (512 effective bytes inside a 65,536-byte header slot).
 * Exact layout verified against VeraCrypt src/Common/Volumes.c and Volumes.h.
 */
data class DecryptedHeaderInfo(
    val cipher: VeraCryptCipher,
    val hash: VeraCryptHash,
    val pim: Int,
    val headerVersion: Int,
    val requiredProgramVersion: Int,
    val hiddenVolumeSize: Long,
    val volumeDataSize: Long,
    val encryptedAreaStart: Long,
    val encryptedAreaLength: Long,
    val flags: Int,
    val sectorSize: Int,
    val masterKeyData: ByteArray
) {
    val isHiddenVolume: Boolean get() = hiddenVolumeSize != 0L

    fun wipeSecrets() {
        SecureBytes.wipe(masterKeyData)
    }
}

object VeraCryptHeader {
    const val HEADER_SLOT_SIZE = 65_536
    const val HEADER_EFFECTIVE_SIZE = 512
    const val SALT_OFFSET = 0
    const val SALT_SIZE = 64
    const val ENCRYPTED_DATA_OFFSET = 64
    const val ENCRYPTED_DATA_SIZE = 448 // 512 - 64

    const val OFFSET_MAGIC = 64
    const val OFFSET_HEADER_VERSION = 68
    const val OFFSET_REQUIRED_VERSION = 70
    const val OFFSET_KEY_AREA_CRC = 72
    const val OFFSET_HIDDEN_VOLUME_SIZE = 92
    const val OFFSET_VOLUME_SIZE = 100
    const val OFFSET_ENCRYPTED_AREA_START = 108
    const val OFFSET_ENCRYPTED_AREA_LENGTH = 116
    const val OFFSET_FLAGS = 124
    const val OFFSET_SECTOR_SIZE = 128
    const val OFFSET_HEADER_CRC = 252
    const val OFFSET_MASTER_KEYDATA = 256
    const val MASTER_KEYDATA_SIZE = 256

    const val MAGIC_VERA = 0x56455241 // ASCII "VERA"
    const val CURRENT_HEADER_VERSION = 0x0005
    const val MIN_REQUIRED_PROGRAM_VERSION = 0x010B
    const val STANDARD_DATA_AREA_OFFSET = 131_072L
    const val BACKUP_HEADER_GROUP_SIZE = 131_072L
    const val PRIMARY_HEADER_OFFSET = 0L
    const val HIDDEN_HEADER_OFFSET = 65_536L
    const val BACKUP_PRIMARY_OFFSET_FROM_END = 131_072L
    const val BACKUP_HIDDEN_OFFSET_FROM_END = 65_536L
    const val DEFAULT_SECTOR_SIZE = 512

    /**
     * Attempts to decrypt a 512-byte VeraCrypt header using the supplied password (after keyfile processing).
     * If [preferredHash] or [preferredCipher] are null, tests standard combinations automatically.
     */
    fun tryDecryptHeader(
        encryptedHeader512: ByteArray,
        effectivePasswordBytes: ByteArray,
        pim: Int = 0,
        preferredHash: VeraCryptHash? = null,
        preferredCipher: VeraCryptCipher? = null,
        overrideIterations: Int? = null
    ): DecryptedHeaderInfo? {
        require(encryptedHeader512.size >= HEADER_EFFECTIVE_SIZE) {
            "Header buffer must be at least 512 bytes"
        }

        val salt = encryptedHeader512.copyOfRange(SALT_OFFSET, SALT_OFFSET + SALT_SIZE)
        val hashesToTry = preferredHash?.let { listOf(it) } ?: VeraCryptHash.entries
        val ciphersToTry = preferredCipher?.let { listOf(it) } ?: VeraCryptCipher.entries

        val candidate = ByteArray(HEADER_EFFECTIVE_SIZE)

        try {
            for (hash in hashesToTry) {
                val derivedKey = VeraCryptKdf.deriveHeaderKeys(
                    passwordBytes = effectivePasswordBytes,
                    salt = salt,
                    hash = hash,
                    pim = pim,
                    outputBytes = 64,
                    overrideIterations = overrideIterations
                )
                try {
                    for (cipher in ciphersToTry) {
                        System.arraycopy(encryptedHeader512, 0, candidate, 0, HEADER_EFFECTIVE_SIZE)
                        XtsEngine(cipher, derivedKey).use { headerXts ->
                            headerXts.decryptBuffer(
                                buffer = candidate,
                                offset = ENCRYPTED_DATA_OFFSET,
                                length = ENCRYPTED_DATA_SIZE,
                                startDataUnitNo = 0L
                            )
                        }

                        val parsed = parseAndValidateDecryptedHeader(candidate, cipher, hash, pim)
                        if (parsed != null) {
                            return parsed
                        }
                    }
                } finally {
                    SecureBytes.wipe(derivedKey)
                }
            }
            return null
        } finally {
            SecureBytes.wipe(candidate)
        }
    }

    private fun parseAndValidateDecryptedHeader(
        decrypted512: ByteArray,
        cipher: VeraCryptCipher,
        hash: VeraCryptHash,
        pim: Int
    ): DecryptedHeaderInfo? {
        val bb = ByteBuffer.wrap(decrypted512).order(ByteOrder.BIG_ENDIAN)
        val magic = bb.getInt(OFFSET_MAGIC)
        if (magic != MAGIC_VERA) return null

        val headerVersion = bb.getShort(OFFSET_HEADER_VERSION).toInt() and 0xFFFF
        if (headerVersion < 3 || headerVersion > CURRENT_HEADER_VERSION) return null

        if (headerVersion >= 4) {
            val expectedHeaderCrc = bb.getInt(OFFSET_HEADER_CRC)
            val actualHeaderCrc = VeraCryptCrc32.compute(
                decrypted512,
                OFFSET_MAGIC,
                OFFSET_HEADER_CRC - OFFSET_MAGIC
            )
            if (expectedHeaderCrc != actualHeaderCrc) return null
        }

        val expectedKeyCrc = bb.getInt(OFFSET_KEY_AREA_CRC)
        val actualKeyCrc = VeraCryptCrc32.compute(
            decrypted512,
            OFFSET_MASTER_KEYDATA,
            MASTER_KEYDATA_SIZE
        )
        if (expectedKeyCrc != actualKeyCrc) return null

        val requiredVersion = bb.getShort(OFFSET_REQUIRED_VERSION).toInt() and 0xFFFF
        val hiddenVolSize = bb.getLong(OFFSET_HIDDEN_VOLUME_SIZE)
        val volumeSize = bb.getLong(OFFSET_VOLUME_SIZE)
        val encAreaStart = bb.getLong(OFFSET_ENCRYPTED_AREA_START)
        val encAreaLength = bb.getLong(OFFSET_ENCRYPTED_AREA_LENGTH)
        val flags = bb.getInt(OFFSET_FLAGS)
        val sectorSize = if (headerVersion >= 5) {
            bb.getInt(OFFSET_SECTOR_SIZE)
        } else {
            DEFAULT_SECTOR_SIZE
        }

        if (sectorSize < 512 || sectorSize > 4096 || sectorSize % XtsEngine.DATA_UNIT_SIZE != 0) {
            return null
        }
        if (volumeSize <= 0L || encAreaStart < 0L || encAreaLength <= 0L) {
            return null
        }

        val masterKeys = decrypted512.copyOfRange(
            OFFSET_MASTER_KEYDATA,
            OFFSET_MASTER_KEYDATA + cipher.xtsTotalKeyBytes
        )
        // Reject weak identical XTS halves per VeraCrypt NIST SP 800-38E check
        val half = cipher.keySizeBytes
        if (SecureBytes.constantTimeEquals(
                masterKeys.copyOfRange(0, half),
                masterKeys.copyOfRange(half, half * 2)
            )
        ) {
            SecureBytes.wipe(masterKeys)
            return null
        }

        return DecryptedHeaderInfo(
            cipher = cipher,
            hash = hash,
            pim = pim,
            headerVersion = headerVersion,
            requiredProgramVersion = requiredVersion,
            hiddenVolumeSize = hiddenVolSize,
            volumeDataSize = volumeSize,
            encryptedAreaStart = encAreaStart,
            encryptedAreaLength = encAreaLength,
            flags = flags,
            sectorSize = sectorSize,
            masterKeyData = masterKeys
        )
    }

    /**
     * Builds a full 65,536-byte VeraCrypt header slot:
     * - Bytes 0..63: fresh CSPRNG 64-byte salt
     * - Bytes 64..511: XTS-encrypted v5 header
     * - Bytes 512..65535: XTS-encrypted random padding (indistinguishable from random data)
     */
    fun buildEncryptedHeaderSlot(
        effectivePasswordBytes: ByteArray,
        cipher: VeraCryptCipher,
        hash: VeraCryptHash,
        pim: Int,
        masterKeyData64: ByteArray,
        volumeDataSize: Long,
        encryptedAreaStart: Long = STANDARD_DATA_AREA_OFFSET,
        encryptedAreaLength: Long = volumeDataSize,
        hiddenVolumeSize: Long = 0L,
        sectorSize: Int = DEFAULT_SECTOR_SIZE,
        flags: Int = 0,
        overrideIterations: Int? = null
    ): ByteArray {
        require(masterKeyData64.size >= cipher.xtsTotalKeyBytes) {
            "Master key data must be at least ${cipher.xtsTotalKeyBytes} bytes"
        }
        val half = cipher.keySizeBytes
        require(
            !SecureBytes.constantTimeEquals(
                masterKeyData64.copyOfRange(0, half),
                masterKeyData64.copyOfRange(half, half * 2)
            )
        ) { "Primary and secondary XTS master keys must not be identical" }

        val slot = SecureBytes.randomBytes(HEADER_SLOT_SIZE)
        val salt = SecureBytes.randomBytes(SALT_SIZE)
        val plainHeader = ByteArray(HEADER_EFFECTIVE_SIZE)
        val fullMasterKeyArea = ByteArray(MASTER_KEYDATA_SIZE)
        val derivedHeaderKey = VeraCryptKdf.deriveHeaderKeys(
            passwordBytes = effectivePasswordBytes,
            salt = salt,
            hash = hash,
            pim = pim,
            outputBytes = 64,
            overrideIterations = overrideIterations
        )

        try {
            System.arraycopy(salt, 0, plainHeader, SALT_OFFSET, SALT_SIZE)
            System.arraycopy(masterKeyData64, 0, fullMasterKeyArea, 0, cipher.xtsTotalKeyBytes)
            // Fill remaining unused cascade master key bytes with CSPRNG bytes like VeraCrypt
            if (cipher.xtsTotalKeyBytes < MASTER_KEYDATA_SIZE) {
                val tail = SecureBytes.randomBytes(MASTER_KEYDATA_SIZE - cipher.xtsTotalKeyBytes)
                System.arraycopy(
                    tail,
                    0,
                    fullMasterKeyArea,
                    cipher.xtsTotalKeyBytes,
                    tail.size
                )
                SecureBytes.wipe(tail)
            }
            System.arraycopy(
                fullMasterKeyArea,
                0,
                plainHeader,
                OFFSET_MASTER_KEYDATA,
                MASTER_KEYDATA_SIZE
            )

            val bb = ByteBuffer.wrap(plainHeader).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(OFFSET_MAGIC, MAGIC_VERA)
            bb.putShort(OFFSET_HEADER_VERSION, CURRENT_HEADER_VERSION.toShort())
            bb.putShort(OFFSET_REQUIRED_VERSION, MIN_REQUIRED_PROGRAM_VERSION.toShort())

            val keyAreaCrc = VeraCryptCrc32.compute(
                plainHeader,
                OFFSET_MASTER_KEYDATA,
                MASTER_KEYDATA_SIZE
            )
            bb.putInt(OFFSET_KEY_AREA_CRC, keyAreaCrc)
            bb.putLong(OFFSET_HIDDEN_VOLUME_SIZE, hiddenVolumeSize)
            bb.putLong(OFFSET_VOLUME_SIZE, volumeDataSize)
            bb.putLong(OFFSET_ENCRYPTED_AREA_START, encryptedAreaStart)
            bb.putLong(OFFSET_ENCRYPTED_AREA_LENGTH, encryptedAreaLength)
            bb.putInt(OFFSET_FLAGS, flags)
            bb.putInt(OFFSET_SECTOR_SIZE, sectorSize)

            val headerFieldsCrc = VeraCryptCrc32.compute(
                plainHeader,
                OFFSET_MAGIC,
                OFFSET_HEADER_CRC - OFFSET_MAGIC
            )
            bb.putInt(OFFSET_HEADER_CRC, headerFieldsCrc)

            XtsEngine(cipher, derivedHeaderKey).use { headerXts ->
                headerXts.encryptBuffer(
                    buffer = plainHeader,
                    offset = ENCRYPTED_DATA_OFFSET,
                    length = ENCRYPTED_DATA_SIZE,
                    startDataUnitNo = 0L
                )
            }

            System.arraycopy(plainHeader, 0, slot, 0, HEADER_EFFECTIVE_SIZE)
            return slot
        } finally {
            SecureBytes.wipe(plainHeader)
            SecureBytes.wipe(fullMasterKeyArea)
            SecureBytes.wipe(derivedHeaderKey)
            SecureBytes.wipe(salt)
        }
    }
}

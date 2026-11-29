package com.titipong.verapocket.crypto

/**
 * IEEE 802.3 CRC-32 matching VeraCrypt's Common/Crc.c and Volume/Crc32.h.
 */
object VeraCryptCrc32 {
    private val table = IntArray(256).apply {
        for (i in 0 until 256) {
            var c = i
            repeat(8) {
                c = if ((c and 1) != 0) {
                    (c ushr 1) xor -0x12477ce0 // 0xEDB88320
                } else {
                    c ushr 1
                }
            }
            this[i] = c
        }
    }

    /**
     * Standard finalized CRC-32 (equivalent to VeraCrypt GetCrc32).
     */
    fun compute(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = -1 // 0xFFFFFFFF
        for (i in offset until (offset + length)) {
            val idx = (crc xor data[i].toInt()) and 0xFF
            crc = table[idx] xor (crc ushr 8)
        }
        return crc xor -1
    }

    /**
     * Rolling un-finalized CRC-32 matching VeraCrypt::Crc32::Process(uint8) used in Keyfile::Apply.
     */
    class RollingPoolCrc32 {
        private var crcValue: Int = -1 // 0xFFFFFFFF

        fun process(byteVal: Byte): Int {
            val idx = (crcValue xor byteVal.toInt()) and 0xFF
            crcValue = table[idx] xor (crcValue ushr 8)
            return crcValue
        }
    }
}

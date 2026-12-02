from __future__ import annotations

import zlib

# Precompute IEEE 802.3 reflected CRC-32 lookup table for RollingPoolCrc32
_CRC_TABLE = [0] * 256
for _i in range(256):
    _c = _i
    for _ in range(8):
        if _c & 1:
            _c = (_c >> 1) ^ 0xEDB88320
        else:
            _c >>= 1
    _CRC_TABLE[_i] = _c


def compute_crc32(data: bytes | bytearray | memoryview, offset: int = 0, length: int | None = None) -> int:
    """Standard finalized unsigned 32-bit IEEE 802.3 CRC-32 (matching VeraCrypt GetCrc32)."""
    if length is None:
        view = memoryview(data)[offset:]
    else:
        view = memoryview(data)[offset : offset + length]
    return zlib.crc32(view) & 0xFFFFFFFF


class RollingPoolCrc32:
    """Rolling un-finalized CRC-32 matching VeraCrypt::Crc32::Process(uint8) used in Keyfile::Apply."""

    __slots__ = ("_crc",)

    def __init__(self) -> None:
        self._crc: int = 0xFFFFFFFF

    def process(self, byte_val: int) -> int:
        idx = (self._crc ^ (byte_val & 0xFF)) & 0xFF
        self._crc = (_CRC_TABLE[idx] ^ (self._crc >> 8)) & 0xFFFFFFFF
        return self._crc

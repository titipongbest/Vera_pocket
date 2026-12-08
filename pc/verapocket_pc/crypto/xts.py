from __future__ import annotations

import hmac
import struct
import threading

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

from .block_ciphers import AesBlockCipher, SerpentBlockCipher, TwofishBlockCipher
from .models import PrimitiveBlockCipher, VeraCryptCipher, wipe_bytearray

BLOCK_SIZE = 16
DATA_UNIT_SIZE = 512
BLOCKS_PER_DATA_UNIT = DATA_UNIT_SIZE // BLOCK_SIZE
_GF128_FEEDBACK = 0x87


def _xor_bytes(a: bytes, b: bytes) -> bytes:
    """Fast C-speed big-int XOR for equal-length byte strings."""
    n = len(a)
    return (int.from_bytes(a, "little") ^ int.from_bytes(b, "little")).to_bytes(n, "little")


class _SingleCipherStage:
    def __init__(self, primitive: PrimitiveBlockCipher, k1: bytes | bytearray, k2: bytes | bytearray) -> None:
        self.primitive = primitive
        self._k1 = bytearray(k1)
        self._k2 = bytearray(k2)
        self._xts_key: bytearray | None = (
            bytearray(self._k1) + bytearray(self._k2) if primitive == PrimitiveBlockCipher.AES else None
        )
        if primitive == PrimitiveBlockCipher.AES:
            self._main = AesBlockCipher(self._k1)
            self._tweak = AesBlockCipher(self._k2)
        elif primitive == PrimitiveBlockCipher.SERPENT:
            self._main = SerpentBlockCipher(self._k1)
            self._tweak = SerpentBlockCipher(self._k2)
        elif primitive == PrimitiveBlockCipher.TWOFISH:
            self._main = TwofishBlockCipher(self._k1)
            self._tweak = TwofishBlockCipher(self._k2)
        else:
            raise ValueError(f"Unsupported primitive: {primitive}")

    def process(self, data: bytes, start_data_unit_no: int, encrypt: bool) -> bytes:
        length = len(data)
        if length == 0:
            return b""
        if length % BLOCK_SIZE != 0:
            raise ValueError(f"XTS length ({length}) must be a multiple of {BLOCK_SIZE}")

        # Ultra-fast native OpenSSL C IEEE P1619 AES-XTS path when processing AES stages!
        if self._xts_key is not None:
            alg = algorithms.AES(self._xts_key)
            out_parts: list[bytes] = []
            offset = 0
            unit_no = start_data_unit_no
            while offset < length:
                step = min(DATA_UNIT_SIZE, length - offset)
                tweak = struct.pack("<QQ", unit_no & 0xFFFFFFFFFFFFFFFF, 0)
                c = Cipher(alg, modes.XTS(tweak))
                ctx = c.encryptor() if encrypt else c.decryptor()
                out_parts.append(ctx.update(data[offset : offset + step]) + ctx.finalize())
                offset += step
                unit_no += 1
            return b"".join(out_parts)

        # Software XTS path for Serpent / Twofish stages
        total_blocks = length // BLOCK_SIZE
        unit_count = (total_blocks + BLOCKS_PER_DATA_UNIT - 1) // BLOCKS_PER_DATA_UNIT
        tweak_seeds = b"".join(
            struct.pack("<QQ", (start_data_unit_no + u) & 0xFFFFFFFFFFFFFFFF, 0)
            for u in range(unit_count)
        )
        enc_seeds = self._tweak.encrypt_blocks(tweak_seeds)

        tweaks = bytearray(length)
        remaining = total_blocks
        rel_off = 0
        try:
            for u in range(unit_count):
                lo, hi = struct.unpack_from("<QQ", enc_seeds, u * BLOCK_SIZE)
                blocks_in_unit = min(remaining, BLOCKS_PER_DATA_UNIT)
                for b in range(blocks_in_unit):
                    struct.pack_into("<QQ", tweaks, rel_off, lo, hi)
                    rel_off += BLOCK_SIZE
                    if b + 1 < blocks_in_unit:
                        carry_lo = (lo >> 63) & 1
                        carry_hi = (hi >> 63) & 1
                        hi = ((hi << 1) & 0xFFFFFFFFFFFFFFFF) | carry_lo
                        lo = ((lo << 1) & 0xFFFFFFFFFFFFFFFF) ^ (_GF128_FEEDBACK if carry_hi else 0)
                remaining -= blocks_in_unit

            tweaks_bytes = bytes(tweaks)
            xored = _xor_bytes(data, tweaks_bytes)
            processed = self._main.encrypt_blocks(xored) if encrypt else self._main.decrypt_blocks(xored)
            return _xor_bytes(processed, tweaks_bytes)
        finally:
            wipe_bytearray(tweaks)

    def close(self) -> None:
        if getattr(self, "_main", None) is not None:
            self._main.close()
            self._main = None
        if getattr(self, "_tweak", None) is not None:
            self._tweak.close()
            self._tweak = None
        wipe_bytearray(self._k1)
        wipe_bytearray(self._k2)
        wipe_bytearray(self._xts_key)
        self._xts_key = None


class XtsEngine:
    """IEEE P1619 XTS engine matching VeraCrypt src/Common/Xts.c and Crypto.c (single + cascades)."""

    BLOCK_SIZE = BLOCK_SIZE
    DATA_UNIT_SIZE = DATA_UNIT_SIZE

    def __init__(self, cipher_type: VeraCryptCipher, concatenated_keys: bytes | bytearray) -> None:
        total_needed = cipher_type.xts_total_key_bytes
        if len(concatenated_keys) < total_needed:
            raise ValueError(
                f"XTS {cipher_type.display_name} requires {total_needed} key bytes, got {len(concatenated_keys)}"
            )
        self.cipher_type = cipher_type
        self._lock = threading.Lock()
        self._closed = False
        half = cipher_type.primary_key_total_bytes
        self._primary = bytearray(concatenated_keys[:half])
        self._secondary = bytearray(concatenated_keys[half:total_needed])
        self._stages = [
            _SingleCipherStage(
                primitive=prim,
                k1=self._primary[idx * 32 : (idx + 1) * 32],
                k2=self._secondary[idx * 32 : (idx + 1) * 32],
            )
            for idx, prim in enumerate(cipher_type.encryption_chain)
        ]

    def is_vulnerable_identical_key_pair(self) -> bool:
        return hmac.compare_digest(self._primary, self._secondary)

    def encrypt_bytes(self, data: bytes, start_data_unit_no: int) -> bytes:
        with self._lock:
            if self._closed:
                raise RuntimeError("XtsEngine has already been closed and wiped")
            buf = data
            for stage in self._stages:
                buf = stage.process(buf, start_data_unit_no, encrypt=True)
            return buf

    def decrypt_bytes(self, data: bytes, start_data_unit_no: int) -> bytes:
        with self._lock:
            if self._closed:
                raise RuntimeError("XtsEngine has already been closed and wiped")
            buf = data
            for stage in reversed(self._stages):
                buf = stage.process(buf, start_data_unit_no, encrypt=False)
            return buf

    def close(self) -> None:
        with self._lock:
            if not self._closed:
                self._closed = True
                for stage in self._stages:
                    stage.close()
                self._stages.clear()
                wipe_bytearray(self._primary)
                wipe_bytearray(self._secondary)

    def __enter__(self) -> XtsEngine:
        return self

    def __exit__(self, exc_type, exc_val, exc_tb) -> None:
        self.close()

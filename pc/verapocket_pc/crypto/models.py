from __future__ import annotations

import ctypes
from enum import Enum
from typing import Tuple


def wipe_bytearray(buf: bytearray | None) -> None:
    """Zeroes the underlying C buffer of a bytearray in-place."""
    if buf is None:
        return
    n = len(buf)
    if n == 0:
        return
    try:
        raw = (ctypes.c_char * n).from_buffer(buf)
        try:
            ctypes.memset(ctypes.addressof(raw), 0, n)
        finally:
            del raw
    except Exception:
        for i in range(n):
            buf[i] = 0


class PrimitiveBlockCipher(Enum):
    AES = "AES"
    SERPENT = "Serpent"
    TWOFISH = "Twofish"


class VeraCryptCipher(Enum):
    """All 8 official VeraCrypt XTS encryption algorithms (single & cascade)."""

    AES_256 = ("AES-256", (PrimitiveBlockCipher.AES,))
    SERPENT_256 = ("Serpent-256", (PrimitiveBlockCipher.SERPENT,))
    TWOFISH_256 = ("Twofish-256", (PrimitiveBlockCipher.TWOFISH,))
    AES_TWOFISH = ("AES(Twofish)", (PrimitiveBlockCipher.TWOFISH, PrimitiveBlockCipher.AES))
    AES_TWOFISH_SERPENT = (
        "AES(Twofish(Serpent))",
        (PrimitiveBlockCipher.SERPENT, PrimitiveBlockCipher.TWOFISH, PrimitiveBlockCipher.AES),
    )
    SERPENT_AES = ("Serpent(AES)", (PrimitiveBlockCipher.AES, PrimitiveBlockCipher.SERPENT))
    SERPENT_TWOFISH_AES = (
        "Serpent(Twofish(AES))",
        (PrimitiveBlockCipher.AES, PrimitiveBlockCipher.TWOFISH, PrimitiveBlockCipher.SERPENT),
    )
    TWOFISH_SERPENT = ("Twofish(Serpent)", (PrimitiveBlockCipher.SERPENT, PrimitiveBlockCipher.TWOFISH))

    def __init__(self, display_name: str, encryption_chain: Tuple[PrimitiveBlockCipher, ...]):
        self.display_name = display_name
        self.encryption_chain = encryption_chain

    @property
    def primary_key_total_bytes(self) -> int:
        return len(self.encryption_chain) * 32

    @property
    def xts_total_key_bytes(self) -> int:
        return self.primary_key_total_bytes * 2

    @classmethod
    def single_ciphers(cls) -> list[VeraCryptCipher]:
        return [cls.AES_256, cls.SERPENT_256, cls.TWOFISH_256]


class VeraCryptHash(Enum):
    SHA_512 = ("SHA-512", False)
    SHA_256 = ("SHA-256", False)
    BLAKE2S_256 = ("BLAKE2s-256", False)
    WHIRLPOOL = ("Whirlpool", False)
    ARGON2ID = ("Argon2id", True)

    def __init__(self, display_name: str, is_argon2: bool):
        self.display_name = display_name
        self.is_argon2 = is_argon2

    def iteration_count(self, pim: int) -> int:
        """Exact iteration count for non-system VeraCrypt file containers (Pkcs5.c)."""
        if self.is_argon2:
            eff_pim = 12 if pim <= 0 else pim
            if eff_pim <= 31:
                return 3 + ((eff_pim - 1) // 3)
            return 13 + (eff_pim - 31)
        if pim <= 0:
            return 500_000
        computed = 15_000 + (pim * 1_000)
        if computed <= 0:
            raise ValueError(f"Invalid PIM value: {pim}")
        return computed

    def argon2_memory_kib(self, pim: int) -> int:
        eff_pim = 12 if pim <= 0 else pim
        mib = min(64 + (eff_pim - 1) * 32, 1024)
        return mib * 1024

    @classmethod
    def pbkdf2_hashes(cls) -> list[VeraCryptHash]:
        return [cls.SHA_512, cls.SHA_256, cls.BLAKE2S_256, cls.WHIRLPOOL]

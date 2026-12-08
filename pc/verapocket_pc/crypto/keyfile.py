from __future__ import annotations

from pathlib import Path
from typing import Iterable, Sequence

from .crc32 import RollingPoolCrc32
from .models import wipe_bytearray

LEGACY_POOL_SIZE = 64
EXTENDED_POOL_SIZE = 128
MAX_KEYFILE_READ_BYTES = 1024 * 1024  # 1 MiB per VeraCrypt spec


def apply_keyfiles(
    password_bytes: bytes,
    keyfile_paths_or_bytes: Sequence[str | Path | bytes] = (),
) -> bytes:
    """
    Implements VeraCrypt Keyfile Pool mixing (src/Volume/Keyfile.cpp).
    Order of keyfiles does not matter because bytewise modular addition commutes.
    """
    if not keyfile_paths_or_bytes:
        return bytes(password_bytes)

    pool_size = LEGACY_POOL_SIZE if len(password_bytes) <= LEGACY_POOL_SIZE else EXTENDED_POOL_SIZE
    pool = bytearray(pool_size)
    try:
        copy_len = min(len(password_bytes), pool_size)
        pool[:copy_len] = password_bytes[:copy_len]

        for kf in keyfile_paths_or_bytes:
            if isinstance(kf, (bytes, bytearray)):
                raw = bytes(kf[:MAX_KEYFILE_READ_BYTES])
            else:
                with open(kf, "rb") as f:
                    raw = f.read(MAX_KEYFILE_READ_BYTES)
            if not raw:
                raise ValueError("Keyfile cannot be empty (0 bytes)")

            rolling = RollingPoolCrc32()
            pool_pos = 0
            for b in raw:
                crc = rolling.process(b)
                pool[pool_pos] = (pool[pool_pos] + ((crc >> 24) & 0xFF)) & 0xFF
                pool_pos += 1
                pool[pool_pos] = (pool[pool_pos] + ((crc >> 16) & 0xFF)) & 0xFF
                pool_pos += 1
                pool[pool_pos] = (pool[pool_pos] + ((crc >> 8) & 0xFF)) & 0xFF
                pool_pos += 1
                pool[pool_pos] = (pool[pool_pos] + (crc & 0xFF)) & 0xFF
                pool_pos += 1
                if pool_pos >= pool_size:
                    pool_pos = 0

        return bytes(pool)
    finally:
        wipe_bytearray(pool)

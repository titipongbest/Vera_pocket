from __future__ import annotations

import hashlib
import hmac
import struct
import threading

from argon2.low_level import Type as Argon2Type, hash_secret_raw

from .models import VeraCryptHash

SALT_SIZE_BYTES = 64
MAX_DERIVED_KEY_BYTES = 192  # Up to 3-cipher XTS cascade (6 * 32 bytes)


class KdfCancelledError(Exception):
    pass


# --- Pure-Python ISO/IEC 10118-3 Whirlpool (512-bit) fallback when OpenSSL omits legacy Whirlpool ---
_WP_SBOX = bytes([
    0x18, 0x23, 0xC6, 0xE8, 0x87, 0xB8, 0x01, 0x4F, 0x36, 0xA6, 0xD2, 0xF5, 0x79, 0x6F, 0x91, 0x52,
    0x60, 0xBC, 0x9B, 0x8E, 0xA3, 0x0C, 0x7B, 0x35, 0x1D, 0xE0, 0xD7, 0xC2, 0x2E, 0x4B, 0xFE, 0x57,
    0x15, 0x77, 0x37, 0xE5, 0x9F, 0xF0, 0x4A, 0xDA, 0x58, 0xC9, 0x29, 0x0A, 0xB1, 0xA0, 0x6B, 0x85,
    0xBD, 0x5D, 0x10, 0xF4, 0xCB, 0x3E, 0x05, 0x67, 0xE4, 0x27, 0x41, 0x8B, 0xA7, 0x7D, 0x95, 0xD8,
    0xFB, 0xEE, 0x7C, 0x66, 0xDD, 0x17, 0x47, 0x9E, 0xCA, 0x2D, 0xBF, 0x07, 0xAD, 0x5A, 0x83, 0x33,
    0x63, 0x02, 0xAA, 0x71, 0xC8, 0x19, 0x49, 0xD9, 0xF2, 0xE3, 0x5B, 0x88, 0x9A, 0x26, 0x32, 0xB0,
    0xE9, 0x0F, 0xD5, 0x80, 0xBE, 0xCD, 0x34, 0x48, 0xFF, 0x7A, 0x90, 0x5F, 0x20, 0x68, 0x1A, 0xAE,
    0xB4, 0x54, 0x93, 0x22, 0x64, 0xF1, 0x73, 0x12, 0x40, 0x08, 0xC3, 0xEC, 0xDB, 0xA1, 0x8D, 0x3D,
    0x97, 0x00, 0xCF, 0x2B, 0x76, 0x82, 0xD6, 0x1B, 0xB5, 0xAF, 0x6A, 0x50, 0x45, 0xF3, 0x30, 0xEF,
    0x3F, 0x55, 0xA2, 0xEA, 0x65, 0xBA, 0x2F, 0xC0, 0xDE, 0x1C, 0xFD, 0x4D, 0x92, 0x75, 0x06, 0x8A,
    0xB2, 0xE6, 0x0E, 0x1F, 0x62, 0xD4, 0xA8, 0x96, 0xF9, 0xC5, 0x25, 0x59, 0x84, 0x72, 0x39, 0x4C,
    0x5E, 0x78, 0x38, 0x8C, 0xD1, 0xA5, 0xE2, 0x61, 0xB3, 0x21, 0x9C, 0x1E, 0x43, 0xC7, 0xFC, 0x04,
    0x51, 0x99, 0x6D, 0x0D, 0xFA, 0xDF, 0x7E, 0x24, 0x3B, 0xAB, 0xCE, 0x11, 0x8F, 0x4E, 0xB7, 0xEB,
    0x3C, 0x81, 0x94, 0xF7, 0xB9, 0x13, 0x2C, 0xD3, 0xE7, 0x6E, 0xC4, 0x03, 0x56, 0x44, 0x7F, 0xA9,
    0x2A, 0xBB, 0xC1, 0x53, 0xDC, 0x0B, 0x9D, 0x6C, 0x31, 0x74, 0xF6, 0x46, 0xAC, 0x89, 0x14, 0xE1,
    0x16, 0x3A, 0x69, 0x09, 0x70, 0xB6, 0xD0, 0xED, 0xCC, 0x42, 0x98, 0xA4, 0x28, 0x5C, 0xF8, 0x86,
])


def _wp_mul(a: int, b: int) -> int:
    res = 0
    for _ in range(8):
        if b & 1:
            res ^= a
        hi = a & 0x80
        a = (a << 1) & 0xFF
        if hi:
            a ^= 0x1D
        b >>= 1
    return res


def _init_whirlpool_tables() -> tuple[list[list[int]], list[int]]:
    c_row = (1, 1, 4, 1, 8, 5, 2, 9)
    c_tables = [[0] * 256 for _ in range(8)]
    for x in range(256):
        v = _WP_SBOX[x]
        row_vals = [_wp_mul(v, m) for m in c_row]
        for t in range(8):
            w = 0
            for j in range(8):
                w = (w << 8) | row_vals[(j - t) & 7]
            c_tables[t][x] = w
    rc = [0] * 11
    for r in range(1, 11):
        w = 0
        for j in range(8):
            w = (w << 8) | _WP_SBOX[8 * (r - 1) + j]
        rc[r] = w
    return c_tables, rc


_WP_C, _WP_RC = _init_whirlpool_tables()


class _PureWhirlpool:
    digest_size = 64
    block_size = 64

    def __init__(self, data: bytes = b"") -> None:
        self._buf = bytearray()
        self._total_bits = 0
        self._hash = [0] * 8
        if data:
            self.update(data)

    def copy(self) -> _PureWhirlpool:
        cp = _PureWhirlpool()
        cp._buf = bytearray(self._buf)
        cp._total_bits = self._total_bits
        cp._hash = list(self._hash)
        return cp

    def update(self, data: bytes | bytearray | memoryview) -> None:
        b = bytes(data)
        self._total_bits += len(b) * 8
        self._buf.extend(b)
        while len(self._buf) >= 64:
            self._compress(bytes(self._buf[:64]))
            del self._buf[:64]

    def _compress(self, block64: bytes) -> None:
        c0, c1, c2, c3, c4, c5, c6, c7 = _WP_C
        block = list(struct.unpack(">8Q", block64))
        k = list(self._hash)
        state = [block[i] ^ k[i] for i in range(8)]
        for r in range(1, 11):
            nk = [
                c0[(k[(i - 0) & 7] >> 56) & 0xFF]
                ^ c1[(k[(i - 1) & 7] >> 48) & 0xFF]
                ^ c2[(k[(i - 2) & 7] >> 40) & 0xFF]
                ^ c3[(k[(i - 3) & 7] >> 32) & 0xFF]
                ^ c4[(k[(i - 4) & 7] >> 24) & 0xFF]
                ^ c5[(k[(i - 5) & 7] >> 16) & 0xFF]
                ^ c6[(k[(i - 6) & 7] >> 8) & 0xFF]
                ^ c7[k[(i - 7) & 7] & 0xFF]
                for i in range(8)
            ]
            nk[0] ^= _WP_RC[r]
            k = nk
            state = [
                c0[(state[(i - 0) & 7] >> 56) & 0xFF]
                ^ c1[(state[(i - 1) & 7] >> 48) & 0xFF]
                ^ c2[(state[(i - 2) & 7] >> 40) & 0xFF]
                ^ c3[(state[(i - 3) & 7] >> 32) & 0xFF]
                ^ c4[(state[(i - 4) & 7] >> 24) & 0xFF]
                ^ c5[(state[(i - 5) & 7] >> 16) & 0xFF]
                ^ c6[(state[(i - 6) & 7] >> 8) & 0xFF]
                ^ c7[state[(i - 7) & 7] & 0xFF]
                ^ k[i]
                for i in range(8)
            ]
        for i in range(8):
            self._hash[i] ^= state[i] ^ block[i]

    def digest(self) -> bytes:
        cp = self.copy()
        cp._buf.append(0x80)
        if len(cp._buf) > 32:
            cp._buf.extend(b"\x00" * (64 - len(cp._buf)))
            cp._compress(bytes(cp._buf))
            cp._buf.clear()
        cp._buf.extend(b"\x00" * (32 - len(cp._buf)))
        cp._buf.extend(cp._total_bits.to_bytes(32, "big"))
        cp._compress(bytes(cp._buf))
        return struct.pack(">8Q", *cp._hash)


def _has_native_whirlpool() -> bool:
    try:
        hashlib.new("whirlpool")
        return True
    except ValueError:
        return False


_NATIVE_WHIRLPOOL = _has_native_whirlpool()


def _pbkdf2_custom(
    digest_factory,
    password_bytes: bytes,
    salt: bytes,
    iterations: int,
    dk_len: int,
    abort_event: threading.Event | None = None,
) -> bytes:
    """RFC 2898 PBKDF2-HMAC with cooperative abort support (used for BLAKE2s-256 & Whirlpool)."""
    outer_base = hmac.new(password_bytes, digestmod=digest_factory)
    h_len = outer_base.digest_size
    block_count = (dk_len + h_len - 1) // h_len
    out = bytearray()

    for block_idx in range(1, block_count + 1):
        if abort_event is not None and abort_event.is_set():
            raise KdfCancelledError("Key derivation cancelled")
        m = outer_base.copy()
        m.update(salt)
        m.update(struct.pack(">I", block_idx))
        u = m.digest()
        t_int = int.from_bytes(u, "big")
        for it in range(1, iterations):
            if (it & 0x3FF) == 0 and abort_event is not None and abort_event.is_set():
                raise KdfCancelledError("Key derivation cancelled")
            m2 = outer_base.copy()
            m2.update(u)
            u = m2.digest()
            t_int ^= int.from_bytes(u, "big")
        out.extend(t_int.to_bytes(h_len, "big"))
    return bytes(out[:dk_len])


def derive_header_keys(
    password_bytes: bytes,
    salt: bytes,
    hash_alg: VeraCryptHash,
    pim: int = 0,
    output_bytes: int = MAX_DERIVED_KEY_BYTES,
    override_iterations: int | None = None,
    abort_event: threading.Event | None = None,
) -> bytes:
    if len(salt) != SALT_SIZE_BYTES:
        raise ValueError("VeraCrypt salt must be 64 bytes")
    if abort_event is not None and abort_event.is_set():
        raise KdfCancelledError("Key derivation cancelled")

    if hash_alg.is_argon2:
        argon_out = min(output_bytes, 64)
        iterations = override_iterations if override_iterations is not None else hash_alg.iteration_count(pim)
        mem_kib = (8 * 1024) if override_iterations is not None else hash_alg.argon2_memory_kib(pim)
        res = hash_secret_raw(
            secret=password_bytes,
            salt=salt,
            time_cost=iterations,
            memory_cost=mem_kib,
            parallelism=1,
            hash_len=argon_out,
            type=Argon2Type.ID,
            version=19,
        )
        if abort_event is not None and abort_event.is_set():
            raise KdfCancelledError("Key derivation cancelled")
        return res

    iterations = override_iterations if override_iterations is not None else hash_alg.iteration_count(pim)
    if iterations <= 0:
        raise ValueError("PBKDF2 iterations must be positive")

    if hash_alg == VeraCryptHash.SHA_512:
        return hashlib.pbkdf2_hmac("sha512", password_bytes, salt, iterations, dklen=output_bytes)
    if hash_alg == VeraCryptHash.SHA_256:
        return hashlib.pbkdf2_hmac("sha256", password_bytes, salt, iterations, dklen=output_bytes)
    if hash_alg == VeraCryptHash.BLAKE2S_256:
        try:
            return hashlib.pbkdf2_hmac("blake2s", password_bytes, salt, iterations, dklen=output_bytes)
        except ValueError:
            return _pbkdf2_custom(hashlib.blake2s, password_bytes, salt, iterations, output_bytes, abort_event)
    if hash_alg == VeraCryptHash.WHIRLPOOL:
        if _NATIVE_WHIRLPOOL:
            return hashlib.pbkdf2_hmac("whirlpool", password_bytes, salt, iterations, dklen=output_bytes)
        return _pbkdf2_custom(_PureWhirlpool, password_bytes, salt, iterations, output_bytes, abort_event)
    raise ValueError(f"Unsupported hash algorithm: {hash_alg}")

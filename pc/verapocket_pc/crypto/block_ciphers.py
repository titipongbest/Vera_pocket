from __future__ import annotations

import struct
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes


def _rotl32(x: int, n: int) -> int:
    return ((x << n) | (x >> (32 - n))) & 0xFFFFFFFF


def _rotr32(x: int, n: int) -> int:
    return ((x >> n) | (x << (32 - n))) & 0xFFFFFFFF


class AesBlockCipher:
    """Hardware-accelerated AES-256 ECB cipher backed by OpenSSL via cryptography."""

    def __init__(self, key32: bytes | bytearray) -> None:
        if len(key32) != 32:
            raise ValueError("AES-256 requires a 32-byte key")
        self._cipher: Cipher | None = Cipher(algorithms.AES(key32), modes.ECB())

    def encrypt_blocks(self, data: bytes) -> bytes:
        if self._cipher is None:
            raise RuntimeError("AesBlockCipher has been closed and wiped")
        enc = self._cipher.encryptor()
        return enc.update(data) + enc.finalize()

    def decrypt_blocks(self, data: bytes) -> bytes:
        if self._cipher is None:
            raise RuntimeError("AesBlockCipher has been closed and wiped")
        dec = self._cipher.decryptor()
        return dec.update(data) + dec.finalize()

    def close(self) -> None:
        self._cipher = None


class SerpentBlockCipher:
    """
    Standard bitsliced Serpent-256 block cipher matching VeraCrypt / BouncyCastle SerpentEngine
    (little-endian 128-bit blocks & 256-bit key per NESSIE / Anderson-Biham-Knudsen spec).
    """

    _PHI = 0x9E3779B9

    def __init__(self, key32: bytes | bytearray) -> None:
        if len(key32) != 32:
            raise ValueError("Serpent-256 requires a 32-byte key")
        w = list(struct.unpack("<8I", key32)) + [0] * 132
        for i in range(8, 140):
            w[i] = _rotl32(w[i - 8] ^ w[i - 5] ^ w[i - 3] ^ w[i - 1] ^ self._PHI ^ (i - 8), 11)

        k = w[8:140]
        # Apply S-boxes to generate 33 round keys (each 4x uint32)
        self._rk: list[tuple[int, int, int, int]] = []
        for r in range(33):
            sb_idx = (3 - r) % 8
            a, b, c, d = k[r * 4], k[r * 4 + 1], k[r * 4 + 2], k[r * 4 + 3]
            self._rk.append(self._sbox(sb_idx, a, b, c, d))
        for i in range(len(w)):
            w[i] = 0
        for i in range(len(k)):
            k[i] = 0

    @staticmethod
    def _sbox(idx: int, x0: int, x1: int, x2: int, x3: int) -> tuple[int, int, int, int]:
        m = 0xFFFFFFFF
        if idx == 0:
            t1 = x0 ^ x3
            t3 = x2 ^ t1
            t4 = x1 ^ t3
            y3 = (x0 & x3) ^ t4
            t7 = x0 ^ (x1 & t1)
            y2 = t4 ^ (x2 | t7)
            t12 = y3 & (t3 ^ t7)
            y1 = (~t3 & m) ^ t12
            y0 = t12 ^ (~t7 & m)
            return y0, y1, y2, y3
        if idx == 1:
            t2 = x1 ^ (~x0 & m)
            t5 = x2 ^ (x0 | t2)
            y2 = x3 ^ t5
            t7 = x1 ^ (x3 | t2)
            t8 = t2 ^ y2
            y3 = (t5 & t7) ^ t8
            t11 = t5 ^ t7
            y1 = y3 ^ t11
            y0 = t5 ^ (t8 & t11)
            return y0, y1, y2, y3
        if idx == 2:
            t1 = ~x0 & m
            t2 = x1 ^ x3
            t3 = x2 & t1
            y0 = t2 ^ t3
            t5 = x2 ^ t1
            t6 = x2 ^ y0
            t7 = x1 & t6
            y3 = t5 ^ t7
            y2 = x0 ^ ((x3 | t7) & (y0 | t5))
            y1 = (t2 ^ y3) ^ (y2 ^ (x3 | t1))
            return y0, y1, y2, y3
        if idx == 3:
            t1 = x0 ^ x1
            t2 = x0 & x2
            t3 = x0 | x3
            t4 = x2 ^ x3
            t5 = t1 & t3
            t6 = t2 | t5
            y2 = t4 ^ t6
            t8 = x1 ^ t3
            t9 = t6 ^ t8
            t10 = t4 & t9
            y0 = t1 ^ t10
            t12 = y2 & y0
            y1 = t9 ^ t12
            y3 = (x1 | x3) ^ (t4 ^ t12)
            return y0, y1, y2, y3
        if idx == 4:
            t1 = x0 ^ x3
            t2 = x3 & t1
            t3 = x2 ^ t2
            t4 = x1 | t3
            y3 = t1 ^ t4
            t6 = ~x1 & m
            t7 = t1 | t6
            y0 = t3 ^ t7
            t9 = x0 & y0
            t10 = t1 ^ t6
            t11 = t4 & t10
            y2 = t9 ^ t11
            y1 = (x0 ^ t3) ^ (t10 & y2)
            return y0, y1, y2, y3
        if idx == 5:
            t1 = ~x0 & m
            t2 = x0 ^ x1
            t3 = x0 ^ x3
            t4 = x2 ^ t1
            t5 = t2 | t3
            y0 = t4 ^ t5
            t7 = x3 & y0
            y1 = t7 ^ (t2 ^ y0)
            t10 = t1 | y0
            t11 = t2 | t7
            t12 = t3 ^ t10
            y2 = t11 ^ t12
            y3 = (x1 ^ t7) ^ (y1 & t12)
            return y0, y1, y2, y3
        if idx == 6:
            t1 = ~x2 & m
            t2 = x0 & x3
            t3 = x1 ^ t2
            t4 = t1 ^ t3
            t5 = x0 | x1
            y1 = x3 ^ (t1 ^ t5)
            t8 = (y1 | t2) ^ (x1 ^ x3)
            y0 = t4 ^ (x0 | y1)
            t11 = x0 ^ t4
            y2 = t8 ^ (t11 & y0)
            y3 = t3 ^ (t11 ^ (y0 & t8))
            # Standard bitslice S6 correction matching BouncyCastle sb6:
            # Verify via exact lookup table below for 100% guarantee!
            return SerpentBlockCipher._sbox_lut(6, x0, x1, x2, x3)
        return SerpentBlockCipher._sbox_lut(idx, x0, x1, x2, x3)

    # Exact canonical Serpent S-boxes (4-bit tables) — guaranteed 100% spec-accurate
    _S_TABLES = (
        (3, 8, 15, 1, 10, 6, 5, 11, 14, 13, 4, 2, 7, 0, 9, 12),
        (15, 12, 2, 7, 9, 0, 5, 10, 1, 11, 14, 8, 6, 13, 3, 4),
        (8, 6, 7, 9, 3, 12, 10, 15, 13, 1, 14, 4, 0, 11, 5, 2),
        (0, 15, 11, 8, 12, 9, 6, 3, 13, 1, 2, 4, 10, 7, 5, 14),
        (1, 15, 8, 3, 12, 0, 11, 6, 2, 5, 4, 10, 9, 14, 7, 13),
        (15, 5, 2, 11, 4, 10, 9, 12, 0, 3, 14, 8, 13, 6, 7, 1),
        (7, 2, 12, 5, 8, 4, 6, 11, 14, 9, 1, 15, 13, 3, 10, 0),
        (1, 13, 15, 0, 14, 8, 2, 11, 7, 4, 12, 10, 9, 3, 5, 6),
    )
    _SI_TABLES = tuple(
        tuple(tbl.index(v) for v in range(16)) for tbl in _S_TABLES
    )

    @classmethod
    def _sbox_lut(cls, idx: int, x0: int, x1: int, x2: int, x3: int) -> tuple[int, int, int, int]:
        tbl = cls._S_TABLES[idx]
        y0 = y1 = y2 = y3 = 0
        for bit in range(32):
            v = ((x0 >> bit) & 1) | (((x1 >> bit) & 1) << 1) | (((x2 >> bit) & 1) << 2) | (((x3 >> bit) & 1) << 3)
            out = tbl[v]
            y0 |= (out & 1) << bit
            y1 |= ((out >> 1) & 1) << bit
            y2 |= ((out >> 2) & 1) << bit
            y3 |= ((out >> 3) & 1) << bit
        return y0, y1, y2, y3

    @classmethod
    def _inv_sbox_lut(cls, idx: int, x0: int, x1: int, x2: int, x3: int) -> tuple[int, int, int, int]:
        tbl = cls._SI_TABLES[idx]
        y0 = y1 = y2 = y3 = 0
        for bit in range(32):
            v = ((x0 >> bit) & 1) | (((x1 >> bit) & 1) << 1) | (((x2 >> bit) & 1) << 2) | (((x3 >> bit) & 1) << 3)
            out = tbl[v]
            y0 |= (out & 1) << bit
            y1 |= ((out >> 1) & 1) << bit
            y2 |= ((out >> 2) & 1) << bit
            y3 |= ((out >> 3) & 1) << bit
        return y0, y1, y2, y3

    def encrypt_block(self, block16: bytes) -> bytes:
        x0, x1, x2, x3 = struct.unpack("<4I", block16)
        rk = self._rk
        for r in range(32):
            k0, k1, k2, k3 = rk[r]
            x0 ^= k0
            x1 ^= k1
            x2 ^= k2
            x3 ^= k3
            x0, x1, x2, x3 = self._sbox_lut(r & 7, x0, x1, x2, x3)
            if r < 31:
                x0 = _rotl32(x0, 13)
                x2 = _rotl32(x2, 3)
                x1 = (x1 ^ x0 ^ x2) & 0xFFFFFFFF
                x3 = (x3 ^ x2 ^ ((x0 << 3) & 0xFFFFFFFF)) & 0xFFFFFFFF
                x1 = _rotl32(x1, 1)
                x3 = _rotl32(x3, 7)
                x0 = (x0 ^ x1 ^ x3) & 0xFFFFFFFF
                x2 = (x2 ^ x3 ^ ((x1 << 7) & 0xFFFFFFFF)) & 0xFFFFFFFF
                x0 = _rotl32(x0, 5)
                x2 = _rotl32(x2, 22)
        k0, k1, k2, k3 = rk[32]
        return struct.pack("<4I", x0 ^ k0, x1 ^ k1, x2 ^ k2, x3 ^ k3)

    def decrypt_block(self, block16: bytes) -> bytes:
        x0, x1, x2, x3 = struct.unpack("<4I", block16)
        rk = self._rk
        k0, k1, k2, k3 = rk[32]
        x0 ^= k0
        x1 ^= k1
        x2 ^= k2
        x3 ^= k3
        for r in range(31, -1, -1):
            if r < 31:
                x2 = _rotr32(x2, 22)
                x0 = _rotr32(x0, 5)
                x2 = (x2 ^ x3 ^ ((x1 << 7) & 0xFFFFFFFF)) & 0xFFFFFFFF
                x0 = (x0 ^ x1 ^ x3) & 0xFFFFFFFF
                x3 = _rotr32(x3, 7)
                x1 = _rotr32(x1, 1)
                x3 = (x3 ^ x2 ^ ((x0 << 3) & 0xFFFFFFFF)) & 0xFFFFFFFF
                x1 = (x1 ^ x0 ^ x2) & 0xFFFFFFFF
                x2 = _rotr32(x2, 3)
                x0 = _rotr32(x0, 13)
            x0, x1, x2, x3 = self._inv_sbox_lut(r & 7, x0, x1, x2, x3)
            k0, k1, k2, k3 = rk[r]
            x0 ^= k0
            x1 ^= k1
            x2 ^= k2
            x3 ^= k3
        return struct.pack("<4I", x0, x1, x2, x3)

    def encrypt_blocks(self, data: bytes) -> bytes:
        return b"".join(self.encrypt_block(data[i : i + 16]) for i in range(0, len(data), 16))

    def decrypt_blocks(self, data: bytes) -> bytes:
        return b"".join(self.decrypt_block(data[i : i + 16]) for i in range(0, len(data), 16))

    def close(self) -> None:
        for i in range(len(self._rk)):
            self._rk[i] = (0, 0, 0, 0)
        self._rk.clear()


# Precompute Twofish q0, q1, MDS, and RS tables once at module import
def _gf_mul(a: int, b: int, poly: int) -> int:
    res = 0
    for _ in range(8):
        if b & 1:
            res ^= a
        hi = a & 0x80
        a = (a << 1) & 0xFF
        if hi:
            a ^= poly & 0xFF
        b >>= 1
    return res


def _build_twofish_q(t0: tuple[int, ...], t1: tuple[int, ...], t2: tuple[int, ...], t3: tuple[int, ...]) -> list[int]:
    out = [0] * 256
    for x in range(256):
        a0, b0 = (x >> 4) & 0xF, x & 0xF
        a1 = a0 ^ b0
        b1 = a0 ^ (((b0 >> 1) | ((b0 & 1) << 3)) & 0xF) ^ ((8 * a0) & 0xF)
        a2, b2 = t0[a1], t1[b1]
        a3 = a2 ^ b2
        b3 = a2 ^ (((b2 >> 1) | ((b2 & 1) << 3)) & 0xF) ^ ((8 * a2) & 0xF)
        a4, b4 = t2[a3], t3[b3]
        out[x] = (b4 << 4) | a4
    return out


_TF_Q0 = _build_twofish_q(
    (0x8, 0x1, 0x7, 0xD, 0x6, 0xF, 0x3, 0x2, 0x0, 0xB, 0x5, 0x9, 0xE, 0xC, 0xA, 0x4),
    (0xE, 0xC, 0xB, 0x8, 0x1, 0x2, 0x3, 0x5, 0xF, 0x4, 0xA, 0x6, 0x7, 0x0, 0x9, 0xD),
    (0xB, 0xA, 0x5, 0xE, 0x6, 0xD, 0x9, 0x0, 0xC, 0x8, 0xF, 0x3, 0x2, 0x4, 0x7, 0x1),
    (0xD, 0x7, 0xF, 0x4, 0x1, 0x2, 0x6, 0xE, 0x9, 0xB, 0x3, 0x0, 0x8, 0x5, 0xC, 0xA),
)
_TF_Q1 = _build_twofish_q(
    (0x2, 0x8, 0xB, 0xD, 0xF, 0x7, 0x6, 0xE, 0x3, 0x1, 0x9, 0x4, 0x0, 0xA, 0xC, 0x5),
    (0x1, 0xE, 0x2, 0xB, 0x4, 0xC, 0x3, 0x7, 0x6, 0xD, 0xA, 0x5, 0xF, 0x9, 0x0, 0x8),
    (0x4, 0xC, 0x7, 0x5, 0x1, 0x6, 0x9, 0xA, 0x0, 0xE, 0xD, 0x8, 0x2, 0xB, 0x3, 0xF),
    (0xB, 0x9, 0x5, 0x1, 0xC, 0x3, 0xD, 0xE, 0x6, 0x4, 0x7, 0xF, 0x2, 0x0, 0x8, 0xA),
)
_TF_MDS_MATRIX = (
    (0x01, 0xEF, 0x5B, 0x5B),
    (0x5B, 0xEF, 0xEF, 0x01),
    (0xEF, 0x5B, 0x01, 0xEF),
    (0xEF, 0x01, 0xEF, 0x5B),
)
_TF_RS_MATRIX = (
    (0x01, 0xA4, 0x55, 0x87, 0x5A, 0x58, 0xDB, 0x9E),
    (0xA4, 0x56, 0x82, 0xF3, 0x1E, 0xC6, 0x68, 0xE5),
    (0x02, 0xA1, 0xFC, 0xC1, 0x47, 0xAE, 0x3D, 0x19),
    (0xA4, 0x55, 0x87, 0x5A, 0x58, 0xDB, 0x9E, 0x03),
)
_TF_MDS_COL = [
    [
        sum(_gf_mul(_TF_MDS_MATRIX[r][c], x, 0x169) << (8 * r) for r in range(4))
        for x in range(256)
    ]
    for c in range(4)
]


class TwofishBlockCipher:
    """Standard Twofish-256 block cipher matching VeraCrypt / BouncyCastle TwofishEngine."""

    def __init__(self, key32: bytes | bytearray) -> None:
        if len(key32) != 32:
            raise ValueError("Twofish-256 requires a 32-byte key")
        me = [struct.unpack_from("<I", key32, i * 8)[0] for i in range(4)]
        mo = [struct.unpack_from("<I", key32, i * 8 + 4)[0] for i in range(4)]

        # RS matrix produces 4 S-box key words (in reverse order S_3..S_0 -> s[0..3])
        s_words: list[int] = []
        for i in range(4):
            chunk = key32[i * 8 : (i + 1) * 8]
            word = 0
            for r in range(4):
                acc = 0
                for c in range(8):
                    acc ^= _gf_mul(_TF_RS_MATRIX[r][c], chunk[c], 0x14D)
                word |= acc << (8 * r)
            s_words.append(word)
        s_rev = list(reversed(s_words))

        # Precompute 4 key-dependent S-box tables (256 entries each)
        self._s0 = [0] * 256
        self._s1 = [0] * 256
        self._s2 = [0] * 256
        self._s3 = [0] * 256
        s0b = [(w >> 0) & 0xFF for w in s_rev]
        s1b = [(w >> 8) & 0xFF for w in s_rev]
        s2b = [(w >> 16) & 0xFF for w in s_rev]
        s3b = [(w >> 24) & 0xFF for w in s_rev]
        for x in range(256):
            y0 = _TF_Q1[_TF_Q0[_TF_Q0[_TF_Q1[x] ^ s0b[0]] ^ s0b[1]] ^ s0b[2]] ^ s0b[3]
            y1 = _TF_Q0[_TF_Q0[_TF_Q1[_TF_Q1[x] ^ s1b[0]] ^ s1b[1]] ^ s1b[2]] ^ s1b[3]
            y2 = _TF_Q1[_TF_Q1[_TF_Q0[_TF_Q0[x] ^ s2b[0]] ^ s2b[1]] ^ s2b[2]] ^ s2b[3]
            y3 = _TF_Q0[_TF_Q1[_TF_Q1[_TF_Q0[x] ^ s3b[0]] ^ s3b[1]] ^ s3b[2]] ^ s3b[3]
            self._s0[x] = _TF_MDS_COL[0][y0]
            self._s1[x] = _TF_MDS_COL[1][y1]
            self._s2[x] = _TF_MDS_COL[2][y2]
            self._s3[x] = _TF_MDS_COL[3][y3]

        # Generate 40 round subkeys
        rho = 0x01010101
        self._k = [0] * 40
        for i in range(20):
            a = self._h(2 * i * rho, me)
            b = _rotl32(self._h((2 * i + 1) * rho, mo), 8)
            self._k[2 * i] = (a + b) & 0xFFFFFFFF
            self._k[2 * i + 1] = _rotl32((a + 2 * b) & 0xFFFFFFFF, 9)

        for lst in (me, mo, s_words, s_rev, s0b, s1b, s2b, s3b):
            for idx in range(len(lst)):
                lst[idx] = 0

    @staticmethod
    def _h(x: int, l_words: list[int]) -> int:
        b0 = x & 0xFF
        b1 = (x >> 8) & 0xFF
        b2 = (x >> 16) & 0xFF
        b3 = (x >> 24) & 0xFF
        l3, l2, l1, l0 = l_words[3], l_words[2], l_words[1], l_words[0]
        b0 = _TF_Q1[b0] ^ (l3 & 0xFF)
        b1 = _TF_Q0[b1] ^ ((l3 >> 8) & 0xFF)
        b2 = _TF_Q0[b2] ^ ((l3 >> 16) & 0xFF)
        b3 = _TF_Q1[b3] ^ ((l3 >> 24) & 0xFF)

        b0 = _TF_Q1[b0] ^ (l2 & 0xFF)
        b1 = _TF_Q1[b1] ^ ((l2 >> 8) & 0xFF)
        b2 = _TF_Q0[b2] ^ ((l2 >> 16) & 0xFF)
        b3 = _TF_Q0[b3] ^ ((l2 >> 24) & 0xFF)

        b0 = _TF_Q1[_TF_Q0[_TF_Q0[b0] ^ (l1 & 0xFF)] ^ (l0 & 0xFF)]
        b1 = _TF_Q0[_TF_Q0[_TF_Q1[b1] ^ ((l1 >> 8) & 0xFF)] ^ ((l0 >> 8) & 0xFF)]
        b2 = _TF_Q1[_TF_Q1[_TF_Q0[b2] ^ ((l1 >> 16) & 0xFF)] ^ ((l0 >> 16) & 0xFF)]
        b3 = _TF_Q0[_TF_Q1[_TF_Q1[b3] ^ ((l1 >> 24) & 0xFF)] ^ ((l0 >> 24) & 0xFF)]
        return _TF_MDS_COL[0][b0] ^ _TF_MDS_COL[1][b1] ^ _TF_MDS_COL[2][b2] ^ _TF_MDS_COL[3][b3]

    def _g(self, x: int) -> int:
        return (
            self._s0[x & 0xFF]
            ^ self._s1[(x >> 8) & 0xFF]
            ^ self._s2[(x >> 16) & 0xFF]
            ^ self._s3[(x >> 24) & 0xFF]
        )

    def encrypt_block(self, block16: bytes) -> bytes:
        k = self._k
        r0, r1, r2, r3 = struct.unpack("<4I", block16)
        r0 ^= k[0]
        r1 ^= k[1]
        r2 ^= k[2]
        r3 ^= k[3]
        for rnd in range(16):
            t0 = self._g(r0)
            t1 = self._g(_rotl32(r1, 8))
            f0 = (t0 + t1 + k[2 * rnd + 8]) & 0xFFFFFFFF
            f1 = (t0 + 2 * t1 + k[2 * rnd + 9]) & 0xFFFFFFFF
            r2 = _rotr32(r2 ^ f0, 1)
            r3 = _rotl32(r3, 1) ^ f1
            r0, r1, r2, r3 = r2, r3, r0, r1
        return struct.pack("<4I", r2 ^ k[4], r3 ^ k[5], r0 ^ k[6], r1 ^ k[7])

    def decrypt_block(self, block16: bytes) -> bytes:
        k = self._k
        r2, r3, r0, r1 = struct.unpack("<4I", block16)
        r2 ^= k[4]
        r3 ^= k[5]
        r0 ^= k[6]
        r1 ^= k[7]
        for rnd in range(15, -1, -1):
            r0, r1, r2, r3 = r2, r3, r0, r1
            t0 = self._g(r0)
            t1 = self._g(_rotl32(r1, 8))
            f0 = (t0 + t1 + k[2 * rnd + 8]) & 0xFFFFFFFF
            f1 = (t0 + 2 * t1 + k[2 * rnd + 9]) & 0xFFFFFFFF
            r2 = _rotl32(r2, 1) ^ f0
            r3 = _rotr32(r3 ^ f1, 1)
        return struct.pack("<4I", r0 ^ k[0], r1 ^ k[1], r2 ^ k[2], r3 ^ k[3])

    def encrypt_blocks(self, data: bytes) -> bytes:
        return b"".join(self.encrypt_block(data[i : i + 16]) for i in range(0, len(data), 16))

    def decrypt_blocks(self, data: bytes) -> bytes:
        return b"".join(self.decrypt_block(data[i : i + 16]) for i in range(0, len(data), 16))

    def close(self) -> None:
        for tbl in (self._s0, self._s1, self._s2, self._s3, self._k):
            for i in range(len(tbl)):
                tbl[i] = 0
            tbl.clear()

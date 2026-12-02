from __future__ import annotations

import concurrent.futures
import hmac
import os
import struct
import threading
from dataclasses import dataclass

from .crc32 import compute_crc32
from .kdf import KdfCancelledError, derive_header_keys
from .models import VeraCryptCipher, VeraCryptHash, wipe_bytearray
from .xts import DATA_UNIT_SIZE, XtsEngine


@dataclass
class DecryptedHeaderInfo:
    cipher: VeraCryptCipher
    hash_alg: VeraCryptHash
    pim: int
    header_version: int
    required_program_version: int
    hidden_volume_size: int
    volume_data_size: int
    encrypted_area_start: int
    encrypted_area_length: int
    flags: int
    sector_size: int
    master_key_data: bytearray

    @property
    def is_hidden_volume(self) -> bool:
        return self.hidden_volume_size != 0

    def wipe_secrets(self) -> None:
        wipe_bytearray(self.master_key_data)


class VeraCryptHeader:
    HEADER_SLOT_SIZE = 65_536
    HEADER_EFFECTIVE_SIZE = 512
    SALT_OFFSET = 0
    SALT_SIZE = 64
    ENCRYPTED_DATA_OFFSET = 64
    ENCRYPTED_DATA_SIZE = 448

    OFFSET_MAGIC = 64
    OFFSET_HEADER_VERSION = 68
    OFFSET_REQUIRED_VERSION = 70
    OFFSET_KEY_AREA_CRC = 72
    OFFSET_HIDDEN_VOLUME_SIZE = 92
    OFFSET_VOLUME_SIZE = 100
    OFFSET_ENCRYPTED_AREA_START = 108
    OFFSET_ENCRYPTED_AREA_LENGTH = 116
    OFFSET_FLAGS = 124
    OFFSET_SECTOR_SIZE = 128
    OFFSET_HEADER_CRC = 252
    OFFSET_MASTER_KEYDATA = 256
    MASTER_KEYDATA_SIZE = 256

    MAGIC_VERA = 0x56455241
    CURRENT_HEADER_VERSION = 0x0005
    MIN_REQUIRED_PROGRAM_VERSION = 0x010B
    STANDARD_DATA_AREA_OFFSET = 131_072
    PRIMARY_HEADER_OFFSET = 0
    HIDDEN_HEADER_OFFSET = 65_536
    BACKUP_PRIMARY_OFFSET_FROM_END = 131_072
    BACKUP_HIDDEN_OFFSET_FROM_END = 65_536
    DEFAULT_SECTOR_SIZE = 512

    @classmethod
    def try_decrypt_header(
        cls,
        encrypted_header_512: bytes,
        effective_password_bytes: bytes,
        pim: int = 0,
        preferred_hash: VeraCryptHash | None = None,
        preferred_cipher: VeraCryptCipher | None = None,
        override_iterations: int | None = None,
        abort_event: threading.Event | None = None,
    ) -> DecryptedHeaderInfo | None:
        if len(encrypted_header_512) < cls.HEADER_EFFECTIVE_SIZE:
            raise ValueError("Header buffer must be at least 512 bytes")
        if abort_event is not None and abort_event.is_set():
            raise KdfCancelledError("Unlock cancelled")

        salt = encrypted_header_512[cls.SALT_OFFSET : cls.SALT_OFFSET + cls.SALT_SIZE]
        ciphers_to_try = [preferred_cipher] if preferred_cipher is not None else list(VeraCryptCipher)

        if preferred_hash is not None:
            return cls._test_single_hash(
                encrypted_header_512=encrypted_header_512,
                effective_password_bytes=effective_password_bytes,
                salt=salt,
                hash_alg=preferred_hash,
                pim=pim,
                ciphers_to_try=ciphers_to_try,
                override_iterations=override_iterations,
                abort_event=abort_event,
            )

        # Auto-detect mode: run fast native hashes (SHA-512, SHA-256, BLAKE2s-256) first in parallel,
        # and Whirlpool alongside — cancel remaining threads the instant a match is found!
        hashes_to_try = VeraCryptHash.pbkdf2_hashes()
        internal_abort = threading.Event()

        def worker(h: VeraCryptHash) -> DecryptedHeaderInfo | None:
            if internal_abort.is_set() or (abort_event is not None and abort_event.is_set()):
                return None
            return cls._test_single_hash(
                encrypted_header_512=encrypted_header_512,
                effective_password_bytes=effective_password_bytes,
                salt=salt,
                hash_alg=h,
                pim=pim,
                ciphers_to_try=ciphers_to_try,
                override_iterations=override_iterations,
                abort_event=internal_abort,
            )

        executor = concurrent.futures.ThreadPoolExecutor(max_workers=len(hashes_to_try))
        try:
            futures = {executor.submit(worker, h): h for h in hashes_to_try}
            pending = set(futures.keys())
            while pending:
                if abort_event is not None and abort_event.is_set():
                    internal_abort.set()
                    raise KdfCancelledError("Unlock cancelled")
                done, pending = concurrent.futures.wait(
                    pending, timeout=0.1, return_when=concurrent.futures.FIRST_COMPLETED
                )
                for fut in done:
                    try:
                        res = fut.result()
                    except KdfCancelledError:
                        res = None
                    except Exception:
                        res = None
                    if res is not None:
                        internal_abort.set()
                        return res
            return None
        finally:
            internal_abort.set()
            executor.shutdown(wait=False, cancel_futures=True)

    @classmethod
    def _test_single_hash(
        cls,
        encrypted_header_512: bytes,
        effective_password_bytes: bytes,
        salt: bytes,
        hash_alg: VeraCryptHash,
        pim: int,
        ciphers_to_try: list[VeraCryptCipher],
        override_iterations: int | None,
        abort_event: threading.Event | None,
    ) -> DecryptedHeaderInfo | None:
        if abort_event is not None and abort_event.is_set():
            return None
        max_key_bytes = 64 if hash_alg.is_argon2 else max(c.xts_total_key_bytes for c in ciphers_to_try)
        try:
            derived_key = derive_header_keys(
                password_bytes=effective_password_bytes,
                salt=salt,
                hash_alg=hash_alg,
                pim=pim,
                output_bytes=max_key_bytes,
                override_iterations=override_iterations,
                abort_event=abort_event,
            )
        except KdfCancelledError:
            return None

        enc_body = encrypted_header_512[cls.ENCRYPTED_DATA_OFFSET : cls.HEADER_EFFECTIVE_SIZE]
        for cipher in ciphers_to_try:
            if abort_event is not None and abort_event.is_set():
                return None
            if len(derived_key) < cipher.xts_total_key_bytes:
                continue
            with XtsEngine(cipher, derived_key) as xts:
                plain_body = xts.decrypt_bytes(enc_body, start_data_unit_no=0)
            candidate = encrypted_header_512[: cls.ENCRYPTED_DATA_OFFSET] + plain_body
            parsed = cls._parse_and_validate(candidate, cipher, hash_alg, pim)
            if parsed is not None:
                return parsed
        return None

    @classmethod
    def _parse_and_validate(
        cls,
        decrypted_512: bytes,
        cipher: VeraCryptCipher,
        hash_alg: VeraCryptHash,
        pim: int,
    ) -> DecryptedHeaderInfo | None:
        magic = struct.unpack_from(">I", decrypted_512, cls.OFFSET_MAGIC)[0]
        if magic != cls.MAGIC_VERA:
            return None

        header_version = struct.unpack_from(">H", decrypted_512, cls.OFFSET_HEADER_VERSION)[0]
        if header_version < 3 or header_version > cls.CURRENT_HEADER_VERSION:
            return None

        if header_version >= 4:
            expected_hdr_crc = struct.unpack_from(">I", decrypted_512, cls.OFFSET_HEADER_CRC)[0]
            actual_hdr_crc = compute_crc32(
                decrypted_512, cls.OFFSET_MAGIC, cls.OFFSET_HEADER_CRC - cls.OFFSET_MAGIC
            )
            if expected_hdr_crc != actual_hdr_crc:
                return None

        expected_key_crc = struct.unpack_from(">I", decrypted_512, cls.OFFSET_KEY_AREA_CRC)[0]
        actual_key_crc = compute_crc32(
            decrypted_512, cls.OFFSET_MASTER_KEYDATA, cls.MASTER_KEYDATA_SIZE
        )
        if expected_key_crc != actual_key_crc:
            return None

        required_ver = struct.unpack_from(">H", decrypted_512, cls.OFFSET_REQUIRED_VERSION)[0]
        hidden_size = struct.unpack_from(">Q", decrypted_512, cls.OFFSET_HIDDEN_VOLUME_SIZE)[0]
        vol_size = struct.unpack_from(">Q", decrypted_512, cls.OFFSET_VOLUME_SIZE)[0]
        enc_start = struct.unpack_from(">Q", decrypted_512, cls.OFFSET_ENCRYPTED_AREA_START)[0]
        enc_len = struct.unpack_from(">Q", decrypted_512, cls.OFFSET_ENCRYPTED_AREA_LENGTH)[0]
        flags = struct.unpack_from(">I", decrypted_512, cls.OFFSET_FLAGS)[0]
        sector_size = (
            struct.unpack_from(">I", decrypted_512, cls.OFFSET_SECTOR_SIZE)[0]
            if header_version >= 5
            else cls.DEFAULT_SECTOR_SIZE
        )

        if sector_size < 512 or sector_size > 4096 or (sector_size % DATA_UNIT_SIZE) != 0:
            return None
        if vol_size <= 0 or enc_start < 0 or enc_len <= 0:
            return None

        master_keys = bytearray(
            decrypted_512[cls.OFFSET_MASTER_KEYDATA : cls.OFFSET_MASTER_KEYDATA + cipher.xts_total_key_bytes]
        )
        half = cipher.primary_key_total_bytes
        if hmac.compare_digest(master_keys[:half], master_keys[half : half * 2]):
            wipe_bytearray(master_keys)
            return None

        return DecryptedHeaderInfo(
            cipher=cipher,
            hash_alg=hash_alg,
            pim=pim,
            header_version=header_version,
            required_program_version=required_ver,
            hidden_volume_size=hidden_size,
            volume_data_size=vol_size,
            encrypted_area_start=enc_start,
            encrypted_area_length=enc_len,
            flags=flags,
            sector_size=sector_size,
            master_key_data=master_keys,
        )

    @classmethod
    def build_encrypted_header_slot(
        cls,
        effective_password_bytes: bytes,
        cipher: VeraCryptCipher,
        hash_alg: VeraCryptHash,
        pim: int,
        master_key_data: bytes | bytearray,
        volume_data_size: int,
        encrypted_area_start: int = STANDARD_DATA_AREA_OFFSET,
        encrypted_area_length: int | None = None,
        hidden_volume_size: int = 0,
        sector_size: int = DEFAULT_SECTOR_SIZE,
        flags: int = 0,
        override_iterations: int | None = None,
    ) -> bytes:
        if encrypted_area_length is None:
            encrypted_area_length = volume_data_size
        if hash_alg.is_argon2 and cipher.xts_total_key_bytes > 64:
            raise ValueError("Argon2id รองรับเฉพาะอัลกอริทึมเดี่ยว (AES-256, Serpent-256, Twofish-256)")
        if len(master_key_data) < cipher.xts_total_key_bytes:
            raise ValueError(f"Master key data must be at least {cipher.xts_total_key_bytes} bytes")
        half = cipher.primary_key_total_bytes
        if hmac.compare_digest(master_key_data[:half], master_key_data[half : half * 2]):
            raise ValueError("Primary and secondary XTS master keys must not be identical")

        slot = bytearray(os.urandom(cls.HEADER_SLOT_SIZE))
        salt = os.urandom(cls.SALT_SIZE)
        plain = bytearray(cls.HEADER_EFFECTIVE_SIZE)
        plain[cls.SALT_OFFSET : cls.SALT_OFFSET + cls.SALT_SIZE] = salt

        key_area = bytearray(cls.MASTER_KEYDATA_SIZE)
        key_area[: cipher.xts_total_key_bytes] = master_key_data[: cipher.xts_total_key_bytes]
        if cipher.xts_total_key_bytes < cls.MASTER_KEYDATA_SIZE:
            key_area[cipher.xts_total_key_bytes :] = os.urandom(
                cls.MASTER_KEYDATA_SIZE - cipher.xts_total_key_bytes
            )
        plain[cls.OFFSET_MASTER_KEYDATA : cls.OFFSET_MASTER_KEYDATA + cls.MASTER_KEYDATA_SIZE] = key_area

        struct.pack_into(">I", plain, cls.OFFSET_MAGIC, cls.MAGIC_VERA)
        struct.pack_into(">H", plain, cls.OFFSET_HEADER_VERSION, cls.CURRENT_HEADER_VERSION)
        struct.pack_into(">H", plain, cls.OFFSET_REQUIRED_VERSION, cls.MIN_REQUIRED_PROGRAM_VERSION)
        key_crc = compute_crc32(plain, cls.OFFSET_MASTER_KEYDATA, cls.MASTER_KEYDATA_SIZE)
        struct.pack_into(">I", plain, cls.OFFSET_KEY_AREA_CRC, key_crc)
        struct.pack_into(">Q", plain, cls.OFFSET_HIDDEN_VOLUME_SIZE, hidden_volume_size)
        struct.pack_into(">Q", plain, cls.OFFSET_VOLUME_SIZE, volume_data_size)
        struct.pack_into(">Q", plain, cls.OFFSET_ENCRYPTED_AREA_START, encrypted_area_start)
        struct.pack_into(">Q", plain, cls.OFFSET_ENCRYPTED_AREA_LENGTH, encrypted_area_length)
        struct.pack_into(">I", plain, cls.OFFSET_FLAGS, flags)
        struct.pack_into(">I", plain, cls.OFFSET_SECTOR_SIZE, sector_size)
        hdr_crc = compute_crc32(plain, cls.OFFSET_MAGIC, cls.OFFSET_HEADER_CRC - cls.OFFSET_MAGIC)
        struct.pack_into(">I", plain, cls.OFFSET_HEADER_CRC, hdr_crc)

        derived_key = derive_header_keys(
            password_bytes=effective_password_bytes,
            salt=salt,
            hash_alg=hash_alg,
            pim=pim,
            output_bytes=cipher.xts_total_key_bytes,
            override_iterations=override_iterations,
        )
        with XtsEngine(cipher, derived_key) as xts:
            enc_body = xts.encrypt_bytes(
                bytes(plain[cls.ENCRYPTED_DATA_OFFSET : cls.HEADER_EFFECTIVE_SIZE]),
                start_data_unit_no=0,
            )

        slot[0 : cls.ENCRYPTED_DATA_OFFSET] = salt
        slot[cls.ENCRYPTED_DATA_OFFSET : cls.HEADER_EFFECTIVE_SIZE] = enc_body
        wipe_bytearray(plain)
        wipe_bytearray(key_area)
        return bytes(slot)

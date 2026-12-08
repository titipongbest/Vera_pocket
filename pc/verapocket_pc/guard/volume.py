from __future__ import annotations

import gc
import hmac
import os
import threading
from dataclasses import dataclass
from enum import IntEnum
from pathlib import Path
from typing import Callable, Sequence, TypeVar

from ..crypto.crc32 import compute_crc32
from ..crypto.header import DecryptedHeaderInfo, VeraCryptHeader
from ..crypto.keyfile import apply_keyfiles
from ..crypto.models import VeraCryptCipher, VeraCryptHash, wipe_bytearray
from ..crypto.xts import XtsEngine
from .block_source import RandomAccessBlockSource
from .journal import OriginalSectorRecord, PendingJournalInfo, WriteAheadJournal

T = TypeVar("T")


class InvalidCredentialsException(IOError):
    pass


class ReadOnlyShieldException(IOError):
    pass


class HiddenVolumeProtectedException(IOError):
    pass


class UncommittedJournalException(IOError):
    def __init__(self, pending_journal: PendingJournalInfo) -> None:
        self.pending_journal = pending_journal
        super().__init__(
            f"พบธุรกรรมที่เขียนค้างไว้ ({pending_journal.operation_name}) กรุณาสั่ง Rollback กู้คืนก่อนแก้ไขต่อ"
        )


class SectorWritePriority(IntEnum):
    DATA_CLUSTER = 0
    MIRROR_FAT = 1
    PRIMARY_FAT = 2
    DIRECTORY_METADATA = 3


@dataclass
class VolumeShieldStatus:
    is_read_only_shield_active: bool
    underlying_can_write: bool
    opened_via_backup_header: bool
    primary_header_valid: bool
    embedded_backup_header_valid: bool
    hidden_volume_protection_active: bool
    cipher: VeraCryptCipher
    hash_alg: VeraCryptHash
    pim: int
    volume_data_size_bytes: int
    sector_size_bytes: int
    pending_journal: PendingJournalInfo | None


class StagedVolumeWriter:
    def __init__(
        self,
        read_fn: Callable[[int], bytes],
        write_fn: Callable[[int, bytes, SectorWritePriority], None],
    ) -> None:
        self._read_fn = read_fn
        self._write_fn = write_fn

    def read_sector(self, data_sector_index: int) -> bytes:
        return self._read_fn(data_sector_index)

    def write_sector(
        self,
        data_sector_index: int,
        plain_512: bytes | bytearray,
        priority: SectorWritePriority = SectorWritePriority.DATA_CLUSTER,
    ) -> None:
        self._write_fn(data_sector_index, bytes(plain_512), priority)


class GuardedVeraCryptVolume:
    DATA_UNIT_BYTES = 512
    EXTERNAL_HEADER_BACKUP_BYTES = 131_072

    def __init__(
        self,
        block_source: RandomAccessBlockSource,
        header_info: DecryptedHeaderInfo,
        data_xts: XtsEngine,
        journal_dir: Path,
        opened_via_backup_header: bool,
        primary_header_valid: bool,
        embedded_backup_header_valid: bool,
        protected_host_range: tuple[int, int] | None,
        read_only_by_default: bool,
        test_override_iterations: int | None = None,
    ) -> None:
        self._block_source = block_source
        self._header_info = header_info
        self._data_xts = data_xts
        self._journal_dir = journal_dir
        self.opened_via_backup_header = opened_via_backup_header
        self._primary_header_valid = primary_header_valid
        self._embedded_backup_header_valid = embedded_backup_header_valid
        self._protected_host_range = protected_host_range
        self.is_read_only_shield_active = read_only_by_default
        self._test_override_iterations = test_override_iterations
        self._lock = threading.RLock()
        self.is_closed = False
        self._active_staged: dict[int, tuple[bytearray, SectorWritePriority]] | None = None

    @property
    def data_size_bytes(self) -> int:
        return self._header_info.volume_data_size

    @property
    def total_sector_count(self) -> int:
        return self._header_info.volume_data_size // self.DATA_UNIT_BYTES

    @property
    def source_id(self) -> str:
        return self._block_source.source_id

    @classmethod
    def open(
        cls,
        block_source: RandomAccessBlockSource,
        password: str,
        journal_dir: Path,
        pim: int = 0,
        keyfiles: Sequence[str | Path | bytes] = (),
        preferred_hash: VeraCryptHash | None = None,
        preferred_cipher: VeraCryptCipher | None = None,
        read_only_shield: bool = True,
        force_use_backup_header: bool = False,
        open_hidden_volume: bool = False,
        protect_hidden_password: str | None = None,
        protect_hidden_pim: int = 0,
        override_iterations: int | None = None,
        abort_event: threading.Event | None = None,
    ) -> GuardedVeraCryptVolume:
        if block_source.size_bytes < 262_144 + 512:
            raise ValueError(
                f"ไฟล์มีขนาดเล็กกว่ามาตรฐาน VeraCrypt container ขั้นต่ำ ({block_source.size_bytes} bytes)"
            )
        effective_password = apply_keyfiles(password.encode("utf-8"), keyfiles)

        primary_offset = (
            VeraCryptHeader.HIDDEN_HEADER_OFFSET
            if open_hidden_volume
            else VeraCryptHeader.PRIMARY_HEADER_OFFSET
        )
        backup_offset = block_source.size_bytes - (
            VeraCryptHeader.BACKUP_HIDDEN_OFFSET_FROM_END
            if open_hidden_volume
            else VeraCryptHeader.BACKUP_PRIMARY_OFFSET_FROM_END
        )

        primary_bytes = block_source.read_fully(primary_offset, VeraCryptHeader.HEADER_EFFECTIVE_SIZE)
        backup_bytes = block_source.read_fully(backup_offset, VeraCryptHeader.HEADER_EFFECTIVE_SIZE)

        primary_decoded = None
        if not force_use_backup_header:
            primary_decoded = VeraCryptHeader.try_decrypt_header(
                encrypted_header_512=primary_bytes,
                effective_password_bytes=effective_password,
                pim=pim,
                preferred_hash=preferred_hash,
                preferred_cipher=preferred_cipher,
                override_iterations=override_iterations,
                abort_event=abort_event,
            )

        backup_decoded = None
        if primary_decoded is None:
            backup_decoded = VeraCryptHeader.try_decrypt_header(
                encrypted_header_512=backup_bytes,
                effective_password_bytes=effective_password,
                pim=pim,
                preferred_hash=preferred_hash,
                preferred_cipher=preferred_cipher,
                override_iterations=override_iterations,
                abort_event=abort_event,
            )

        active_header = primary_decoded or backup_decoded
        if active_header is None:
            raise InvalidCredentialsException(
                "ปลดล็อกไม่สำเร็จ: รหัสผ่าน, PIM, หรือ Keyfile ไม่ถูกต้อง (หรือไฟล์ไม่ใช่ VeraCrypt container)"
            )

        used_backup = primary_decoded is None
        if force_use_backup_header:
            chk = VeraCryptHeader.try_decrypt_header(
                encrypted_header_512=primary_bytes,
                effective_password_bytes=effective_password,
                pim=pim,
                preferred_hash=active_header.hash_alg,
                preferred_cipher=active_header.cipher,
                override_iterations=override_iterations,
                abort_event=abort_event,
            )
            primary_ok = chk is not None
            if chk is not None:
                chk.wipe_secrets()
        else:
            primary_ok = primary_decoded is not None

        backup_present = (backup_decoded is not None) or any(b != 0 for b in backup_bytes)

        protected_range: tuple[int, int] | None = None
        if not open_hidden_volume and protect_hidden_password:
            hidden_hdr_bytes = block_source.read_fully(
                VeraCryptHeader.HIDDEN_HEADER_OFFSET, VeraCryptHeader.HEADER_EFFECTIVE_SIZE
            )
            hidden_info = VeraCryptHeader.try_decrypt_header(
                encrypted_header_512=hidden_hdr_bytes,
                effective_password_bytes=protect_hidden_password.encode("utf-8"),
                pim=protect_hidden_pim,
                override_iterations=override_iterations,
                abort_event=abort_event,
            )
            if hidden_info is None:
                active_header.wipe_secrets()
                raise InvalidCredentialsException(
                    "รหัสผ่านป้องกัน Hidden Volume ไม่ถูกต้อง (ยกเลิกการ Mount เพื่อความปลอดภัย)"
                )
            protected_range = (
                hidden_info.encrypted_area_start,
                hidden_info.encrypted_area_start + hidden_info.encrypted_area_length,
            )
            hidden_info.wipe_secrets()

        xts = XtsEngine(active_header.cipher, active_header.master_key_data)
        return cls(
            block_source=block_source,
            header_info=active_header,
            data_xts=xts,
            journal_dir=journal_dir,
            opened_via_backup_header=used_backup,
            primary_header_valid=primary_ok,
            embedded_backup_header_valid=backup_present,
            protected_host_range=protected_range,
            read_only_by_default=read_only_shield or (not block_source.can_write),
            test_override_iterations=override_iterations,
        )

    @classmethod
    def create_container(
        cls,
        block_source: RandomAccessBlockSource,
        total_container_bytes: int,
        password: str,
        cipher: VeraCryptCipher = VeraCryptCipher.AES_256,
        hash_alg: VeraCryptHash = VeraCryptHash.SHA_512,
        pim: int = 0,
        keyfiles: Sequence[str | Path | bytes] = (),
        volume_label: str = "VERAPOCKET",
        on_progress: Callable[[float], None] | None = None,
        override_iterations: int | None = None,
    ) -> None:
        from ..fs.fat import FatFileSystem

        if not block_source.can_write:
            raise PermissionError("ไฟล์ปลายทางไม่มีสิทธิ์เขียน")
        min_total = 262_144 + (512 * 256)
        if total_container_bytes < min_total or (total_container_bytes % 512) != 0:
            raise ValueError(f"ขนาดคอนเทนเนอร์ต้องไม่น้อยกว่า {min_total // 1024} KB และหาร 512 ลงตัว")

        data_area_bytes = total_container_bytes - 262_144
        effective_pw = apply_keyfiles(password.encode("utf-8"), keyfiles)

        half = cipher.primary_key_total_bytes
        while True:
            master_key = bytearray(os.urandom(cipher.xts_total_key_bytes))
            if not hmac.compare_digest(master_key[:half], master_key[half : half * 2]):
                break

        try:
            if on_progress:
                on_progress(0.05)

            primary_slot = VeraCryptHeader.build_encrypted_header_slot(
                effective_password_bytes=effective_pw,
                cipher=cipher,
                hash_alg=hash_alg,
                pim=pim,
                master_key_data=master_key,
                volume_data_size=data_area_bytes,
                encrypted_area_start=VeraCryptHeader.STANDARD_DATA_AREA_OFFSET,
                encrypted_area_length=data_area_bytes,
                override_iterations=override_iterations,
            )
            hidden_random = os.urandom(VeraCryptHeader.HEADER_SLOT_SIZE)

            backup_slot = VeraCryptHeader.build_encrypted_header_slot(
                effective_password_bytes=effective_pw,
                cipher=cipher,
                hash_alg=hash_alg,
                pim=pim,
                master_key_data=master_key,
                volume_data_size=data_area_bytes,
                encrypted_area_start=VeraCryptHeader.STANDARD_DATA_AREA_OFFSET,
                encrypted_area_length=data_area_bytes,
                override_iterations=override_iterations,
            )
            backup_hidden_random = os.urandom(VeraCryptHeader.HEADER_SLOT_SIZE)

            block_source.write_fully(0, primary_slot)
            block_source.write_fully(VeraCryptHeader.HIDDEN_HEADER_OFFSET, hidden_random)

            with XtsEngine(cipher, master_key) as data_xts:
                chunk_bytes = 256 * 1024
                zeros_full = b"\x00" * chunk_bytes
                written = 0
                while written < data_area_bytes:
                    step = min(chunk_bytes, data_area_bytes - written)
                    plain_chunk = zeros_full if step == chunk_bytes else (b"\x00" * step)
                    host_offset = VeraCryptHeader.STANDARD_DATA_AREA_OFFSET + written
                    enc_chunk = data_xts.encrypt_bytes(plain_chunk, host_offset // cls.DATA_UNIT_BYTES)
                    block_source.write_fully(host_offset, enc_chunk)
                    written += step
                    if on_progress:
                        on_progress(0.10 + 0.75 * (written / data_area_bytes))

                backup_primary_off = total_container_bytes - VeraCryptHeader.BACKUP_PRIMARY_OFFSET_FROM_END
                backup_hidden_off = total_container_bytes - VeraCryptHeader.BACKUP_HIDDEN_OFFSET_FROM_END
                block_source.write_fully(backup_primary_off, backup_slot)
                block_source.write_fully(backup_hidden_off, backup_hidden_random)
                block_source.sync()

                def write_formatted_sector(data_sector_idx: int, plain_512: bytes) -> None:
                    host_off = VeraCryptHeader.STANDARD_DATA_AREA_OFFSET + (data_sector_idx * 512)
                    enc = data_xts.encrypt_bytes(plain_512, host_off // cls.DATA_UNIT_BYTES)
                    block_source.write_fully(host_off, enc)

                FatFileSystem.format_new_file_system(
                    data_size_bytes=data_area_bytes,
                    volume_label=volume_label,
                    write_sector=write_formatted_sector,
                )
                block_source.sync()

            if on_progress:
                on_progress(1.0)
        finally:
            wipe_bytearray(master_key)

    def get_shield_status(self) -> VolumeShieldStatus:
        with self._lock:
            return VolumeShieldStatus(
                is_read_only_shield_active=self.is_read_only_shield_active,
                underlying_can_write=self._block_source.can_write,
                opened_via_backup_header=self.opened_via_backup_header,
                primary_header_valid=self._primary_header_valid,
                embedded_backup_header_valid=self._embedded_backup_header_valid,
                hidden_volume_protection_active=self._protected_host_range is not None,
                cipher=self._header_info.cipher,
                hash_alg=self._header_info.hash_alg,
                pim=self._header_info.pim,
                volume_data_size_bytes=self._header_info.volume_data_size,
                sector_size_bytes=self._header_info.sector_size,
                pending_journal=WriteAheadJournal.inspect_pending_journal(
                    self._journal_dir, self._block_source.source_id
                ),
            )

    def set_read_only_shield(self, enabled: bool) -> None:
        with self._lock:
            self._check_not_closed()
            if not enabled and not self._block_source.can_write:
                raise ReadOnlyShieldException("ไฟล์คอนเทนเนอร์นี้ถูกเปิดแบบอ่านอย่างเดียว (ไม่มีสิทธิ์เขียน)")
            if not enabled:
                pending = WriteAheadJournal.inspect_pending_journal(
                    self._journal_dir, self._block_source.source_id
                )
                if pending is not None:
                    raise UncommittedJournalException(pending)
            self.is_read_only_shield_active = enabled

    def rollback_interrupted_journal(self) -> int:
        with self._lock:
            self._check_not_closed()
            if not self._block_source.can_write:
                raise ReadOnlyShieldException("ไม่สามารถ Rollback ได้เพราะไฟล์ไม่ได้รับสิทธิ์เขียน")
            pending = WriteAheadJournal.inspect_pending_journal(
                self._journal_dir, self._block_source.source_id
            )
            if pending is None:
                return 0
            return WriteAheadJournal.rollback(pending.journal_file, self._block_source)

    def read_plain_sector(self, data_sector_index: int) -> bytes:
        return self.read_plain_sectors(data_sector_index, 1)

    def read_plain_sectors(self, start_data_sector_index: int, sector_count: int) -> bytes:
        with self._lock:
            self._check_not_closed()
            if sector_count <= 0:
                raise ValueError("sector_count must be > 0")
            if start_data_sector_index < 0 or start_data_sector_index + sector_count > self.total_sector_count:
                raise ValueError(
                    f"Sector read out of range: start={start_data_sector_index} count={sector_count} max={self.total_sector_count}"
                )
            total_bytes = sector_count * self.DATA_UNIT_BYTES
            host_offset = self._header_info.encrypted_area_start + (
                start_data_sector_index * self.DATA_UNIT_BYTES
            )
            enc = self._block_source.read_fully(host_offset, total_bytes)
            plain = self._data_xts.decrypt_bytes(enc, host_offset // self.DATA_UNIT_BYTES)

            staged = self._active_staged
            if staged:
                out = bytearray(plain)
                for i in range(sector_count):
                    sec_idx = start_data_sector_index + i
                    if sec_idx in staged:
                        out[i * self.DATA_UNIT_BYTES : (i + 1) * self.DATA_UNIT_BYTES] = staged[sec_idx][0]
                return bytes(out)
            return plain

    def execute_atomic_write(self, operation_name: str, block: Callable[[StagedVolumeWriter], T]) -> T:
        with self._lock:
            self._check_not_closed()
            if self.is_read_only_shield_active:
                raise ReadOnlyShieldException(
                    "ระบบป้องกันไฟล์พัง (Read-Only Shield) เปิดอยู่ กรุณาสลับเป็นโหมด Safe Write ก่อนแก้ไข"
                )
            if not self._block_source.can_write:
                raise ReadOnlyShieldException("ไม่มีสิทธิ์เขียนลงไฟล์คอนเทนเนอร์ต้นทาง")
            existing = WriteAheadJournal.inspect_pending_journal(
                self._journal_dir, self._block_source.source_id
            )
            if existing is not None:
                raise UncommittedJournalException(existing)
            if self._active_staged is not None:
                raise RuntimeError("Nested atomic write transactions are not allowed")

            staged_map: dict[int, tuple[bytearray, SectorWritePriority]] = {}
            self._active_staged = staged_map

            def stage_write(
                data_sector_idx: int, plain_512: bytes, priority: SectorWritePriority
            ) -> None:
                if len(plain_512) != self.DATA_UNIT_BYTES:
                    raise ValueError("Sector must be 512 bytes")
                if not (0 <= data_sector_idx < self.total_sector_count):
                    raise ValueError(f"Sector index {data_sector_idx} out of range")
                host_off = self._header_info.encrypted_area_start + (data_sector_idx * self.DATA_UNIT_BYTES)
                if self._protected_host_range is not None:
                    p_start, p_end = self._protected_host_range
                    if host_off < p_end and (host_off + self.DATA_UNIT_BYTES) > p_start:
                        raise HiddenVolumeProtectedException(
                            "ระงับการเขียนอัตโนมัติ: พื้นที่ชนกับ Hidden Volume ที่ได้รับการป้องกัน!"
                        )
                prev = staged_map.get(data_sector_idx)
                merged_prio = (
                    prev[1] if (prev is not None and prev[1] > priority) else priority
                )
                staged_map[data_sector_idx] = (bytearray(plain_512), merged_prio)

            writer = StagedVolumeWriter(self.read_plain_sector, stage_write)

            try:
                result = block(writer)
                if not staged_map:
                    return result

                if len(staged_map) <= 4096:
                    journal_keys = sorted(staged_map.keys())
                else:
                    journal_keys = sorted(
                        k for k, (_, pr) in staged_map.items() if pr != SectorWritePriority.DATA_CLUSTER
                    )
                    if not journal_keys:
                        journal_keys = [min(staged_map.keys())]

                original_records = []
                for sec_idx in journal_keys:
                    host_off = self._header_info.encrypted_area_start + (sec_idx * self.DATA_UNIT_BYTES)
                    orig_cipher = self._block_source.read_fully(host_off, self.DATA_UNIT_BYTES)
                    original_records.append(OriginalSectorRecord(host_off, orig_cipher))

                journal_file = WriteAheadJournal.write_prepared_journal(
                    journal_dir=self._journal_dir,
                    source_id=self._block_source.source_id,
                    operation_name=operation_name,
                    container_size_bytes=self._block_source.size_bytes,
                    records=original_records,
                )

                ordered = sorted(staged_map.items(), key=lambda kv: (kv[1][1], kv[0]))
                verify_expectations: list[tuple[int, int]] = []

                for sec_idx, (plain_buf, prio) in ordered:
                    host_off = self._header_info.encrypted_area_start + (sec_idx * self.DATA_UNIT_BYTES)
                    cipher_bytes = self._data_xts.encrypt_bytes(
                        bytes(plain_buf), host_off // self.DATA_UNIT_BYTES
                    )
                    self._block_source.write_fully(host_off, cipher_bytes)
                    if prio != SectorWritePriority.DATA_CLUSTER or len(ordered) <= 32:
                        verify_expectations.append((host_off, compute_crc32(cipher_bytes)))

                self._block_source.sync()

                for host_off, expected_crc in verify_expectations:
                    verify_raw = self._block_source.read_fully(host_off, self.DATA_UNIT_BYTES)
                    if compute_crc32(verify_raw) != expected_crc:
                        raise IOError(
                            f"ตรวจพบข้อมูลเขียนไม่ตรงหลัง fsync ที่ offset {host_off} (สื่อบันทึกอาจหลุดหรือชำรุด)"
                        )

                WriteAheadJournal.secure_delete_journal(journal_file)
                return result
            finally:
                for buf, _ in staged_map.values():
                    wipe_bytearray(buf)
                staged_map.clear()
                self._active_staged = None

    def repair_both_volume_headers(
        self,
        password: str,
        pim: int | None = None,
        keyfiles: Sequence[str | Path | bytes] = (),
    ) -> None:
        with self._lock:
            self._check_not_closed()
            if self.is_read_only_shield_active or not self._block_source.can_write:
                raise ReadOnlyShieldException("ต้องเปิดโหมด Safe Write ก่อนซ่อมแซม Volume Header")

            eff_pim = self._header_info.pim if pim is None else pim
            effective_pw = apply_keyfiles(password.encode("utf-8"), keyfiles)

            new_primary = VeraCryptHeader.build_encrypted_header_slot(
                effective_password_bytes=effective_pw,
                cipher=self._header_info.cipher,
                hash_alg=self._header_info.hash_alg,
                pim=eff_pim,
                master_key_data=self._header_info.master_key_data,
                volume_data_size=self._header_info.volume_data_size,
                encrypted_area_start=self._header_info.encrypted_area_start,
                encrypted_area_length=self._header_info.encrypted_area_length,
                hidden_volume_size=self._header_info.hidden_volume_size,
                sector_size=self._header_info.sector_size,
                flags=self._header_info.flags,
                override_iterations=self._test_override_iterations,
            )
            new_backup = VeraCryptHeader.build_encrypted_header_slot(
                effective_password_bytes=effective_pw,
                cipher=self._header_info.cipher,
                hash_alg=self._header_info.hash_alg,
                pim=eff_pim,
                master_key_data=self._header_info.master_key_data,
                volume_data_size=self._header_info.volume_data_size,
                encrypted_area_start=self._header_info.encrypted_area_start,
                encrypted_area_length=self._header_info.encrypted_area_length,
                hidden_volume_size=self._header_info.hidden_volume_size,
                sector_size=self._header_info.sector_size,
                flags=self._header_info.flags,
                override_iterations=self._test_override_iterations,
            )

            primary_off = (
                VeraCryptHeader.HIDDEN_HEADER_OFFSET
                if self._header_info.is_hidden_volume
                else VeraCryptHeader.PRIMARY_HEADER_OFFSET
            )
            backup_off = self._block_source.size_bytes - (
                VeraCryptHeader.BACKUP_HIDDEN_OFFSET_FROM_END
                if self._header_info.is_hidden_volume
                else VeraCryptHeader.BACKUP_PRIMARY_OFFSET_FROM_END
            )

            orig_p = self._block_source.read_fully(primary_off, 512)
            orig_b = self._block_source.read_fully(backup_off, 512)
            jf = WriteAheadJournal.write_prepared_journal(
                journal_dir=self._journal_dir,
                source_id=self._block_source.source_id,
                operation_name="RepairVolumeHeaders",
                container_size_bytes=self._block_source.size_bytes,
                records=[
                    OriginalSectorRecord(primary_off, orig_p),
                    OriginalSectorRecord(backup_off, orig_b),
                ],
            )
            self._block_source.write_fully(primary_off, new_primary)
            self._block_source.write_fully(backup_off, new_backup)
            self._block_source.sync()
            WriteAheadJournal.secure_delete_journal(jf)
            self._primary_header_valid = True
            self._embedded_backup_header_valid = True

    def export_external_header_backup(
        self,
        password: str,
        pim: int | None = None,
        keyfiles: Sequence[str | Path | bytes] = (),
    ) -> bytes:
        with self._lock:
            self._check_not_closed()
            eff_pim = self._header_info.pim if pim is None else pim
            effective_pw = apply_keyfiles(password.encode("utf-8"), keyfiles)
            fresh_slot = VeraCryptHeader.build_encrypted_header_slot(
                effective_password_bytes=effective_pw,
                cipher=self._header_info.cipher,
                hash_alg=self._header_info.hash_alg,
                pim=eff_pim,
                master_key_data=self._header_info.master_key_data,
                volume_data_size=self._header_info.volume_data_size,
                encrypted_area_start=self._header_info.encrypted_area_start,
                encrypted_area_length=self._header_info.encrypted_area_length,
                hidden_volume_size=self._header_info.hidden_volume_size,
                sector_size=self._header_info.sector_size,
                flags=self._header_info.flags,
                override_iterations=self._test_override_iterations,
            )
            second_slot = os.urandom(VeraCryptHeader.HEADER_SLOT_SIZE)
            if self._header_info.is_hidden_volume:
                return second_slot + fresh_slot
            return fresh_slot + second_slot

    def restore_external_header_backup(self, backup_131072: bytes) -> None:
        with self._lock:
            self._check_not_closed()
            if self.is_read_only_shield_active or not self._block_source.can_write:
                raise ReadOnlyShieldException("ต้องเปิดโหมด Safe Write ก่อนกู้คืน Header จาก .vcbak")
            if len(backup_131072) != self.EXTERNAL_HEADER_BACKUP_BYTES:
                raise ValueError("ไฟล์สำรอง Header (.vcbak) ต้องมีขนาด 131,072 ไบต์ (128 KB)")
            slot_off = (
                VeraCryptHeader.HIDDEN_HEADER_OFFSET
                if self._header_info.is_hidden_volume
                else VeraCryptHeader.PRIMARY_HEADER_OFFSET
            )
            slot_data = backup_131072[slot_off : slot_off + VeraCryptHeader.HEADER_SLOT_SIZE]
            orig_512 = self._block_source.read_fully(slot_off, 512)
            jf = WriteAheadJournal.write_prepared_journal(
                journal_dir=self._journal_dir,
                source_id=self._block_source.source_id,
                operation_name="RestoreHeaderBackup",
                container_size_bytes=self._block_source.size_bytes,
                records=[OriginalSectorRecord(slot_off, orig_512)],
            )
            self._block_source.write_fully(slot_off, slot_data)
            self._block_source.sync()
            WriteAheadJournal.secure_delete_journal(jf)
            self._primary_header_valid = True

    def _check_not_closed(self) -> None:
        if self.is_closed:
            raise RuntimeError("โวลุ่มถูกล็อกและล้างกุญแจออกจากหน่วยความจำแล้ว")

    def close(self) -> None:
        with self._lock:
            if not self.is_closed:
                self.is_closed = True
                try:
                    self._data_xts.close()
                except Exception:
                    pass
                self._header_info.wipe_secrets()
                try:
                    self._block_source.close()
                except Exception:
                    pass
                gc.collect()

    def __enter__(self) -> GuardedVeraCryptVolume:
        return self

    def __exit__(self, exc_type, exc_val, exc_tb) -> None:
        self.close()

from __future__ import annotations

import hashlib
import os
import struct
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Sequence

from ..crypto.crc32 import compute_crc32
from .block_source import RandomAccessBlockSource


@dataclass(frozen=True)
class PendingJournalInfo:
    journal_file: Path
    operation_name: str
    timestamp_epoch_ms: int
    container_size_bytes: int
    sector_count: int


@dataclass(frozen=True)
class OriginalSectorRecord:
    host_byte_offset: int
    original_ciphertext_512: bytes


class WriteAheadJournal:
    """
    Atomic Pre-Image Rollback Journal (.vpjournal) matching VeraPocket Android bit-for-bit.
    """

    MAGIC_VPJN = 0x56504A4E  # "VPJN"
    FORMAT_VERSION = 1
    STATE_PREPARED = 0x5A
    SECTOR_BYTES = 512
    MAX_OPERATION_NAME_BYTES = 64
    FIXED_HEADER_SIZE = 4 + 4 + 1 + 8 + 8 + 4 + 4 + MAX_OPERATION_NAME_BYTES  # 97 bytes

    @classmethod
    def journal_file_for(cls, journal_dir: Path, source_id: str) -> Path:
        journal_dir.mkdir(parents=True, exist_ok=True)
        digest = hashlib.sha256(source_id.encode("utf-8")).hexdigest()[:24]
        return journal_dir / f"vault_{digest}.vpjournal"

    @classmethod
    def inspect_pending_journal(cls, journal_dir: Path, source_id: str) -> PendingJournalInfo | None:
        jf = cls.journal_file_for(journal_dir, source_id)
        if not jf.exists() or jf.stat().st_size < cls.FIXED_HEADER_SIZE:
            return None
        try:
            parsed = cls._read_and_verify(jf)
            if parsed is None:
                return None
            meta, records = parsed
            return PendingJournalInfo(
                journal_file=jf,
                operation_name=meta["operation_name"],
                timestamp_epoch_ms=meta["timestamp_ms"],
                container_size_bytes=meta["container_size"],
                sector_count=len(records),
            )
        except Exception:
            return None

    @classmethod
    def write_prepared_journal(
        cls,
        journal_dir: Path,
        source_id: str,
        operation_name: str,
        container_size_bytes: int,
        records: Sequence[OriginalSectorRecord],
    ) -> Path:
        if not records:
            raise ValueError("Journal requires at least one sector record")
        journal_dir.mkdir(parents=True, exist_ok=True)
        target_file = cls.journal_file_for(journal_dir, source_id)
        temp_file = journal_dir / f"{target_file.name}.tmp"

        op_bytes = operation_name.encode("utf-8")[: cls.MAX_OPERATION_NAME_BYTES]
        op_field = op_bytes.ljust(cls.MAX_OPERATION_NAME_BYTES, b"\x00")

        payload = bytearray()
        for rec in records:
            if len(rec.original_ciphertext_512) != cls.SECTOR_BYTES:
                raise ValueError("Each journal record must be exactly 512 bytes")
            payload.extend(struct.pack(">Q", rec.host_byte_offset))
            payload.extend(rec.original_ciphertext_512)

        payload_crc = compute_crc32(payload)
        header = struct.pack(
            ">IIBQQII",
            cls.MAGIC_VPJN,
            cls.FORMAT_VERSION,
            cls.STATE_PREPARED,
            int(time.time() * 1000),
            container_size_bytes,
            len(records),
            payload_crc,
        ) + op_field

        with open(temp_file, "wb") as f:
            f.write(header)
            f.write(payload)
            f.flush()
            os.fsync(f.fileno())

        os.replace(temp_file, target_file)
        return target_file

    @classmethod
    def rollback(cls, journal_file: Path, block_source: RandomAccessBlockSource) -> int:
        if not block_source.can_write:
            raise IOError("Cannot rollback journal while container is opened read-only")
        parsed = cls._read_and_verify(journal_file)
        if parsed is None:
            raise IOError("Journal file is corrupted or incomplete; cannot rollback")
        meta, records = parsed
        if meta["container_size"] != block_source.size_bytes:
            raise IOError(
                f"Container size mismatch: journal expects {meta['container_size']}, got {block_source.size_bytes}"
            )
        for rec in records:
            block_source.write_fully(rec.host_byte_offset, rec.original_ciphertext_512)
        block_source.sync()

        for rec in records:
            check = block_source.read_fully(rec.host_byte_offset, cls.SECTOR_BYTES)
            if check != rec.original_ciphertext_512:
                raise IOError(f"Rollback verification failed at offset {rec.host_byte_offset}")

        cls.secure_delete_journal(journal_file)
        return len(records)

    @classmethod
    def secure_delete_journal(cls, journal_file: Path) -> None:
        if not journal_file.exists():
            return
        try:
            length = min(journal_file.stat().st_size, 16 * 1024 * 1024)
            if length > 0:
                with open(journal_file, "r+b") as f:
                    zeros = b"\x00" * min(length, 8192)
                    remaining = length
                    f.seek(0)
                    while remaining > 0:
                        step = min(remaining, len(zeros))
                        f.write(zeros[:step])
                        remaining -= step
                    f.flush()
                    os.fsync(f.fileno())
        except Exception:
            pass
        try:
            journal_file.unlink(missing_ok=True)
        except Exception:
            pass

    @classmethod
    def _read_and_verify(
        cls, journal_file: Path
    ) -> tuple[dict, list[OriginalSectorRecord]] | None:
        raw = journal_file.read_bytes()
        if len(raw) < cls.FIXED_HEADER_SIZE:
            return None
        magic, version, state, ts, container_size, rec_count, expected_crc = struct.unpack_from(
            ">IIBQQII", raw, 0
        )
        if magic != cls.MAGIC_VPJN or version != cls.FORMAT_VERSION or state != cls.STATE_PREPARED:
            return None
        if rec_count <= 0 or rec_count > 262_144:
            return None

        op_raw = raw[33 : 33 + cls.MAX_OPERATION_NAME_BYTES]
        zero_idx = op_raw.find(b"\x00")
        op_name = (op_raw[:zero_idx] if zero_idx >= 0 else op_raw).decode("utf-8", errors="replace")

        expected_payload = rec_count * (8 + cls.SECTOR_BYTES)
        if len(raw) != cls.FIXED_HEADER_SIZE + expected_payload:
            return None

        actual_crc = compute_crc32(raw, cls.FIXED_HEADER_SIZE, expected_payload)
        if actual_crc != expected_crc:
            return None

        records: list[OriginalSectorRecord] = []
        pos = cls.FIXED_HEADER_SIZE
        for _ in range(rec_count):
            offset = struct.unpack_from(">Q", raw, pos)[0]
            pos += 8
            sector = raw[pos : pos + cls.SECTOR_BYTES]
            pos += cls.SECTOR_BYTES
            records.append(OriginalSectorRecord(offset, sector))

        return (
            {
                "timestamp_ms": ts,
                "container_size": container_size,
                "operation_name": op_name,
            },
            records,
        )

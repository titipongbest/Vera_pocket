from __future__ import annotations

import struct
from abc import ABC, abstractmethod
from dataclasses import dataclass
from enum import Enum
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from ..guard.volume import GuardedVeraCryptVolume


class FileSystemKind(Enum):
    FAT12 = "FAT12"
    FAT16 = "FAT16"
    FAT32 = "FAT32"
    EXFAT = "exFAT"

    @property
    def label(self) -> str:
        return self.value


@dataclass(frozen=True)
class VaultFileEntry:
    name: str
    path: str
    is_directory: bool
    size_bytes: int
    first_cluster: int
    last_modified_epoch_ms: int
    created_epoch_ms: int = 0

    def __post_init__(self) -> None:
        if self.created_epoch_ms <= 0 and self.last_modified_epoch_ms > 0:
            object.__setattr__(self, "created_epoch_ms", self.last_modified_epoch_ms)


@dataclass(frozen=True)
class VaultIntegrityReport:
    fs_kind: FileSystemKind
    is_healthy: bool
    fat_mirrors_match: bool
    total_files: int
    total_directories: int
    used_clusters: int
    total_clusters: int
    cluster_size_bytes: int
    cross_linked_clusters: int
    orphan_clusters: int
    issues: list[str]

    @property
    def used_bytes(self) -> int:
        return self.used_clusters * self.cluster_size_bytes

    @property
    def total_bytes(self) -> int:
        return self.total_clusters * self.cluster_size_bytes


class VaultFileReader(ABC):
    @property
    @abstractmethod
    def size_bytes(self) -> int: ...

    @abstractmethod
    def read_at(self, offset: int, length: int) -> bytes: ...

    @abstractmethod
    def close(self) -> None: ...

    def __enter__(self) -> VaultFileReader:
        return self

    def __exit__(self, exc_type, exc_val, exc_tb) -> None:
        self.close()


def normalize_vault_path(path: str) -> str:
    parts = [p for p in path.replace("\\", "/").split("/") if p and p != "."]
    resolved: list[str] = []
    for p in parts:
        if p == "..":
            if resolved:
                resolved.pop()
        else:
            resolved.append(p)
    return "/" + "/".join(resolved)


def parent_path_of(norm_path: str) -> str:
    idx = norm_path.rfind("/")
    return "/" if idx <= 0 else norm_path[:idx]


def file_name_of(norm_path: str) -> str:
    idx = norm_path.rfind("/")
    return norm_path[idx + 1 :] if idx >= 0 else norm_path


class VaultFileSystem(ABC):
    @property
    @abstractmethod
    def fs_kind(self) -> FileSystemKind: ...

    @property
    @abstractmethod
    def volume_label(self) -> str: ...

    @abstractmethod
    def list_directory(self, path: str = "/") -> list[VaultFileEntry]: ...

    @abstractmethod
    def read_file(self, path: str) -> bytes: ...

    @abstractmethod
    def open_file_reader(self, path: str) -> VaultFileReader: ...

    @abstractmethod
    def write_file(
        self,
        path: str,
        content: bytes,
        last_modified_epoch_ms: int | None = None,
        created_epoch_ms: int | None = None,
    ) -> None: ...

    @abstractmethod
    def create_directory(self, path: str) -> None: ...

    @abstractmethod
    def delete(self, path: str) -> None: ...

    @abstractmethod
    def move(self, source_path: str, target_dir_path: str) -> None: ...

    @abstractmethod
    def rename(self, source_path: str, new_name: str) -> str: ...

    @abstractmethod
    def inspect_integrity(self) -> VaultIntegrityReport: ...

    def search_recursive(self, query: str, base_path: str = "/") -> list[VaultFileEntry]:
        q = query.strip().lower()
        if not q:
            return []
        matches: list[VaultFileEntry] = []
        visited: set[str] = set()

        def walk(dir_path: str) -> None:
            norm = normalize_vault_path(dir_path)
            if norm in visited:
                return
            visited.add(norm)
            for item in self.list_directory(norm):
                if q in item.name.lower():
                    matches.append(item)
                if item.is_directory:
                    walk(item.path)

        walk(base_path)
        return matches

    def compute_folder_stats(self, folder_path: str) -> tuple[int, int, int]:
        """Returns (file_count, dir_count, total_bytes) recursively."""
        files = 0
        dirs = 0
        total = 0
        visited: set[str] = set()

        def walk(p: str) -> None:
            nonlocal files, dirs, total
            norm = normalize_vault_path(p)
            if norm in visited:
                return
            visited.add(norm)
            for item in self.list_directory(norm):
                if item.is_directory:
                    dirs += 1
                    walk(item.path)
                else:
                    files += 1
                    total += item.size_bytes

        walk(folder_path)
        return files, dirs, total

    @classmethod
    def mount(cls, volume: GuardedVeraCryptVolume) -> VaultFileSystem:
        from .exfat import ExFatFileSystem
        from .fat import FatFileSystem

        sec0 = volume.read_plain_sector(0)
        if ExFatFileSystem.looks_like_exfat_boot_sector(sec0):
            return ExFatFileSystem.mount_at(volume, 0, sec0)
        if FatFileSystem.looks_like_fat_boot_sector(sec0):
            return FatFileSystem.mount_at(volume, 0, sec0)

        # Check MBR partition table
        if sec0[510] == 0x55 and sec0[511] == 0xAA:
            for i in range(4):
                off = 446 + i * 16
                ptype = sec0[off + 4]
                lba = struct.unpack_from("<I", sec0, off + 8)[0]
                if ptype == 0xEE and lba == 1 and volume.total_sector_count > 4:
                    # GPT Protective MBR -> inspect GPT partition entries at LBA 2
                    gpt_hdr = volume.read_plain_sector(1)
                    if gpt_hdr[:8] == b"EFI PART":
                        entry_lba = struct.unpack_from("<Q", gpt_hdr, 72)[0]
                        num_entries = min(struct.unpack_from("<I", gpt_hdr, 80)[0], 32)
                        entry_size = struct.unpack_from("<I", gpt_hdr, 84)[0]
                        if entry_size == 128 and entry_lba > 0:
                            sectors_needed = (num_entries * 128 + 511) // 512
                            if entry_lba + sectors_needed <= volume.total_sector_count:
                                gpt_bytes = volume.read_plain_sectors(entry_lba, sectors_needed)
                                for g in range(num_entries):
                                    goff = g * 128
                                    if any(b != 0 for b in gpt_bytes[goff : goff + 16]):
                                        first_lba = struct.unpack_from("<Q", gpt_bytes, goff + 32)[0]
                                        if 0 < first_lba < volume.total_sector_count:
                                            part_boot = volume.read_plain_sector(first_lba)
                                            if ExFatFileSystem.looks_like_exfat_boot_sector(part_boot):
                                                return ExFatFileSystem.mount_at(volume, first_lba, part_boot)
                                            if FatFileSystem.looks_like_fat_boot_sector(part_boot):
                                                return FatFileSystem.mount_at(volume, first_lba, part_boot)
                elif ptype != 0 and 0 < lba < volume.total_sector_count:
                    part_boot = volume.read_plain_sector(lba)
                    if ExFatFileSystem.looks_like_exfat_boot_sector(part_boot):
                        return ExFatFileSystem.mount_at(volume, lba, part_boot)
                    if FatFileSystem.looks_like_fat_boot_sector(part_boot):
                        return FatFileSystem.mount_at(volume, lba, part_boot)

        oem = sec0[3:11].decode("ascii", errors="replace").strip()
        if oem == "NTFS":
            raise IOError("คอนเทนเนอร์นี้ใช้ระบบไฟล์ NTFS (VeraPocket รองรับ FAT12/FAT16/FAT32 และ exFAT)")
        raise IOError("ไม่พบระบบไฟล์ FAT หรือ exFAT ที่ถูกต้องภายในโวลุ่ม")

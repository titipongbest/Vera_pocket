from __future__ import annotations

import datetime
import re
import struct
import threading
import time
from dataclasses import dataclass
from enum import Enum
from typing import Callable

from ..guard.volume import GuardedVeraCryptVolume, SectorWritePriority, StagedVolumeWriter
from .base import (
    FileSystemKind,
    VaultFileEntry,
    VaultFileReader,
    VaultFileSystem,
    VaultIntegrityReport,
    file_name_of,
    normalize_vault_path,
    parent_path_of,
)


class FatType(Enum):
    FAT12 = "FAT12"
    FAT16 = "FAT16"
    FAT32 = "FAT32"

    def to_kind(self) -> FileSystemKind:
        return FileSystemKind[self.value]


@dataclass
class _DirSlotItem:
    entry: VaultFileEntry
    start_slot: int
    slot_count: int
    short_name_11: bytes
    attributes: int


class _FatFileReader(VaultFileReader):
    def __init__(self, fs: FatFileSystem, chain: list[int], size_bytes: int) -> None:
        self._fs = fs
        self._chain = chain
        self._size_bytes = size_bytes
        self._closed = False

    @property
    def size_bytes(self) -> int:
        return self._size_bytes

    def read_at(self, offset: int, length: int) -> bytes:
        if self._closed or offset < 0 or offset >= self._size_bytes or length <= 0:
            return b""
        to_read = min(length, self._size_bytes - offset)
        if not self._chain:
            return b""
        clus_size = self._fs.cluster_size_bytes
        out = bytearray()
        pos = offset
        remaining = to_read
        while remaining > 0:
            clus_idx = pos // clus_size
            in_clus = pos % clus_size
            if clus_idx >= len(self._chain):
                break
            clus_bytes = self._fs.read_cluster(self._chain[clus_idx])
            take = min(remaining, clus_size - in_clus)
            out.extend(clus_bytes[in_clus : in_clus + take])
            pos += take
            remaining -= take
        return bytes(out)

    def close(self) -> None:
        self._closed = True


class FatFileSystem(VaultFileSystem):
    """
    User-space FAT12 / FAT16 / FAT32 File System with VFAT UTF-16LE Long Filenames (Thai/Unicode),
    preserved Created + Modified timestamps, dual-FAT mirror sync, O(1) atomic rename/move,
    cluster-graph integrity scanner, and VeraCrypt Fat.c-accurate formatter.
    """

    ATTR_VOLUME_ID = 0x08
    ATTR_DIRECTORY = 0x10
    ATTR_ARCHIVE = 0x20
    ATTR_LONG_NAME = 0x0F

    def __init__(
        self,
        volume: GuardedVeraCryptVolume,
        partition_start_sector_512: int,
        fat_type: FatType,
        bytes_per_logical_sector: int,
        logical_sectors_per_cluster: int,
        reserved_logical_sectors: int,
        num_fats: int,
        root_entry_count: int,
        total_logical_sectors: int,
        fat_size_logical_sectors: int,
        root_cluster_32: int,
        fs_info_logical_sector: int,
        volume_label: str,
    ) -> None:
        self._volume = volume
        self._part_start_512 = partition_start_sector_512
        self.fat_type = fat_type
        self._bytes_per_sec = bytes_per_logical_sector
        self._sec_per_clus = logical_sectors_per_cluster
        self._reserved_secs = reserved_logical_sectors
        self._num_fats = num_fats
        self._root_entry_count = root_entry_count
        self._total_secs = total_logical_sectors
        self._fat_size_secs = fat_size_logical_sectors
        self._root_cluster_32 = root_cluster_32
        self._fs_info_sec = fs_info_logical_sector
        self._label = volume_label
        self._lock = threading.RLock()

        self._sub_per_log = self._bytes_per_sec // 512
        self.cluster_size_bytes = self._bytes_per_sec * self._sec_per_clus
        self._root_dir_secs = ((self._root_entry_count * 32) + (self._bytes_per_sec - 1)) // self._bytes_per_sec
        self._first_root_sec = self._reserved_secs + (self._num_fats * self._fat_size_secs)
        self._first_data_sec = self._first_root_sec + self._root_dir_secs
        self._data_secs = self._total_secs - self._first_data_sec
        self.total_clusters = self._data_secs // self._sec_per_clus
        self._eoc_threshold = (
            0x0FF8 if fat_type == FatType.FAT12 else (0xFFF8 if fat_type == FatType.FAT16 else 0x0FFFFFF8)
        )
        self._eoc_value = (
            0x0FFF if fat_type == FatType.FAT12 else (0xFFFF if fat_type == FatType.FAT16 else 0x0FFFFFFF)
        )

    @property
    def fs_kind(self) -> FileSystemKind:
        return self.fat_type.to_kind()

    @property
    def volume_label(self) -> str:
        return self._label

    @staticmethod
    def looks_like_fat_boot_sector(sec: bytes) -> bool:
        if len(sec) < 512 or sec[510] != 0x55 or sec[511] != 0xAA:
            return False
        if sec[0] not in (0xEB, 0xE9):
            return False
        bps = struct.unpack_from("<H", sec, 11)[0]
        if bps not in (512, 1024, 2048, 4096):
            return False
        spc = sec[13]
        if spc == 0 or (spc & (spc - 1)) != 0 or spc > 128:
            return False
        return 1 <= sec[16] <= 2

    @classmethod
    def mount_at(
        cls, volume: GuardedVeraCryptVolume, part_offset_512: int, boot_sector: bytes
    ) -> FatFileSystem:
        bps = struct.unpack_from("<H", boot_sector, 11)[0]
        spc = boot_sector[13]
        reserved = struct.unpack_from("<H", boot_sector, 14)[0]
        fats = boot_sector[16]
        root_entries = struct.unpack_from("<H", boot_sector, 17)[0]
        tot16 = struct.unpack_from("<H", boot_sector, 19)[0]
        fat16 = struct.unpack_from("<H", boot_sector, 22)[0]
        tot32 = struct.unpack_from("<I", boot_sector, 32)[0]

        total_secs = tot16 if tot16 != 0 else tot32
        fat_secs = fat16 if fat16 != 0 else struct.unpack_from("<I", boot_sector, 36)[0]
        root_dir_secs = ((root_entries * 32) + (bps - 1)) // bps
        first_data = reserved + (fats * fat_secs) + root_dir_secs
        data_secs = total_secs - first_data
        if spc == 0 or data_secs <= 0:
            raise IOError("โครงสร้าง BPB ของระบบไฟล์ FAT ไม่สมบูรณ์")

        count_clusters = data_secs // spc
        if fat16 == 0 and root_entries == 0:
            ftype = FatType.FAT32
        elif count_clusters < 4085:
            ftype = FatType.FAT12
        elif count_clusters < 65525:
            ftype = FatType.FAT16
        else:
            ftype = FatType.FAT32

        root_clus = max(2, struct.unpack_from("<I", boot_sector, 44)[0] & 0x0FFFFFFF) if ftype == FatType.FAT32 else 0
        fs_info = struct.unpack_from("<H", boot_sector, 48)[0] if ftype == FatType.FAT32 else 0
        label_off = 71 if ftype == FatType.FAT32 else 43
        raw_label = boot_sector[label_off : label_off + 11].decode("ascii", errors="replace").strip()

        return cls(
            volume=volume,
            partition_start_sector_512=part_offset_512,
            fat_type=ftype,
            bytes_per_logical_sector=bps,
            logical_sectors_per_cluster=spc,
            reserved_logical_sectors=reserved,
            num_fats=fats,
            root_entry_count=root_entries,
            total_logical_sectors=total_secs,
            fat_size_logical_sectors=fat_secs,
            root_cluster_32=root_clus,
            fs_info_logical_sector=fs_info,
            volume_label=raw_label or "VERAPOCKET",
        )

    @classmethod
    def format_new_file_system(
        cls,
        data_size_bytes: int,
        volume_label: str,
        write_sector: Callable[[int, bytes], None],
    ) -> None:
        """Formats a clean FAT12/FAT16/FAT32 superfloppy matching VeraCrypt Fat.c (GetFatParams)."""
        total_sectors = data_size_bytes // 512
        if total_sectors < 256:
            raise ValueError("Data area too small for FAT filesystem")

        if data_size_bytes >= 16 * 1024 * 1024 * 1024:
            cluster_bytes = 8192
        elif data_size_bytes >= 512 * 1024 * 1024:
            cluster_bytes = 4096
        elif data_size_bytes >= 256 * 1024 * 1024:
            cluster_bytes = 2048
        elif data_size_bytes >= 1 * 1024 * 1024:
            cluster_bytes = 1024
        else:
            cluster_bytes = 512

        spc = max(1, min(128, cluster_bytes // 512))
        num_fats = 2

        ftype = FatType.FAT12
        reserved = 2
        root_entries = 512
        root_dir_secs = (root_entries * 32) // 512
        pool = total_sectors - root_dir_secs - reserved
        cluster_count = pool // spc
        fat_len = (((cluster_count * 3 + 1) >> 1) + 511) // 512

        if cluster_count >= 4085:
            ftype = FatType.FAT16
            reserved = 2
            pool = total_sectors - root_dir_secs - reserved
            cluster_count = pool // spc
            fat_len = ((cluster_count + 2) * 2 + 511) // 512

        if cluster_count >= 65525:
            ftype = FatType.FAT32
            root_entries = 0
            root_dir_secs = 0
            reserved = 31
            while True:
                reserved += 1
                pool = total_sectors - reserved
                cluster_count = pool // spc
                fat_len = ((cluster_count + 2) * 4 + 511) // 512
                if ((reserved + fat_len * num_fats) * 512) % 4096 == 0:
                    break

        boot = bytearray(512)
        boot[0] = 0xEB
        boot[1] = 0x58 if ftype == FatType.FAT32 else 0x3C
        boot[2] = 0x90
        boot[3:11] = b"MSDOS5.0"
        struct.pack_into("<H", boot, 11, 512)
        boot[13] = spc
        struct.pack_into("<H", boot, 14, reserved)
        boot[16] = num_fats
        struct.pack_into("<H", boot, 17, root_entries)

        if total_sectors < 65536 and ftype != FatType.FAT32:
            struct.pack_into("<H", boot, 19, total_sectors)
            struct.pack_into("<I", boot, 32, 0)
        else:
            struct.pack_into("<H", boot, 19, 0)
            struct.pack_into("<I", boot, 32, total_sectors)

        boot[21] = 0xF8
        struct.pack_into("<H", boot, 22, 0 if ftype == FatType.FAT32 else fat_len)
        struct.pack_into("<H", boot, 24, 63)
        struct.pack_into("<H", boot, 26, 255)
        struct.pack_into("<I", boot, 28, 0)

        clean_label = re.sub(r"[^A-Z0-9_ -]", "", volume_label.upper())[:11].ljust(11, " ").encode("ascii")
        serial = int(time.time() * 1000) & 0xFFFFFFFF

        if ftype == FatType.FAT32:
            struct.pack_into("<I", boot, 36, fat_len)
            struct.pack_into("<I", boot, 44, 2)
            struct.pack_into("<H", boot, 48, 1)
            struct.pack_into("<H", boot, 50, 6)
            boot[64] = 0x80
            boot[66] = 0x29
            struct.pack_into("<I", boot, 67, serial)
            boot[71:82] = clean_label
            boot[82:90] = b"FAT32   "
        else:
            boot[36] = 0x80
            boot[38] = 0x29
            struct.pack_into("<I", boot, 39, serial)
            boot[43:54] = clean_label
            boot[54:62] = b"FAT12   " if ftype == FatType.FAT12 else b"FAT16   "

        boot[510] = 0x55
        boot[511] = 0xAA
        write_sector(0, bytes(boot))

        if ftype == FatType.FAT32:
            fsinfo = bytearray(512)
            struct.pack_into("<I", fsinfo, 0, 0x41615252)
            struct.pack_into("<I", fsinfo, 484, 0x61417272)
            struct.pack_into("<I", fsinfo, 488, max(0, cluster_count - 1))
            struct.pack_into("<I", fsinfo, 492, 3)
            struct.pack_into("<I", fsinfo, 508, 0xAA550000)
            write_sector(1, bytes(fsinfo))
            write_sector(6, bytes(boot))
            write_sector(7, bytes(fsinfo))

        fat_sec0 = bytearray(512)
        if ftype == FatType.FAT12:
            fat_sec0[0:3] = bytes([0xF8, 0xFF, 0xFF])
        elif ftype == FatType.FAT16:
            struct.pack_into("<HH", fat_sec0, 0, 0xFFF8, 0xFFFF)
        else:
            struct.pack_into("<III", fat_sec0, 0, 0x0FFFFFF8, 0x0FFFFFFF, 0x0FFFFFFF)

        for f_idx in range(num_fats):
            write_sector(reserved + f_idx * fat_len, bytes(fat_sec0))

        # Write volume label directory entry in root
        vol_sec = bytearray(512)
        vol_sec[0:11] = clean_label
        vol_sec[11] = cls.ATTR_VOLUME_ID
        root_start = reserved + num_fats * fat_len
        write_sector(root_start, bytes(vol_sec))

    # --- Low-level sector / cluster I/O ---
    def _read_logical_sectors(self, log_sec: int, count: int) -> bytes:
        start_512 = self._part_start_512 + log_sec * self._sub_per_log
        return self._volume.read_plain_sectors(start_512, count * self._sub_per_log)

    def _write_logical_sectors(
        self,
        writer: StagedVolumeWriter,
        log_sec: int,
        data: bytes | bytearray,
        priority: SectorWritePriority,
    ) -> None:
        start_512 = self._part_start_512 + log_sec * self._sub_per_log
        total_512 = len(data) // 512
        for i in range(total_512):
            writer.write_sector(start_512 + i, data[i * 512 : (i + 1) * 512], priority)

    def _cluster_to_logical_sector(self, cluster: int) -> int:
        return self._first_data_sec + (cluster - 2) * self._sec_per_clus

    def read_cluster(self, cluster: int) -> bytes:
        return self._read_logical_sectors(self._cluster_to_logical_sector(cluster), self._sec_per_clus)

    def _write_cluster(
        self,
        writer: StagedVolumeWriter,
        cluster: int,
        data: bytes | bytearray,
        priority: SectorWritePriority,
    ) -> None:
        if len(data) < self.cluster_size_bytes:
            buf = bytearray(self.cluster_size_bytes)
            buf[: len(data)] = data
            data = buf
        elif len(data) > self.cluster_size_bytes:
            data = data[: self.cluster_size_bytes]
        self._write_logical_sectors(writer, self._cluster_to_logical_sector(cluster), data, priority)

    # --- FAT table helpers ---
    def _read_fat_table(self, fat_index: int = 0) -> bytearray:
        start = self._reserved_secs + fat_index * self._fat_size_secs
        return bytearray(self._read_logical_sectors(start, self._fat_size_secs))

    def _get_fat_entry(self, fat: bytes | bytearray, cluster: int) -> int:
        if self.fat_type == FatType.FAT12:
            off = cluster + (cluster >> 1)
            if off + 1 >= len(fat):
                return self._eoc_value
            val = fat[off] | (fat[off + 1] << 8)
            return (val >> 4) if (cluster & 1) else (val & 0x0FFF)
        if self.fat_type == FatType.FAT16:
            off = cluster * 2
            if off + 1 >= len(fat):
                return self._eoc_value
            return struct.unpack_from("<H", fat, off)[0]
        off = cluster * 4
        if off + 3 >= len(fat):
            return self._eoc_value
        return struct.unpack_from("<I", fat, off)[0] & 0x0FFFFFFF

    def _set_fat_entry(self, fat: bytearray, cluster: int, value: int) -> None:
        if self.fat_type == FatType.FAT12:
            off = cluster + (cluster >> 1)
            if cluster & 1:
                fat[off] = (fat[off] & 0x0F) | ((value & 0x0F) << 4)
                fat[off + 1] = (value >> 4) & 0xFF
            else:
                fat[off] = value & 0xFF
                fat[off + 1] = (fat[off + 1] & 0xF0) | ((value >> 8) & 0x0F)
        elif self.fat_type == FatType.FAT16:
            struct.pack_into("<H", fat, cluster * 2, value & 0xFFFF)
        else:
            off = cluster * 4
            cur_top = struct.unpack_from("<I", fat, off)[0] & 0xF0000000
            struct.pack_into("<I", fat, off, cur_top | (value & 0x0FFFFFFF))

    def _flush_fat_table(self, writer: StagedVolumeWriter, orig_fat: bytes, new_fat: bytearray) -> None:
        # Write only dirty 512-byte sectors to mirror FAT first, then primary FAT!
        total_512 = len(new_fat) // 512
        dirty_512 = [i for i in range(total_512) if orig_fat[i * 512 : (i + 1) * 512] != new_fat[i * 512 : (i + 1) * 512]]
        if not dirty_512:
            return
        for f_idx in range(self._num_fats - 1, -1, -1):
            prio = SectorWritePriority.PRIMARY_FAT if f_idx == 0 else SectorWritePriority.MIRROR_FAT
            base_512 = self._part_start_512 + (self._reserved_secs + f_idx * self._fat_size_secs) * self._sub_per_log
            for sec_i in dirty_512:
                writer.write_sector(base_512 + sec_i, new_fat[sec_i * 512 : (sec_i + 1) * 512], prio)

    def _get_cluster_chain(self, start_cluster: int, fat: bytes | bytearray | None = None) -> list[int]:
        if start_cluster < 2:
            return []
        if fat is None:
            fat = self._read_fat_table(0)
        chain: list[int] = []
        visited: set[int] = set()
        cur = start_cluster
        max_c = self.total_clusters + 2
        while 2 <= cur < max_c:
            if cur in visited:
                break
            visited.add(cur)
            chain.append(cur)
            nxt = self._get_fat_entry(fat, cur)
            if nxt >= self._eoc_threshold or nxt < 2:
                break
            cur = nxt
        return chain

    def _allocate_clusters(self, fat: bytearray, count: int) -> list[int]:
        if count <= 0:
            return []
        allocated: list[int] = []
        max_c = self.total_clusters + 2
        for c in range(2, max_c):
            if self._get_fat_entry(fat, c) == 0:
                allocated.append(c)
                if len(allocated) == count:
                    break
        if len(allocated) < count:
            raise IOError("พื้นที่ว่างในโวลุ่มไม่เพียงพอ")
        for i, c in enumerate(allocated):
            nxt = allocated[i + 1] if i + 1 < len(allocated) else self._eoc_value
            self._set_fat_entry(fat, c, nxt)
        return allocated

    def _free_cluster_chain(self, fat: bytearray, start_cluster: int) -> None:
        for c in self._get_cluster_chain(start_cluster, fat):
            self._set_fat_entry(fat, c, 0)

    # --- Directory parsing & serialization (VFAT LFN + DOS timestamps) ---
    @staticmethod
    def _encode_dos_datetime(epoch_ms: int) -> tuple[int, int]:
        dt = datetime.datetime.fromtimestamp(max(0, epoch_ms) / 1000.0)
        year = max(1980, min(2107, dt.year))
        dos_date = ((year - 1980) << 9) | (dt.month << 5) | dt.day
        dos_time = (dt.hour << 11) | (dt.minute << 5) | (dt.second // 2)
        return dos_date, dos_time

    @staticmethod
    def _decode_dos_datetime(dos_date: int, dos_time: int) -> int:
        if dos_date == 0:
            return 0
        year = 1980 + ((dos_date >> 9) & 0x7F)
        month = max(1, min(12, (dos_date >> 5) & 0x0F))
        day = max(1, min(31, dos_date & 0x1F))
        hour = min(23, (dos_time >> 11) & 0x1F)
        minute = min(59, (dos_time >> 5) & 0x3F)
        second = min(59, (dos_time & 0x1F) * 2)
        try:
            return int(datetime.datetime(year, month, day, hour, minute, second).timestamp() * 1000)
        except ValueError:
            return 0

    @staticmethod
    def _lfn_checksum(short_11: bytes) -> int:
        s = 0
        for b in short_11:
            s = (((s & 1) << 7) + (s >> 1) + b) & 0xFF
        return s

    def _read_directory_bytes(self, dir_cluster: int) -> tuple[bytearray, list[int]]:
        if dir_cluster == 0 and self.fat_type != FatType.FAT32:
            raw = self._read_logical_sectors(self._first_root_sec, self._root_dir_secs)
            return bytearray(raw), []
        actual_clus = self._root_cluster_32 if dir_cluster == 0 else dir_cluster
        chain = self._get_cluster_chain(actual_clus)
        raw = bytearray()
        for c in chain:
            raw.extend(self.read_cluster(c))
        return raw, chain

    def _write_directory_bytes(
        self,
        writer: StagedVolumeWriter,
        dir_cluster: int,
        dir_bytes: bytearray,
        chain: list[int],
        fat: bytearray,
    ) -> None:
        if dir_cluster == 0 and self.fat_type != FatType.FAT32:
            max_bytes = self._root_dir_secs * self._bytes_per_sec
            if len(dir_bytes) > max_bytes:
                raise IOError("Root directory ของ FAT12/FAT16 เต็มแล้ว กรุณาสร้างโฟลเดอร์ย่อย")
            if len(dir_bytes) < max_bytes:
                dir_bytes.extend(b"\x00" * (max_bytes - len(dir_bytes)))
            self._write_logical_sectors(
                writer, self._first_root_sec, dir_bytes, SectorWritePriority.DIRECTORY_METADATA
            )
            return

        clusters_needed = max(1, (len(dir_bytes) + self.cluster_size_bytes - 1) // self.cluster_size_bytes)
        if clusters_needed > len(chain):
            extra = self._allocate_clusters(fat, clusters_needed - len(chain))
            if chain:
                self._set_fat_entry(fat, chain[-1], extra[0])
            chain = chain + extra

        for i, c in enumerate(chain):
            chunk = dir_bytes[i * self.cluster_size_bytes : (i + 1) * self.cluster_size_bytes]
            self._write_cluster(writer, c, chunk, SectorWritePriority.DIRECTORY_METADATA)

    def _parse_directory_entries(self, raw: bytes | bytearray, dir_path: str) -> list[_DirSlotItem]:
        items: list[_DirSlotItem] = []
        slots = len(raw) // 32
        lfn_parts: dict[int, str] = {}
        lfn_checksum = -1
        lfn_start_slot = -1

        for idx in range(slots):
            off = idx * 32
            first_byte = raw[off]
            if first_byte == 0x00:
                break
            if first_byte == 0xE5:
                lfn_parts.clear()
                lfn_checksum = -1
                lfn_start_slot = -1
                continue

            attr = raw[off + 11]
            if attr == self.ATTR_LONG_NAME:
                order = first_byte & 0x1F
                if first_byte & 0x40:
                    lfn_parts.clear()
                    lfn_checksum = raw[off + 13]
                    lfn_start_slot = idx
                chars: list[int] = []
                for pos in (1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30):
                    code = struct.unpack_from("<H", raw, off + pos)[0]
                    if code == 0x0000 or code == 0xFFFF:
                        break
                    chars.append(code)
                lfn_parts[order] = "".join(chr(ch) for ch in chars)
                continue

            if attr & self.ATTR_VOLUME_ID:
                lfn_parts.clear()
                lfn_checksum = -1
                lfn_start_slot = -1
                continue

            short_11 = bytes(raw[off : off + 11])
            chk = self._lfn_checksum(short_11)
            if lfn_parts and lfn_checksum == chk and lfn_start_slot >= 0:
                name = "".join(lfn_parts[k] for k in sorted(lfn_parts.keys())).strip("\x00")
                start_slot = lfn_start_slot
                slot_count = idx - lfn_start_slot + 1
            else:
                base = short_11[:8].decode("latin1").rstrip(" ")
                ext = short_11[8:11].decode("latin1").rstrip(" ")
                nt_flags = raw[off + 12]
                if nt_flags & 0x08:
                    base = base.lower()
                if nt_flags & 0x10:
                    ext = ext.lower()
                name = f"{base}.{ext}" if ext else base
                start_slot = idx
                slot_count = 1

            lfn_parts.clear()
            lfn_checksum = -1
            lfn_start_slot = -1

            if name in (".", "..") or not name:
                continue

            is_dir = bool(attr & self.ATTR_DIRECTORY)
            hi_clus = struct.unpack_from("<H", raw, off + 20)[0] if self.fat_type == FatType.FAT32 else 0
            lo_clus = struct.unpack_from("<H", raw, off + 26)[0]
            first_clus = (hi_clus << 16) | lo_clus
            size_bytes = 0 if is_dir else struct.unpack_from("<I", raw, off + 28)[0]

            crt_time = struct.unpack_from("<H", raw, off + 14)[0]
            crt_date = struct.unpack_from("<H", raw, off + 16)[0]
            mod_time = struct.unpack_from("<H", raw, off + 22)[0]
            mod_date = struct.unpack_from("<H", raw, off + 24)[0]
            mod_ms = self._decode_dos_datetime(mod_date, mod_time)
            crt_ms = self._decode_dos_datetime(crt_date, crt_time) if crt_date != 0 else mod_ms

            full_path = f"/{name}" if dir_path == "/" else f"{dir_path}/{name}"
            entry = VaultFileEntry(
                name=name,
                path=full_path,
                is_directory=is_dir,
                size_bytes=size_bytes,
                first_cluster=first_clus,
                last_modified_epoch_ms=mod_ms,
                created_epoch_ms=crt_ms,
            )
            items.append(_DirSlotItem(entry, start_slot, slot_count, short_11, attr))
        return items

    @staticmethod
    def _generate_short_name(name: str, existing_short_names: set[bytes]) -> bytes:
        clean = name.upper()
        dot = clean.rfind(".")
        if dot > 0:
            stem_raw, ext_raw = clean[:dot], clean[dot + 1 :]
        else:
            stem_raw, ext_raw = clean, ""
        stem = re.sub(r"[^A-Z0-9_$%'-]", "", stem_raw) or "FILE"
        ext = re.sub(r"[^A-Z0-9_$%'-]", "", ext_raw)[:3].ljust(3, " ")

        for n in range(1, 10000):
            suffix = f"~{n}"
            base = (stem[: 8 - len(suffix)] + suffix).ljust(8, " ")
            cand = (base + ext).encode("ascii")
            if cand not in existing_short_names:
                return cand
        raise IOError("ไม่สามารถสร้างชื่อสั้น 8.3 ที่ไม่ซ้ำได้")

    def _build_entry_slots(
        self,
        name: str,
        short_11: bytes,
        attributes: int,
        first_cluster: int,
        size_bytes: int,
        last_modified_epoch_ms: int,
        created_epoch_ms: int,
    ) -> bytearray:
        utf16 = [ord(ch) for ch in name]
        lfn_count = (len(utf16) + 12) // 13
        chk = self._lfn_checksum(short_11)
        out = bytearray((lfn_count + 1) * 32)

        for idx in range(lfn_count):
            seq = lfn_count - idx
            slot_off = idx * 32
            out[slot_off] = seq | (0x40 if idx == 0 else 0)
            out[slot_off + 11] = self.ATTR_LONG_NAME
            out[slot_off + 12] = 0
            out[slot_off + 13] = chk
            out[slot_off + 26] = 0
            out[slot_off + 27] = 0

            char_base = (seq - 1) * 13
            positions = (1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
            for j, pos in enumerate(positions):
                c_idx = char_base + j
                if c_idx < len(utf16):
                    code = utf16[c_idx]
                elif c_idx == len(utf16):
                    code = 0x0000
                else:
                    code = 0xFFFF
                struct.pack_into("<H", out, slot_off + pos, code)

        s_off = lfn_count * 32
        out[s_off : s_off + 11] = short_11
        out[s_off + 11] = attributes
        out[s_off + 12] = 0
        out[s_off + 13] = 0

        crt_date, crt_time = self._encode_dos_datetime(created_epoch_ms)
        mod_date, mod_time = self._encode_dos_datetime(last_modified_epoch_ms)
        struct.pack_into("<H", out, s_off + 14, crt_time)
        struct.pack_into("<H", out, s_off + 16, crt_date)
        struct.pack_into("<H", out, s_off + 18, mod_date)
        if self.fat_type == FatType.FAT32:
            struct.pack_into("<H", out, s_off + 20, (first_cluster >> 16) & 0xFFFF)
        struct.pack_into("<H", out, s_off + 22, mod_time)
        struct.pack_into("<H", out, s_off + 24, mod_date)
        struct.pack_into("<H", out, s_off + 26, first_cluster & 0xFFFF)
        struct.pack_into("<I", out, s_off + 28, size_bytes & 0xFFFFFFFF)
        return out

    def _insert_slots(self, dir_bytes: bytearray, new_slots: bytearray) -> None:
        needed = len(new_slots) // 32
        total = len(dir_bytes) // 32
        run_start = -1
        run_len = 0
        for i in range(total):
            b0 = dir_bytes[i * 32]
            if b0 in (0x00, 0xE5):
                if run_start < 0:
                    run_start = i
                run_len += 1
                if run_len >= needed:
                    dir_bytes[run_start * 32 : (run_start + needed) * 32] = new_slots
                    return
            else:
                run_start = -1
                run_len = 0

        # Extend directory by full cluster(s)
        extra_clusters = (needed * 32 + self.cluster_size_bytes - 1) // self.cluster_size_bytes
        insert_pos = total
        dir_bytes.extend(b"\x00" * (extra_clusters * self.cluster_size_bytes))
        dir_bytes[insert_pos * 32 : (insert_pos + needed) * 32] = new_slots

    def _resolve_dir_cluster(self, norm_path: str) -> int:
        if norm_path == "/":
            return 0 if self.fat_type != FatType.FAT32 else self._root_cluster_32
        cur = 0 if self.fat_type != FatType.FAT32 else self._root_cluster_32
        cur_path = "/"
        for seg in norm_path.strip("/").split("/"):
            raw, _ = self._read_directory_bytes(cur)
            items = self._parse_directory_entries(raw, cur_path)
            found = next((it for it in items if it.entry.name.lower() == seg.lower()), None)
            if found is None or not found.entry.is_directory:
                raise IOError(f"ไม่พบโฟลเดอร์: {norm_path}")
            cur = found.entry.first_cluster
            cur_path = found.entry.path
        return cur

    def _locate_item(self, norm_path: str) -> tuple[int, _DirSlotItem] | None:
        if norm_path == "/":
            return None
        parent = parent_path_of(norm_path)
        name = file_name_of(norm_path)
        p_clus = self._resolve_dir_cluster(parent)
        raw, _ = self._read_directory_bytes(p_clus)
        for it in self._parse_directory_entries(raw, parent):
            if it.entry.name.lower() == name.lower():
                return p_clus, it
        return None

    # --- Public VaultFileSystem API ---
    def list_directory(self, path: str = "/") -> list[VaultFileEntry]:
        with self._lock:
            norm = normalize_vault_path(path)
            clus = self._resolve_dir_cluster(norm)
            raw, _ = self._read_directory_bytes(clus)
            entries = [it.entry for it in self._parse_directory_entries(raw, norm)]
            entries.sort(key=lambda e: (not e.is_directory, e.name.lower()))
            return entries

    def read_file(self, path: str) -> bytes:
        with self._lock:
            norm = normalize_vault_path(path)
            loc = self._locate_item(norm)
            if loc is None:
                raise IOError(f"ไม่พบไฟล์: {norm}")
            _, item = loc
            if item.entry.is_directory:
                raise IOError(f"{norm} เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
            if item.entry.size_bytes == 0 or item.entry.first_cluster < 2:
                return b""
            chain = self._get_cluster_chain(item.entry.first_cluster)
            out = bytearray()
            remaining = item.entry.size_bytes
            for c in chain:
                chunk = self.read_cluster(c)
                take = min(remaining, len(chunk))
                out.extend(chunk[:take])
                remaining -= take
                if remaining <= 0:
                    break
            return bytes(out)

    def open_file_reader(self, path: str) -> VaultFileReader:
        with self._lock:
            norm = normalize_vault_path(path)
            loc = self._locate_item(norm)
            if loc is None:
                raise IOError(f"ไม่พบไฟล์: {norm}")
            _, item = loc
            if item.entry.is_directory:
                raise IOError(f"{norm} เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
            chain = (
                self._get_cluster_chain(item.entry.first_cluster)
                if item.entry.size_bytes > 0 and item.entry.first_cluster >= 2
                else []
            )
            return _FatFileReader(self, chain, item.entry.size_bytes)

    def write_file(
        self,
        path: str,
        content: bytes,
        last_modified_epoch_ms: int | None = None,
        created_epoch_ms: int | None = None,
    ) -> None:
        with self._lock:
            norm = normalize_vault_path(path)
            if norm == "/":
                raise ValueError("ไม่สามารถเขียนไฟล์ทับ Root directory ได้")
            parent = parent_path_of(norm)
            name = file_name_of(norm)
            now_ms = int(time.time() * 1000)
            mod_ms = last_modified_epoch_ms if (last_modified_epoch_ms and last_modified_epoch_ms > 0) else now_ms
            crt_ms = created_epoch_ms if (created_epoch_ms and created_epoch_ms > 0) else mod_ms

            def txn(writer: StagedVolumeWriter) -> None:
                p_clus = self._resolve_dir_cluster(parent)
                orig_fat = bytes(self._read_fat_table(0))
                fat = bytearray(orig_fat)
                dir_bytes, dir_chain = self._read_directory_bytes(p_clus)
                items = self._parse_directory_entries(dir_bytes, parent)

                existing = next((it for it in items if it.entry.name.lower() == name.lower()), None)
                if existing is not None:
                    if existing.entry.is_directory:
                        raise IOError(f"มีโฟลเดอร์ชื่อ '{name}' อยู่แล้ว")
                    if existing.entry.first_cluster >= 2:
                        self._free_cluster_chain(fat, existing.entry.first_cluster)
                    for s in range(existing.start_slot, existing.start_slot + existing.slot_count):
                        dir_bytes[s * 32] = 0xE5

                first_clus = 0
                if content:
                    n_clus = (len(content) + self.cluster_size_bytes - 1) // self.cluster_size_bytes
                    chain = self._allocate_clusters(fat, n_clus)
                    first_clus = chain[0]
                    for i, c in enumerate(chain):
                        chunk = content[i * self.cluster_size_bytes : (i + 1) * self.cluster_size_bytes]
                        self._write_cluster(writer, c, chunk, SectorWritePriority.DATA_CLUSTER)

                existing_shorts = {it.short_name_11 for it in items if it is not existing}
                short_11 = self._generate_short_name(name, existing_shorts)
                new_slots = self._build_entry_slots(
                    name=name,
                    short_11=short_11,
                    attributes=self.ATTR_ARCHIVE,
                    first_cluster=first_clus,
                    size_bytes=len(content),
                    last_modified_epoch_ms=mod_ms,
                    created_epoch_ms=crt_ms,
                )
                self._insert_slots(dir_bytes, new_slots)
                self._write_directory_bytes(writer, p_clus, dir_bytes, dir_chain, fat)
                self._flush_fat_table(writer, orig_fat, fat)

            self._volume.execute_atomic_write(f"Write:{name}", txn)

    def create_directory(self, path: str) -> None:
        with self._lock:
            norm = normalize_vault_path(path)
            if norm == "/":
                return
            parent = parent_path_of(norm)
            name = file_name_of(norm)
            now_ms = int(time.time() * 1000)

            def txn(writer: StagedVolumeWriter) -> None:
                p_clus = self._resolve_dir_cluster(parent)
                orig_fat = bytes(self._read_fat_table(0))
                fat = bytearray(orig_fat)
                dir_bytes, dir_chain = self._read_directory_bytes(p_clus)
                items = self._parse_directory_entries(dir_bytes, parent)
                if any(it.entry.name.lower() == name.lower() for it in items):
                    raise IOError(f"มีไฟล์หรือโฟลเดอร์ชื่อ '{name}' อยู่แล้ว")

                new_clus = self._allocate_clusters(fat, 1)[0]
                dot_buf = bytearray(self.cluster_size_bytes)
                d_date, d_time = self._encode_dos_datetime(now_ms)

                # "." entry
                dot_buf[0:11] = b".          "
                dot_buf[11] = self.ATTR_DIRECTORY
                struct.pack_into("<HHH", dot_buf, 14, d_time, d_date, d_date)
                if self.fat_type == FatType.FAT32:
                    struct.pack_into("<H", dot_buf, 20, (new_clus >> 16) & 0xFFFF)
                struct.pack_into("<HHH", dot_buf, 22, d_time, d_date, new_clus & 0xFFFF)

                # ".." entry
                parent_dot_clus = 0 if parent == "/" else p_clus
                dot_buf[32:43] = b"..         "
                dot_buf[43] = self.ATTR_DIRECTORY
                struct.pack_into("<HHH", dot_buf, 46, d_time, d_date, d_date)
                if self.fat_type == FatType.FAT32:
                    struct.pack_into("<H", dot_buf, 52, (parent_dot_clus >> 16) & 0xFFFF)
                struct.pack_into("<HHH", dot_buf, 54, d_time, d_date, parent_dot_clus & 0xFFFF)

                self._write_cluster(writer, new_clus, dot_buf, SectorWritePriority.DATA_CLUSTER)

                existing_shorts = {it.short_name_11 for it in items}
                short_11 = self._generate_short_name(name, existing_shorts)
                new_slots = self._build_entry_slots(
                    name=name,
                    short_11=short_11,
                    attributes=self.ATTR_DIRECTORY,
                    first_cluster=new_clus,
                    size_bytes=0,
                    last_modified_epoch_ms=now_ms,
                    created_epoch_ms=now_ms,
                )
                self._insert_slots(dir_bytes, new_slots)
                self._write_directory_bytes(writer, p_clus, dir_bytes, dir_chain, fat)
                self._flush_fat_table(writer, orig_fat, fat)

            self._volume.execute_atomic_write(f"MkDir:{name}", txn)

    def delete(self, path: str) -> None:
        with self._lock:
            norm = normalize_vault_path(path)
            if norm == "/":
                raise ValueError("ไม่สามารถลบ Root directory ได้")
            parent = parent_path_of(norm)
            name = file_name_of(norm)

            def txn(writer: StagedVolumeWriter) -> None:
                p_clus = self._resolve_dir_cluster(parent)
                orig_fat = bytes(self._read_fat_table(0))
                fat = bytearray(orig_fat)
                dir_bytes, dir_chain = self._read_directory_bytes(p_clus)
                items = self._parse_directory_entries(dir_bytes, parent)
                target = next((it for it in items if it.entry.name.lower() == name.lower()), None)
                if target is None:
                    raise IOError(f"ไม่พบรายการ: {norm}")

                def free_recursive(item: _DirSlotItem) -> None:
                    if item.entry.is_directory and item.entry.first_cluster >= 2:
                        sub_raw, _ = self._read_directory_bytes(item.entry.first_cluster)
                        for child in self._parse_directory_entries(sub_raw, item.entry.path):
                            free_recursive(child)
                    if item.entry.first_cluster >= 2:
                        self._free_cluster_chain(fat, item.entry.first_cluster)

                free_recursive(target)
                for s in range(target.start_slot, target.start_slot + target.slot_count):
                    dir_bytes[s * 32] = 0xE5
                self._write_directory_bytes(writer, p_clus, dir_bytes, dir_chain, fat)
                self._flush_fat_table(writer, orig_fat, fat)

            self._volume.execute_atomic_write(f"Delete:{name}", txn)

    def move(self, source_path: str, target_dir_path: str) -> None:
        with self._lock:
            src_norm = normalize_vault_path(source_path)
            dst_norm = normalize_vault_path(target_dir_path)
            if src_norm == "/":
                raise ValueError("ไม่สามารถย้าย Root directory ได้")
            src_parent = parent_path_of(src_norm)
            item_name = file_name_of(src_norm)
            if src_parent.lower() == dst_norm.lower():
                return
            if dst_norm.lower() == src_norm.lower() or dst_norm.lower().startswith(src_norm.lower() + "/"):
                raise IOError(f"ไม่สามารถย้ายโฟลเดอร์ '{item_name}' เข้าไปในตัวมันเองได้")

            def txn(writer: StagedVolumeWriter) -> None:
                src_p_clus = self._resolve_dir_cluster(src_parent)
                dst_p_clus = self._resolve_dir_cluster(dst_norm)
                orig_fat = bytes(self._read_fat_table(0))
                fat = bytearray(orig_fat)

                src_bytes, src_chain = self._read_directory_bytes(src_p_clus)
                src_items = self._parse_directory_entries(src_bytes, src_parent)
                target = next((it for it in src_items if it.entry.name.lower() == item_name.lower()), None)
                if target is None:
                    raise IOError(f"ไม่พบรายการ: {src_norm}")

                dst_bytes, dst_chain = self._read_directory_bytes(dst_p_clus)
                dst_items = self._parse_directory_entries(dst_bytes, dst_norm)
                if any(it.entry.name.lower() == item_name.lower() for it in dst_items):
                    raise IOError(f"มีรายการชื่อ '{item_name}' อยู่ในโฟลเดอร์ปลายทางแล้ว")

                existing_shorts = {it.short_name_11 for it in dst_items}
                short_11 = self._generate_short_name(target.entry.name, existing_shorts)
                new_slots = self._build_entry_slots(
                    name=target.entry.name,
                    short_11=short_11,
                    attributes=target.attributes,
                    first_cluster=target.entry.first_cluster,
                    size_bytes=target.entry.size_bytes,
                    last_modified_epoch_ms=target.entry.last_modified_epoch_ms,
                    created_epoch_ms=target.entry.created_epoch_ms,
                )
                self._insert_slots(dst_bytes, new_slots)
                self._write_directory_bytes(writer, dst_p_clus, dst_bytes, dst_chain, fat)

                for s in range(target.start_slot, target.start_slot + target.slot_count):
                    src_bytes[s * 32] = 0xE5
                self._write_directory_bytes(writer, src_p_clus, src_bytes, src_chain, fat)

                # Update ".." cluster pointer inside moved directory
                if target.entry.is_directory and target.entry.first_cluster >= 2:
                    moved_clus = bytearray(self.read_cluster(target.entry.first_cluster))
                    if moved_clus[32:34] == b"..":
                        dotdot_clus = 0 if dst_norm == "/" else dst_p_clus
                        if self.fat_type == FatType.FAT32:
                            struct.pack_into("<H", moved_clus, 32 + 20, (dotdot_clus >> 16) & 0xFFFF)
                        struct.pack_into("<H", moved_clus, 32 + 26, dotdot_clus & 0xFFFF)
                        self._write_cluster(
                            writer, target.entry.first_cluster, moved_clus, SectorWritePriority.DIRECTORY_METADATA
                        )

                self._flush_fat_table(writer, orig_fat, fat)

            self._volume.execute_atomic_write(f"Move:{item_name}", txn)

    def rename(self, source_path: str, new_name: str) -> str:
        with self._lock:
            src_norm = normalize_vault_path(source_path)
            if src_norm == "/":
                raise ValueError("ไม่สามารถเปลี่ยนชื่อ Root directory ได้")
            cleaned = new_name.strip()
            if not cleaned or cleaned in (".", "..") or re.search(r'[/\\:*?"<>|\x00-\x1f]', cleaned):
                raise ValueError("ชื่อไฟล์/โฟลเดอร์ไม่ถูกต้องหรือมีอักขระต้องห้าม")
            parent = parent_path_of(src_norm)
            old_name = file_name_of(src_norm)
            if old_name == cleaned:
                return src_norm
            new_path = f"/{cleaned}" if parent == "/" else f"{parent}/{cleaned}"

            def txn(writer: StagedVolumeWriter) -> None:
                p_clus = self._resolve_dir_cluster(parent)
                orig_fat = bytes(self._read_fat_table(0))
                fat = bytearray(orig_fat)
                dir_bytes, dir_chain = self._read_directory_bytes(p_clus)
                items = self._parse_directory_entries(dir_bytes, parent)

                target = next((it for it in items if it.entry.name.lower() == old_name.lower()), None)
                if target is None:
                    raise IOError(f"ไม่พบรายการ: {src_norm}")
                conflict = next(
                    (it for it in items if it is not target and it.entry.name.lower() == cleaned.lower()), None
                )
                if conflict is not None:
                    raise IOError(f"มีไฟล์หรือโฟลเดอร์ชื่อ '{cleaned}' อยู่แล้ว")

                for s in range(target.start_slot, target.start_slot + target.slot_count):
                    dir_bytes[s * 32] = 0xE5

                existing_shorts = {it.short_name_11 for it in items if it is not target}
                short_11 = self._generate_short_name(cleaned, existing_shorts)
                new_slots = self._build_entry_slots(
                    name=cleaned,
                    short_11=short_11,
                    attributes=target.attributes,
                    first_cluster=target.entry.first_cluster,
                    size_bytes=target.entry.size_bytes,
                    last_modified_epoch_ms=target.entry.last_modified_epoch_ms,
                    created_epoch_ms=target.entry.created_epoch_ms,
                )
                self._insert_slots(dir_bytes, new_slots)
                self._write_directory_bytes(writer, p_clus, dir_bytes, dir_chain, fat)
                self._flush_fat_table(writer, orig_fat, fat)

            self._volume.execute_atomic_write(f"Rename:{cleaned}", txn)
            return new_path

    def inspect_integrity(self) -> VaultIntegrityReport:
        with self._lock:
            issues: list[str] = []
            fat0 = self._read_fat_table(0)
            mirrors_match = True
            if self._num_fats >= 2:
                fat1 = self._read_fat_table(1)
                mirrors_match = fat0 == fat1
                if not mirrors_match:
                    issues.append("ตาราง FAT1 และ FAT2 ไม่ตรงกัน")

            referenced: dict[int, str] = {}
            cross_links = 0
            total_files = 0
            total_dirs = 0

            def claim_chain(start_c: int, label: str) -> None:
                nonlocal cross_links
                if start_c < 2:
                    return
                for c in self._get_cluster_chain(start_c, fat0):
                    if c in referenced:
                        cross_links += 1
                        issues.append(f"Cross-linked cluster #{c}: {referenced[c]} & {label}")
                    else:
                        referenced[c] = label

            if self.fat_type == FatType.FAT32:
                claim_chain(self._root_cluster_32, "/")

            visited_dirs: set[int] = set()

            def walk(dir_clus: int, dir_path: str) -> None:
                nonlocal total_files, total_dirs
                if dir_clus != 0 and dir_clus in visited_dirs:
                    return
                if dir_clus != 0:
                    visited_dirs.add(dir_clus)
                raw, _ = self._read_directory_bytes(dir_clus)
                for it in self._parse_directory_entries(raw, dir_path):
                    claim_chain(it.entry.first_cluster, it.entry.path)
                    if it.entry.is_directory:
                        total_dirs += 1
                        if it.entry.first_cluster >= 2:
                            walk(it.entry.first_cluster, it.entry.path)
                    else:
                        total_files += 1

            walk(0 if self.fat_type != FatType.FAT32 else self._root_cluster_32, "/")

            used_clusters = 0
            orphan_clusters = 0
            for c in range(2, self.total_clusters + 2):
                val = self._get_fat_entry(fat0, c)
                if val != 0:
                    used_clusters += 1
                    if c not in referenced:
                        orphan_clusters += 1

            if orphan_clusters > 0:
                issues.append(f"พบ Orphan clusters จำนวน {orphan_clusters} คลัสเตอร์")

            healthy = mirrors_match and cross_links == 0 and orphan_clusters == 0
            return VaultIntegrityReport(
                fs_kind=self.fs_kind,
                is_healthy=healthy,
                fat_mirrors_match=mirrors_match,
                total_files=total_files,
                total_directories=total_dirs,
                used_clusters=used_clusters,
                total_clusters=self.total_clusters,
                cluster_size_bytes=self.cluster_size_bytes,
                cross_linked_clusters=cross_links,
                orphan_clusters=orphan_clusters,
                issues=issues,
            )

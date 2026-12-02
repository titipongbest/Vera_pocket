from __future__ import annotations

import datetime
import re
import struct
import threading
import time
from dataclasses import dataclass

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


@dataclass
class _BitmapMeta:
    first_cluster: int
    byte_length: int
    no_fat_chain: bool


@dataclass
class _ExFatSlotItem:
    entry: VaultFileEntry
    start_slot: int
    slot_count: int
    no_fat_chain: bool


class _ExFatFileReader(VaultFileReader):
    def __init__(
        self,
        fs: ExFatFileSystem,
        first_cluster: int,
        contiguous: bool,
        chain: list[int],
        size_bytes: int,
    ) -> None:
        self._fs = fs
        self._first_cluster = first_cluster
        self._contiguous = contiguous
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
        clus_size = self._fs.cluster_size_bytes
        out = bytearray()
        pos = offset
        remaining = to_read
        while remaining > 0:
            clus_idx = pos // clus_size
            in_clus = pos % clus_size
            if self._contiguous:
                clus_no = self._first_cluster + clus_idx
            else:
                if clus_idx >= len(self._chain):
                    break
                clus_no = self._chain[clus_idx]
            clus_bytes = self._fs.read_cluster(clus_no)
            take = min(remaining, clus_size - in_clus)
            out.extend(clus_bytes[in_clus : in_clus + take])
            pos += take
            remaining -= take
        return bytes(out)

    def close(self) -> None:
        self._closed = True


class ExFatFileSystem(VaultFileSystem):
    """
    User-space Microsoft exFAT File System driver matching VeraPocket Android ExFatFileSystem.
    Supports > 4 GB VeraCrypt containers formatted as exFAT, UTF-16LE Thai/Unicode names,
    Allocation Bitmap management, preserved Created + Modified timestamps, and O(1) rename/move.
    """

    ENTRY_BITMAP = 0x81
    ENTRY_UPCASE = 0x82
    ENTRY_VOLUME_LABEL = 0x83
    ENTRY_FILE = 0x85
    ENTRY_STREAM_EXT = 0xC0
    ENTRY_FILE_NAME = 0xC1

    ATTR_DIRECTORY = 0x0010
    ATTR_ARCHIVE = 0x0020
    FLAG_ALLOC_POSSIBLE = 0x01
    FLAG_NO_FAT_CHAIN = 0x02

    def __init__(
        self,
        volume: GuardedVeraCryptVolume,
        partition_start_sector_512: int,
        bytes_per_logical_sector: int,
        logical_sectors_per_cluster: int,
        fat_offset_log_sec: int,
        fat_length_log_sec: int,
        cluster_heap_offset_log_sec: int,
        total_clusters: int,
        root_dir_cluster: int,
    ) -> None:
        self._volume = volume
        self._part_start_512 = partition_start_sector_512
        self._bytes_per_sec = bytes_per_logical_sector
        self._sec_per_clus = logical_sectors_per_cluster
        self._fat_offset = fat_offset_log_sec
        self._fat_length = fat_length_log_sec
        self._heap_offset = cluster_heap_offset_log_sec
        self.total_clusters = total_clusters
        self._root_cluster = root_dir_cluster
        self._sub_per_log = bytes_per_logical_sector // 512
        self.cluster_size_bytes = bytes_per_logical_sector * logical_sectors_per_cluster
        self._lock = threading.RLock()
        self._label = "EXFAT_VAULT"
        self._bitmap_meta: _BitmapMeta | None = None
        self._scan_root_metadata()

    @property
    def fs_kind(self) -> FileSystemKind:
        return FileSystemKind.EXFAT

    @property
    def volume_label(self) -> str:
        return self._label

    @staticmethod
    def looks_like_exfat_boot_sector(sec: bytes) -> bool:
        if len(sec) < 512 or sec[510] != 0x55 or sec[511] != 0xAA:
            return False
        if sec[3:11] != b"EXFAT   ":
            return False
        bps_shift = sec[108]
        spc_shift = sec[109]
        return 9 <= bps_shift <= 12 and (bps_shift + spc_shift) <= 25

    @classmethod
    def mount_at(
        cls, volume: GuardedVeraCryptVolume, partition_start_sector_512: int, boot_sector: bytes
    ) -> ExFatFileSystem:
        bps = 1 << boot_sector[108]
        spc = 1 << boot_sector[109]
        fat_off = struct.unpack_from("<I", boot_sector, 80)[0]
        fat_len = struct.unpack_from("<I", boot_sector, 84)[0]
        heap_off = struct.unpack_from("<I", boot_sector, 88)[0]
        cluster_cnt = struct.unpack_from("<I", boot_sector, 92)[0]
        root_clus = struct.unpack_from("<I", boot_sector, 96)[0]
        if cluster_cnt <= 0 or root_clus < 2:
            raise IOError("โครงสร้าง Boot Sector ของ exFAT ไม่สมบูรณ์")
        return cls(
            volume=volume,
            partition_start_sector_512=partition_start_sector_512,
            bytes_per_logical_sector=bps,
            logical_sectors_per_cluster=spc,
            fat_offset_log_sec=fat_off,
            fat_length_log_sec=fat_len,
            cluster_heap_offset_log_sec=heap_off,
            total_clusters=cluster_cnt,
            root_dir_cluster=root_clus,
        )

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
        for i in range(len(data) // 512):
            writer.write_sector(start_512 + i, data[i * 512 : (i + 1) * 512], priority)

    def _cluster_to_log_sec(self, cluster: int) -> int:
        return self._heap_offset + (cluster - 2) * self._sec_per_clus

    def read_cluster(self, cluster: int) -> bytes:
        return self._read_logical_sectors(self._cluster_to_log_sec(cluster), self._sec_per_clus)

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
        self._write_logical_sectors(writer, self._cluster_to_log_sec(cluster), data, priority)

    def _read_fat_entry(self, cluster: int) -> int:
        byte_off = cluster * 4
        log_sec = self._fat_offset + (byte_off // self._bytes_per_sec)
        in_sec = byte_off % self._bytes_per_sec
        sec = self._read_logical_sectors(log_sec, 1)
        return struct.unpack_from("<I", sec, in_sec)[0]

    def _write_fat_entry(self, writer: StagedVolumeWriter, cluster: int, value: int) -> None:
        byte_off = cluster * 4
        log_sec = self._fat_offset + (byte_off // self._bytes_per_sec)
        in_sec = byte_off % self._bytes_per_sec
        sec = bytearray(self._read_logical_sectors(log_sec, 1))
        struct.pack_into("<I", sec, in_sec, value & 0xFFFFFFFF)
        self._write_logical_sectors(writer, log_sec, sec, SectorWritePriority.PRIMARY_FAT)

    def _get_fat_chain(self, start_cluster: int) -> list[int]:
        if start_cluster < 2:
            return []
        chain: list[int] = []
        visited: set[int] = set()
        cur = start_cluster
        max_c = self.total_clusters + 2
        while 2 <= cur < max_c:
            if cur in visited:
                break
            visited.add(cur)
            chain.append(cur)
            nxt = self._read_fat_entry(cur)
            if nxt >= 0xFFFFFFF8 or nxt < 2:
                break
            cur = nxt
        return chain

    def _read_stream_bytes(self, start_cluster: int, no_fat_chain: bool, max_bytes: int | None) -> bytearray:
        if start_cluster < 2:
            return bytearray()
        if no_fat_chain:
            if max_bytes is None:
                return bytearray(self.read_cluster(start_cluster))
            n_clus = max(1, (max_bytes + self.cluster_size_bytes - 1) // self.cluster_size_bytes)
            out = bytearray()
            for i in range(n_clus):
                out.extend(self.read_cluster(start_cluster + i))
            return out[:max_bytes]
        chain = self._get_fat_chain(start_cluster)
        out = bytearray()
        for c in chain:
            out.extend(self.read_cluster(c))
            if max_bytes is not None and len(out) >= max_bytes:
                break
        return out[:max_bytes] if max_bytes is not None else out

    def _scan_root_metadata(self) -> None:
        raw = self._read_stream_bytes(self._root_cluster, False, None)
        for i in range(len(raw) // 32):
            off = i * 32
            etype = raw[off]
            if etype == 0x00:
                break
            if etype == self.ENTRY_VOLUME_LABEL:
                cnt = min(11, raw[off + 1])
                if cnt > 0:
                    lbl = raw[off + 2 : off + 2 + cnt * 2].decode("utf-16-le", errors="ignore").strip()
                    if lbl:
                        self._label = lbl
            elif etype == self.ENTRY_BITMAP:
                if (raw[off + 1] & 0x01) == 0:
                    first_c = struct.unpack_from("<I", raw, off + 20)[0]
                    data_len = struct.unpack_from("<Q", raw, off + 24)[0]
                    if first_c >= 2 and data_len > 0:
                        self._bitmap_meta = _BitmapMeta(first_c, data_len, True)

    @staticmethod
    def _decode_exfat_ts(ts: int) -> int:
        if ts == 0:
            return 0
        sec = min(59, (ts & 0x1F) * 2)
        minute = min(59, (ts >> 5) & 0x3F)
        hour = min(23, (ts >> 11) & 0x1F)
        day = max(1, min(31, (ts >> 16) & 0x1F))
        month = max(1, min(12, (ts >> 21) & 0x0F))
        year = 1980 + ((ts >> 25) & 0x7F)
        try:
            return int(datetime.datetime(year, month, day, hour, minute, sec).timestamp() * 1000)
        except ValueError:
            return 0

    @staticmethod
    def _encode_exfat_ts(epoch_ms: int) -> int:
        dt = datetime.datetime.fromtimestamp(max(0, epoch_ms) / 1000.0)
        year = max(1980, min(2107, dt.year))
        return (
            ((year - 1980) << 25)
            | (dt.month << 21)
            | (dt.day << 16)
            | (dt.hour << 11)
            | (dt.minute << 5)
            | (dt.second // 2)
        )

    @staticmethod
    def _name_hash(name: str) -> int:
        up = name.upper().encode("utf-16-le")
        h = 0
        for b in up:
            h = ((((h & 1) << 15) | (h >> 1)) + b) & 0xFFFF
        return h

    @staticmethod
    def _entry_set_checksum(entry_set: bytearray) -> int:
        s = 0
        for idx, b in enumerate(entry_set):
            if idx in (2, 3):
                continue
            s = ((((s & 1) << 15) | (s >> 1)) + b) & 0xFFFF
        return s

    def _parse_directory(self, raw: bytes | bytearray, dir_path: str) -> list[_ExFatSlotItem]:
        items: list[_ExFatSlotItem] = []
        slots = len(raw) // 32
        i = 0
        while i < slots:
            off = i * 32
            etype = raw[off]
            if etype == 0x00:
                break
            if etype != self.ENTRY_FILE:
                i += 1
                continue
            sec_count = raw[off + 1]
            if sec_count < 2 or i + sec_count >= slots:
                i += 1
                continue
            attrs = struct.unpack_from("<H", raw, off + 4)[0]
            crt_ts = struct.unpack_from("<I", raw, off + 8)[0]
            mod_ts = struct.unpack_from("<I", raw, off + 12)[0]
            mod_ms = self._decode_exfat_ts(mod_ts)
            crt_ms = self._decode_exfat_ts(crt_ts) if crt_ts != 0 else mod_ms

            stream_off = (i + 1) * 32
            if raw[stream_off] != self.ENTRY_STREAM_EXT:
                i += 1
                continue
            sec_flags = raw[stream_off + 1]
            no_fat_chain = bool(sec_flags & self.FLAG_NO_FAT_CHAIN)
            name_len = raw[stream_off + 3]
            first_clus = struct.unpack_from("<I", raw, stream_off + 20)[0]
            data_len = struct.unpack_from("<Q", raw, stream_off + 24)[0]

            name_bytes = bytearray()
            for s in range(2, sec_count + 1):
                f_off = (i + s) * 32
                if raw[f_off] == self.ENTRY_FILE_NAME:
                    name_bytes.extend(raw[f_off + 2 : f_off + 32])
            name = name_bytes[: name_len * 2].decode("utf-16-le", errors="replace")
            if name:
                is_dir = bool(attrs & self.ATTR_DIRECTORY)
                full_path = f"/{name}" if dir_path == "/" else f"{dir_path}/{name}"
                items.append(
                    _ExFatSlotItem(
                        entry=VaultFileEntry(
                            name=name,
                            path=full_path,
                            is_directory=is_dir,
                            size_bytes=0 if is_dir else data_len,
                            first_cluster=first_clus,
                            last_modified_epoch_ms=mod_ms,
                            created_epoch_ms=crt_ms,
                        ),
                        start_slot=i,
                        slot_count=sec_count + 1,
                        no_fat_chain=no_fat_chain,
                    )
                )
            i += sec_count + 1
        return items

    def _build_entry_set(
        self,
        name: str,
        is_directory: bool,
        first_cluster: int,
        size_bytes: int,
        no_fat_chain: bool,
        last_modified_epoch_ms: int,
        created_epoch_ms: int,
    ) -> bytearray:
        name_u16 = name.encode("utf-16-le")
        name_chars = len(name)
        name_entries = max(1, (name_chars + 14) // 15)
        sec_count = 1 + name_entries
        buf = bytearray((1 + sec_count) * 32)

        # File entry (0x85)
        buf[0] = self.ENTRY_FILE
        buf[1] = sec_count
        struct.pack_into("<H", buf, 4, self.ATTR_DIRECTORY if is_directory else self.ATTR_ARCHIVE)
        crt_ts = self._encode_exfat_ts(created_epoch_ms)
        mod_ts = self._encode_exfat_ts(last_modified_epoch_ms)
        struct.pack_into("<III", buf, 8, crt_ts, mod_ts, mod_ts)

        # Stream Extension (0xC0)
        s_off = 32
        buf[s_off] = self.ENTRY_STREAM_EXT
        buf[s_off + 1] = self.FLAG_ALLOC_POSSIBLE | (self.FLAG_NO_FAT_CHAIN if no_fat_chain else 0)
        buf[s_off + 3] = name_chars & 0xFF
        struct.pack_into("<H", buf, s_off + 4, self._name_hash(name))
        struct.pack_into("<Q", buf, s_off + 8, size_bytes)
        struct.pack_into("<I", buf, s_off + 20, first_cluster)
        struct.pack_into("<Q", buf, s_off + 24, size_bytes)

        # File Name entries (0xC1)
        for idx in range(name_entries):
            f_off = (2 + idx) * 32
            buf[f_off] = self.ENTRY_FILE_NAME
            buf[f_off + 1] = 0
            chunk = name_u16[idx * 30 : (idx + 1) * 30]
            buf[f_off + 2 : f_off + 2 + len(chunk)] = chunk

        chk = self._entry_set_checksum(buf)
        struct.pack_into("<H", buf, 2, chk)
        return buf

    def _bitmap_is_used(self, bitmap: bytes | bytearray, cluster: int) -> bool:
        bit = cluster - 2
        byte_idx = bit // 8
        if byte_idx >= len(bitmap):
            return True
        return bool(bitmap[byte_idx] & (1 << (bit % 8)))

    def _bitmap_set(self, bitmap: bytearray, cluster: int, used: bool) -> None:
        bit = cluster - 2
        byte_idx = bit // 8
        if byte_idx >= len(bitmap):
            return
        if used:
            bitmap[byte_idx] |= 1 << (bit % 8)
        else:
            bitmap[byte_idx] &= ~(1 << (bit % 8))

    def _allocate_clusters(self, writer: StagedVolumeWriter, bitmap: bytearray, count: int) -> tuple[list[int], bool]:
        if count <= 0:
            return [], True
        # Try contiguous first
        run_start = -1
        run_len = 0
        for c in range(2, self.total_clusters + 2):
            if not self._bitmap_is_used(bitmap, c):
                if run_start < 0:
                    run_start = c
                run_len += 1
                if run_len == count:
                    clusters = list(range(run_start, run_start + count))
                    for cl in clusters:
                        self._bitmap_set(bitmap, cl, True)
                    return clusters, True
            else:
                run_start = -1
                run_len = 0

        # Non-contiguous fallback with FAT chain
        clusters: list[int] = []
        for c in range(2, self.total_clusters + 2):
            if not self._bitmap_is_used(bitmap, c):
                clusters.append(c)
                if len(clusters) == count:
                    break
        if len(clusters) < count:
            raise IOError("พื้นที่ว่างในโวลุ่ม exFAT ไม่เพียงพอ")
        for i, cl in enumerate(clusters):
            self._bitmap_set(bitmap, cl, True)
            nxt = clusters[i + 1] if i + 1 < len(clusters) else 0xFFFFFFFF
            self._write_fat_entry(writer, cl, nxt)
        return clusters, False

    def _free_stream(self, writer: StagedVolumeWriter, bitmap: bytearray, first_clus: int, size_bytes: int, no_fat_chain: bool) -> None:
        if first_clus < 2:
            return
        if no_fat_chain:
            n_clus = max(1, (size_bytes + self.cluster_size_bytes - 1) // self.cluster_size_bytes)
            for c in range(first_clus, first_clus + n_clus):
                self._bitmap_set(bitmap, c, False)
        else:
            for c in self._get_fat_chain(first_clus):
                self._bitmap_set(bitmap, c, False)
                self._write_fat_entry(writer, c, 0)

    def _flush_bitmap(self, writer: StagedVolumeWriter, meta: _BitmapMeta, bitmap: bytearray) -> None:
        n_clus = max(1, (len(bitmap) + self.cluster_size_bytes - 1) // self.cluster_size_bytes)
        for i in range(n_clus):
            chunk = bitmap[i * self.cluster_size_bytes : (i + 1) * self.cluster_size_bytes]
            self._write_cluster(writer, meta.first_cluster + i, chunk, SectorWritePriority.PRIMARY_FAT)

    def _resolve_dir(self, norm_path: str) -> tuple[int, bool]:
        if norm_path == "/":
            return self._root_cluster, False
        cur_c, cur_nfc = self._root_cluster, False
        cur_p = "/"
        for seg in norm_path.strip("/").split("/"):
            raw = self._read_stream_bytes(cur_c, cur_nfc, None)
            found = next((it for it in self._parse_directory(raw, cur_p) if it.entry.name.lower() == seg.lower()), None)
            if found is None or not found.entry.is_directory:
                raise IOError(f"ไม่พบโฟลเดอร์: {norm_path}")
            cur_c, cur_nfc = found.entry.first_cluster, found.no_fat_chain
            cur_p = found.entry.path
        return cur_c, cur_nfc

    def _locate_item(self, norm_path: str) -> tuple[int, bool, _ExFatSlotItem] | None:
        if norm_path == "/":
            return None
        parent = parent_path_of(norm_path)
        name = file_name_of(norm_path)
        p_c, p_nfc = self._resolve_dir(parent)
        raw = self._read_stream_bytes(p_c, p_nfc, None)
        for it in self._parse_directory(raw, parent):
            if it.entry.name.lower() == name.lower():
                return p_c, p_nfc, it
        return None

    def _insert_entry_set(
        self,
        writer: StagedVolumeWriter,
        meta: _BitmapMeta,
        bitmap: bytearray,
        dir_clus: int,
        dir_nfc: bool,
        dir_bytes: bytearray,
        entry_set: bytearray,
    ) -> bytearray:
        needed = len(entry_set) // 32
        total = len(dir_bytes) // 32
        run_start = -1
        run_len = 0
        for i in range(total):
            b0 = dir_bytes[i * 32]
            if b0 == 0x00 or (b0 & 0x80) == 0:
                if run_start < 0:
                    run_start = i
                run_len += 1
                if run_len >= needed:
                    dir_bytes[run_start * 32 : (run_start + needed) * 32] = entry_set
                    return dir_bytes
            else:
                run_start = -1
                run_len = 0
        # Grow directory cluster chain
        chain = self._get_fat_chain(dir_clus) if not dir_nfc else [dir_clus]
        extra, _ = self._allocate_clusters(writer, bitmap, 1)
        self._write_fat_entry(writer, chain[-1], extra[0])
        self._write_fat_entry(writer, extra[0], 0xFFFFFFFF)
        pos = len(dir_bytes)
        dir_bytes.extend(b"\x00" * self.cluster_size_bytes)
        dir_bytes[pos : pos + len(entry_set)] = entry_set
        return dir_bytes

    def _write_dir_stream(self, writer: StagedVolumeWriter, dir_clus: int, dir_nfc: bool, dir_bytes: bytearray) -> None:
        chain = (
            [dir_clus + i for i in range(max(1, len(dir_bytes) // self.cluster_size_bytes))]
            if dir_nfc
            else self._get_fat_chain(dir_clus)
        )
        for i, c in enumerate(chain):
            chunk = dir_bytes[i * self.cluster_size_bytes : (i + 1) * self.cluster_size_bytes]
            self._write_cluster(writer, c, chunk, SectorWritePriority.DIRECTORY_METADATA)

    # --- Public VaultFileSystem API ---
    def list_directory(self, path: str = "/") -> list[VaultFileEntry]:
        with self._lock:
            norm = normalize_vault_path(path)
            c, nfc = self._resolve_dir(norm)
            raw = self._read_stream_bytes(c, nfc, None)
            entries = [it.entry for it in self._parse_directory(raw, norm)]
            entries.sort(key=lambda e: (not e.is_directory, e.name.lower()))
            return entries

    def read_file(self, path: str) -> bytes:
        with self._lock:
            norm = normalize_vault_path(path)
            loc = self._locate_item(norm)
            if loc is None:
                raise IOError(f"ไม่พบไฟล์: {norm}")
            _, _, item = loc
            if item.entry.is_directory:
                raise IOError(f"{norm} เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
            if item.entry.size_bytes == 0 or item.entry.first_cluster < 2:
                return b""
            return bytes(self._read_stream_bytes(item.entry.first_cluster, item.no_fat_chain, item.entry.size_bytes))

    def open_file_reader(self, path: str) -> VaultFileReader:
        with self._lock:
            norm = normalize_vault_path(path)
            loc = self._locate_item(norm)
            if loc is None:
                raise IOError(f"ไม่พบไฟล์: {norm}")
            _, _, item = loc
            if item.entry.is_directory:
                raise IOError(f"{norm} เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
            chain = (
                []
                if (item.no_fat_chain or item.entry.size_bytes == 0 or item.entry.first_cluster < 2)
                else self._get_fat_chain(item.entry.first_cluster)
            )
            return _ExFatFileReader(self, item.entry.first_cluster, item.no_fat_chain, chain, item.entry.size_bytes)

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
            meta = self._bitmap_meta
            if meta is None:
                raise IOError("ไม่พบตาราง Allocation Bitmap ของ exFAT")

            def txn(writer: StagedVolumeWriter) -> None:
                p_c, p_nfc = self._resolve_dir(parent)
                bitmap = self._read_stream_bytes(meta.first_cluster, True, meta.byte_length)
                dir_bytes = self._read_stream_bytes(p_c, p_nfc, None)
                items = self._parse_directory(dir_bytes, parent)
                existing = next((it for it in items if it.entry.name.lower() == name.lower()), None)
                if existing is not None:
                    if existing.entry.is_directory:
                        raise IOError(f"มีโฟลเดอร์ชื่อ '{name}' อยู่แล้ว")
                    self._free_stream(writer, bitmap, existing.entry.first_cluster, existing.entry.size_bytes, existing.no_fat_chain)
                    for s in range(existing.start_slot, existing.start_slot + existing.slot_count):
                        dir_bytes[s * 32] &= 0x7F

                first_c = 0
                nfc = True
                if content:
                    n_clus = (len(content) + self.cluster_size_bytes - 1) // self.cluster_size_bytes
                    clusters, nfc = self._allocate_clusters(writer, bitmap, n_clus)
                    first_c = clusters[0]
                    for i, c in enumerate(clusters):
                        chunk = content[i * self.cluster_size_bytes : (i + 1) * self.cluster_size_bytes]
                        self._write_cluster(writer, c, chunk, SectorWritePriority.DATA_CLUSTER)

                entry_set = self._build_entry_set(name, False, first_c, len(content), nfc, mod_ms, crt_ms)
                dir_bytes = self._insert_entry_set(writer, meta, bitmap, p_c, p_nfc, dir_bytes, entry_set)
                self._write_dir_stream(writer, p_c, p_nfc, dir_bytes)
                self._flush_bitmap(writer, meta, bitmap)

            self._volume.execute_atomic_write(f"ExFatWrite:{name}", txn)

    def create_directory(self, path: str) -> None:
        with self._lock:
            norm = normalize_vault_path(path)
            if norm == "/":
                return
            parent = parent_path_of(norm)
            name = file_name_of(norm)
            now_ms = int(time.time() * 1000)
            meta = self._bitmap_meta
            if meta is None:
                raise IOError("ไม่พบตาราง Allocation Bitmap ของ exFAT")

            def txn(writer: StagedVolumeWriter) -> None:
                p_c, p_nfc = self._resolve_dir(parent)
                bitmap = self._read_stream_bytes(meta.first_cluster, True, meta.byte_length)
                dir_bytes = self._read_stream_bytes(p_c, p_nfc, None)
                items = self._parse_directory(dir_bytes, parent)
                if any(it.entry.name.lower() == name.lower() for it in items):
                    raise IOError(f"มีรายการชื่อ '{name}' อยู่แล้ว")
                clusters, _ = self._allocate_clusters(writer, bitmap, 1)
                new_c = clusters[0]
                self._write_fat_entry(writer, new_c, 0xFFFFFFFF)
                self._write_cluster(writer, new_c, b"\x00" * self.cluster_size_bytes, SectorWritePriority.DATA_CLUSTER)
                entry_set = self._build_entry_set(name, True, new_c, self.cluster_size_bytes, False, now_ms, now_ms)
                dir_bytes = self._insert_entry_set(writer, meta, bitmap, p_c, p_nfc, dir_bytes, entry_set)
                self._write_dir_stream(writer, p_c, p_nfc, dir_bytes)
                self._flush_bitmap(writer, meta, bitmap)

            self._volume.execute_atomic_write(f"ExFatMkDir:{name}", txn)

    def delete(self, path: str) -> None:
        with self._lock:
            norm = normalize_vault_path(path)
            if norm == "/":
                raise ValueError("ไม่สามารถลบ Root directory ได้")
            parent = parent_path_of(norm)
            name = file_name_of(norm)
            meta = self._bitmap_meta
            if meta is None:
                raise IOError("ไม่พบตาราง Allocation Bitmap ของ exFAT")

            def txn(writer: StagedVolumeWriter) -> None:
                p_c, p_nfc = self._resolve_dir(parent)
                bitmap = self._read_stream_bytes(meta.first_cluster, True, meta.byte_length)
                dir_bytes = self._read_stream_bytes(p_c, p_nfc, None)
                items = self._parse_directory(dir_bytes, parent)
                target = next((it for it in items if it.entry.name.lower() == name.lower()), None)
                if target is None:
                    raise IOError(f"ไม่พบรายการ: {norm}")

                def free_rec(it: _ExFatSlotItem) -> None:
                    if it.entry.is_directory and it.entry.first_cluster >= 2:
                        sub_raw = self._read_stream_bytes(it.entry.first_cluster, it.no_fat_chain, None)
                        for ch in self._parse_directory(sub_raw, it.entry.path):
                            free_rec(ch)
                    self._free_stream(writer, bitmap, it.entry.first_cluster, it.entry.size_bytes, it.no_fat_chain)

                free_rec(target)
                for s in range(target.start_slot, target.start_slot + target.slot_count):
                    dir_bytes[s * 32] &= 0x7F
                self._write_dir_stream(writer, p_c, p_nfc, dir_bytes)
                self._flush_bitmap(writer, meta, bitmap)

            self._volume.execute_atomic_write(f"ExFatDelete:{name}", txn)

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
            meta = self._bitmap_meta
            if meta is None:
                raise IOError("ไม่พบตาราง Allocation Bitmap ของ exFAT")

            def txn(writer: StagedVolumeWriter) -> None:
                sp_c, sp_nfc = self._resolve_dir(src_parent)
                dp_c, dp_nfc = self._resolve_dir(dst_norm)
                bitmap = self._read_stream_bytes(meta.first_cluster, True, meta.byte_length)
                src_bytes = self._read_stream_bytes(sp_c, sp_nfc, None)
                src_items = self._parse_directory(src_bytes, src_parent)
                target = next((it for it in src_items if it.entry.name.lower() == item_name.lower()), None)
                if target is None:
                    raise IOError(f"ไม่พบรายการ: {src_norm}")
                dst_bytes = self._read_stream_bytes(dp_c, dp_nfc, None)
                if any(it.entry.name.lower() == item_name.lower() for it in self._parse_directory(dst_bytes, dst_norm)):
                    raise IOError(f"มีรายการชื่อ '{item_name}' อยู่ในโฟลเดอร์ปลายทางแล้ว")
                raw_set = bytearray(src_bytes[target.start_slot * 32 : (target.start_slot + target.slot_count) * 32])
                dst_bytes = self._insert_entry_set(writer, meta, bitmap, dp_c, dp_nfc, dst_bytes, raw_set)
                self._write_dir_stream(writer, dp_c, dp_nfc, dst_bytes)
                for s in range(target.start_slot, target.start_slot + target.slot_count):
                    src_bytes[s * 32] &= 0x7F
                self._write_dir_stream(writer, sp_c, sp_nfc, src_bytes)
                self._flush_bitmap(writer, meta, bitmap)

            self._volume.execute_atomic_write(f"ExFatMove:{item_name}", txn)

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
            meta = self._bitmap_meta
            if meta is None:
                raise IOError("ไม่พบตาราง Allocation Bitmap ของ exFAT")

            def txn(writer: StagedVolumeWriter) -> None:
                p_c, p_nfc = self._resolve_dir(parent)
                bitmap = self._read_stream_bytes(meta.first_cluster, True, meta.byte_length)
                dir_bytes = self._read_stream_bytes(p_c, p_nfc, None)
                items = self._parse_directory(dir_bytes, parent)
                target = next((it for it in items if it.entry.name.lower() == old_name.lower()), None)
                if target is None:
                    raise IOError(f"ไม่พบรายการ: {src_norm}")
                if any(it is not target and it.entry.name.lower() == cleaned.lower() for it in items):
                    raise IOError(f"มีรายการชื่อ '{cleaned}' อยู่แล้ว")

                for s in range(target.start_slot, target.start_slot + target.slot_count):
                    dir_bytes[s * 32] &= 0x7F

                entry_set = self._build_entry_set(
                    name=cleaned,
                    is_directory=target.entry.is_directory,
                    first_cluster=target.entry.first_cluster,
                    size_bytes=self.cluster_size_bytes if target.entry.is_directory else target.entry.size_bytes,
                    no_fat_chain=target.no_fat_chain,
                    last_modified_epoch_ms=target.entry.last_modified_epoch_ms,
                    created_epoch_ms=target.entry.created_epoch_ms,
                )
                dir_bytes = self._insert_entry_set(writer, meta, bitmap, p_c, p_nfc, dir_bytes, entry_set)
                self._write_dir_stream(writer, p_c, p_nfc, dir_bytes)
                self._flush_bitmap(writer, meta, bitmap)

            self._volume.execute_atomic_write(f"ExFatRename:{cleaned}", txn)
            return new_path

    def inspect_integrity(self) -> VaultIntegrityReport:
        with self._lock:
            issues: list[str] = []
            boot0 = self._read_logical_sectors(0, 1)
            boot_bak = self._read_logical_sectors(12, 1)
            mirrors_ok = boot0[:106] == boot_bak[:106]
            if not mirrors_ok:
                issues.append("exFAT Boot Sector หลักกับ Backup Boot Sector (Sector 12) ไม่ตรงกัน")

            total_files = 0
            total_dirs = 0
            visited: set[int] = set()

            def walk(c: int, nfc: bool, path: str) -> None:
                nonlocal total_files, total_dirs
                if c in visited:
                    return
                visited.add(c)
                raw = self._read_stream_bytes(c, nfc, None)
                for it in self._parse_directory(raw, path):
                    if it.entry.is_directory:
                        total_dirs += 1
                        if it.entry.first_cluster >= 2:
                            walk(it.entry.first_cluster, it.no_fat_chain, it.entry.path)
                    else:
                        total_files += 1

            walk(self._root_cluster, False, "/")

            used_clusters = 0
            if self._bitmap_meta is not None:
                bm = self._read_stream_bytes(self._bitmap_meta.first_cluster, True, self._bitmap_meta.byte_length)
                for c in range(2, self.total_clusters + 2):
                    if self._bitmap_is_used(bm, c):
                        used_clusters += 1

            return VaultIntegrityReport(
                fs_kind=FileSystemKind.EXFAT,
                is_healthy=mirrors_ok and not issues,
                fat_mirrors_match=mirrors_ok,
                total_files=total_files,
                total_directories=total_dirs,
                used_clusters=used_clusters,
                total_clusters=self.total_clusters,
                cluster_size_bytes=self.cluster_size_bytes,
                cross_linked_clusters=0,
                orphan_clusters=0,
                issues=issues,
            )

from __future__ import annotations

import os
import threading
from abc import ABC, abstractmethod
from pathlib import Path


class RandomAccessBlockSource(ABC):
    @property
    @abstractmethod
    def source_id(self) -> str: ...

    @property
    @abstractmethod
    def size_bytes(self) -> int: ...

    @property
    @abstractmethod
    def can_write(self) -> bool: ...

    @abstractmethod
    def read_fully(self, offset: int, length: int) -> bytes: ...

    @abstractmethod
    def write_fully(self, offset: int, data: bytes) -> None: ...

    @abstractmethod
    def sync(self) -> None: ...

    @abstractmethod
    def close(self) -> None: ...

    def __enter__(self) -> RandomAccessBlockSource:
        return self

    def __exit__(self, exc_type, exc_val, exc_tb) -> None:
        self.close()


class FileBlockSource(RandomAccessBlockSource):
    """OS-backed random-access file block source with hardware fsync."""

    def __init__(self, file_path: str | Path, read_only: bool = False) -> None:
        self._path = Path(file_path).resolve()
        self._lock = threading.Lock()
        self._closed = False
        if not read_only and self._path.exists() and os.access(self._path, os.W_OK):
            self._fp = open(self._path, "r+b", buffering=0)
            self._can_write = True
        elif not read_only and not self._path.exists():
            self._path.parent.mkdir(parents=True, exist_ok=True)
            self._fp = open(self._path, "w+b", buffering=0)
            self._can_write = True
        else:
            self._fp = open(self._path, "rb", buffering=0)
            self._can_write = False

    @property
    def source_id(self) -> str:
        return str(self._path)

    @property
    def size_bytes(self) -> int:
        with self._lock:
            return os.fstat(self._fp.fileno()).st_size

    @property
    def can_write(self) -> bool:
        return self._can_write

    def read_fully(self, offset: int, length: int) -> bytes:
        with self._lock:
            if self._closed:
                raise IOError("Block source is closed")
            self._fp.seek(offset)
            chunks = bytearray()
            remaining = length
            while remaining > 0:
                chunk = self._fp.read(remaining)
                if not chunk:
                    raise EOFError(f"Unexpected EOF at offset {offset + len(chunks)}")
                chunks.extend(chunk)
                remaining -= len(chunk)
            return bytes(chunks)

    def write_fully(self, offset: int, data: bytes) -> None:
        with self._lock:
            if self._closed:
                raise IOError("Block source is closed")
            if not self._can_write:
                raise PermissionError("Block source is opened read-only")
            self._fp.seek(offset)
            view = memoryview(data)
            written = 0
            while written < len(data):
                n = self._fp.write(view[written:])
                if not n:
                    raise IOError(f"Short write at offset {offset + written}")
                written += n

    def sync(self) -> None:
        with self._lock:
            if not self._closed and self._can_write:
                self._fp.flush()
                os.fsync(self._fp.fileno())

    def close(self) -> None:
        with self._lock:
            if not self._closed:
                self._closed = True
                try:
                    if self._can_write:
                        self._fp.flush()
                        os.fsync(self._fp.fileno())
                except Exception:
                    pass
                self._fp.close()


class InMemoryBlockSource(RandomAccessBlockSource):
    """In-memory block source for unit tests & cross-compatibility verification."""

    def __init__(self, buffer: bytearray, source_id: str = "mem://vault.hc", can_write: bool = True) -> None:
        self._buf = buffer
        self._source_id = source_id
        self._can_write = can_write

    @property
    def source_id(self) -> str:
        return self._source_id

    @property
    def size_bytes(self) -> int:
        return len(self._buf)

    @property
    def can_write(self) -> bool:
        return self._can_write

    def read_fully(self, offset: int, length: int) -> bytes:
        if offset < 0 or offset + length > len(self._buf):
            raise EOFError(f"Read out of bounds: offset={offset}, length={length}, size={len(self._buf)}")
        return bytes(self._buf[offset : offset + length])

    def write_fully(self, offset: int, data: bytes) -> None:
        if not self._can_write:
            raise PermissionError("InMemoryBlockSource is read-only")
        if offset < 0 or offset + len(data) > len(self._buf):
            raise IOError(f"Write out of bounds: offset={offset}, length={len(data)}, size={len(self._buf)}")
        self._buf[offset : offset + len(data)] = data

    def sync(self) -> None:
        pass

    def close(self) -> None:
        pass

from __future__ import annotations

import datetime
import io
import mimetypes
from enum import Enum

from PIL import ExifTags, Image


class MediaCategory(Enum):
    ALL = "ทั้งหมด"
    IMAGE = "รูปภาพ"
    VIDEO = "วิดีโอ"
    PDF = "PDF"
    DOCUMENT = "เอกสาร"
    FOLDER = "โฟลเดอร์"


IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".tif", ".tiff", ".ico"}
VIDEO_EXTS = {".mp4", ".m4v", ".mkv", ".webm", ".mov", ".avi", ".3gp", ".ts", ".flv", ".wmv"}
PDF_EXTS = {".pdf"}
TEXT_EXTS = {
    ".txt", ".md", ".json", ".xml", ".csv", ".log", ".ini", ".cfg", ".yaml", ".yml",
    ".py", ".kt", ".java", ".js", ".ts", ".html", ".css", ".sql", ".sh", ".bat", ".ps1",
}
DOC_EXTS = TEXT_EXTS | PDF_EXTS | {".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".rtf", ".odt"}


def get_ext(name: str) -> str:
    idx = name.rfind(".")
    return name[idx:].lower() if idx > 0 else ""


def is_image(name: str) -> bool:
    return get_ext(name) in IMAGE_EXTS


def is_video(name: str) -> bool:
    return get_ext(name) in VIDEO_EXTS


def is_pdf(name: str) -> bool:
    return get_ext(name) in PDF_EXTS


def is_text_file(name: str) -> bool:
    return get_ext(name) in TEXT_EXTS


def classify_file(name: str, is_directory: bool) -> str:
    if is_directory:
        return "โฟลเดอร์"
    if is_image(name):
        return "รูปภาพ"
    if is_video(name):
        return "วิดีโอ"
    if is_pdf(name):
        return "เอกสาร PDF"
    if is_text_file(name):
        return "ข้อความ / โค้ด"
    ext = get_ext(name)
    return f"ไฟล์ {ext[1:].upper()}" if ext else "ไฟล์ทั่วไป"


def matches_category(name: str, is_directory: bool, category: MediaCategory) -> bool:
    if category == MediaCategory.ALL:
        return True
    if category == MediaCategory.FOLDER:
        return is_directory
    if is_directory:
        return False
    if category == MediaCategory.IMAGE:
        return is_image(name)
    if category == MediaCategory.VIDEO:
        return is_video(name)
    if category == MediaCategory.PDF:
        return is_pdf(name)
    if category == MediaCategory.DOCUMENT:
        return get_ext(name) in DOC_EXTS
    return True


def guess_mime_type(name: str) -> str:
    mime, _ = mimetypes.guess_type(name)
    if mime:
        return mime
    ext = get_ext(name)
    if ext == ".mkv":
        return "video/x-matroska"
    if ext == ".webp":
        return "image/webp"
    if ext in (".hc", ".vc"):
        return "application/octet-stream"
    return "application/octet-stream"


def format_bytes(size: int) -> str:
    if size < 1024:
        return f"{size} B"
    kb = size / 1024.0
    if kb < 1024.0:
        return f"{kb:.1f} KB"
    mb = kb / 1024.0
    if mb < 1024.0:
        return f"{mb:.2f} MB"
    gb = mb / 1024.0
    return f"{gb:.2f} GB"


def format_timestamp(epoch_ms: int) -> str:
    if epoch_ms <= 0:
        return "-"
    try:
        dt = datetime.datetime.fromtimestamp(epoch_ms / 1000.0)
        return dt.strftime("%d %b %Y %H:%M")
    except Exception:
        return "-"


def format_timestamp_full(epoch_ms: int) -> str:
    if epoch_ms <= 0:
        return "-"
    try:
        dt = datetime.datetime.fromtimestamp(epoch_ms / 1000.0)
        return dt.strftime("%d %b %Y %H:%M:%S")
    except Exception:
        return "-"


def inspect_image_exif_from_bytes(raw_bytes: bytes) -> dict[str, str]:
    """Extracts image resolution, EXIF DateTimeOriginal, and camera model directly from RAM."""
    info: dict[str, str] = {}
    try:
        with Image.open(io.BytesIO(raw_bytes)) as img:
            info["resolution"] = f"{img.width} × {img.height} px"
            exif = img.getexif()
            if exif:
                tag_map = {ExifTags.TAGS.get(k, str(k)): v for k, v in exif.items()}
                date_orig = tag_map.get("DateTimeOriginal") or tag_map.get("DateTime")
                if date_orig:
                    info["exif_date"] = str(date_orig)
                make = str(tag_map.get("Make", "")).strip()
                model = str(tag_map.get("Model", "")).strip()
                cam = f"{make} {model}".strip() if (make and not model.lower().startswith(make.lower())) else (model or make)
                if cam:
                    info["camera"] = cam
    except Exception:
        pass
    return info

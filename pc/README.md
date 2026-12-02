# VeraPocket PC (Python / PySide6 Desktop Edition)

**By NorthXbar** — 100% Offline, Zero-Temp-File VeraCrypt Desktop Vault Manager (Companion to VeraPocket Android).

## Features
- **Full VeraCrypt Compatibility:** All 8 single & cascade XTS ciphers (`AES-256`, `Serpent-256`, `Twofish-256`, `AES(Twofish)`, `AES(Twofish(Serpent))`, `Serpent(AES)`, `Serpent(Twofish(AES))`, `Twofish(Serpent)`), all 5 KDFs (`SHA-512`, `SHA-256`, `BLAKE2s-256`, `Whirlpool`, `Argon2id`) with parallel auto-detection, PIM, Multi-Keyfiles, Hidden Volume unlock & protection, Embedded Backup Header recovery, Header Repair, and `.vcbak` backup/restore.
- **Anti-Corruption Engine:** Read-Only Shield default, Atomic Pre-Image Rollback Journal (`.vpjournal` WAL), and FAT12/FAT16/FAT32 + exFAT full read/write drivers.
- **Desktop Split-Pane Explorer:** Folder tree sidebar, media filter panel, List Table & Thumbnail Grid views, Drag-and-Drop import from Windows Explorer, full Created & Modified date preservation on import & export, O(1) atomic rename (`F2`), move, mandatory delete confirmation (`Del`), rich File Details + streaming SHA-256 (`Alt+Enter`), and System Tray 1-click Lock (`Ctrl+L`).
- **Zero-Temp-File In-App Viewers (100% RAM-Only):** Photo Viewer, QtMultimedia Video Player (seekable RAM `QIODevice` + Fullscreen), PDFium PDF Viewer (uniform-scale tall-page tiling + `1px` hairline divider), and UTF-8 Text/Note Editor.

## Run from Source
```bash
cd pc
pip install -r requirements.txt
python main.py
```

## Build Windows `.exe`
```bash
cd pc
python scripts/generate_ico.py
pyinstaller --onefile --windowed --name VeraPocket-PC --icon assets/verapocket.ico main.py
```

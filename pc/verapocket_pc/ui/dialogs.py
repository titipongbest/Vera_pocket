from __future__ import annotations

import hashlib
import os
import threading
from pathlib import Path
from typing import Callable

from PySide6.QtCore import Qt, QThread, Signal
from PySide6.QtGui import QFont
from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QDialog,
    QFileDialog,
    QFormLayout,
    QFrame,
    QGroupBox,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QMessageBox,
    QProgressBar,
    QPushButton,
    QSpinBox,
    QTreeWidget,
    QTreeWidgetItem,
    QVBoxLayout,
)

from ..core.media_classifier import (
    classify_file,
    format_bytes,
    format_timestamp_full,
    guess_mime_type,
    inspect_image_exif_from_bytes,
    is_image,
)
from ..crypto.kdf import KdfCancelledError
from ..crypto.models import VeraCryptCipher, VeraCryptHash
from ..fs.base import VaultFileEntry, VaultFileSystem
from ..guard.block_source import FileBlockSource
from ..guard.volume import GuardedVeraCryptVolume


class _UnlockWorker(QThread):
    finished_ok = Signal(object, object)  # volume, fs
    finished_err = Signal(str)

    def __init__(
        self,
        file_path: str,
        password: str,
        journal_dir: Path,
        pim: int,
        keyfiles: list[str],
        preferred_hash: VeraCryptHash | None,
        preferred_cipher: VeraCryptCipher | None,
        read_only: bool,
        force_backup: bool,
        open_hidden: bool,
        protect_hidden_pw: str | None,
        protect_hidden_pim: int,
    ) -> None:
        super().__init__()
        self._args = (
            file_path,
            password,
            journal_dir,
            pim,
            keyfiles,
            preferred_hash,
            preferred_cipher,
            read_only,
            force_backup,
            open_hidden,
            protect_hidden_pw,
            protect_hidden_pim,
        )
        self.abort_event = threading.Event()

    def run(self) -> None:
        (
            file_path,
            password,
            journal_dir,
            pim,
            keyfiles,
            preferred_hash,
            preferred_cipher,
            read_only,
            force_backup,
            open_hidden,
            protect_hidden_pw,
            protect_hidden_pim,
        ) = self._args
        self._args = None
        src = None
        vol = None
        try:
            src = FileBlockSource(file_path, read_only=False)
            vol = GuardedVeraCryptVolume.open(
                block_source=src,
                password=password,
                journal_dir=journal_dir,
                pim=pim,
                keyfiles=keyfiles,
                preferred_hash=preferred_hash,
                preferred_cipher=preferred_cipher,
                read_only_shield=read_only,
                force_use_backup_header=force_backup,
                open_hidden_volume=open_hidden,
                protect_hidden_password=protect_hidden_pw,
                protect_hidden_pim=protect_hidden_pim,
                abort_event=self.abort_event,
            )
            fs = VaultFileSystem.mount(vol)
            self.finished_ok.emit(vol, fs)
        except KdfCancelledError:
            if vol is not None:
                vol.close()
            elif src is not None:
                src.close()
            self.finished_err.emit("ยกเลิกการปลดล็อกแล้ว")
        except Exception as e:
            if vol is not None:
                vol.close()
            elif src is not None:
                src.close()
            self.finished_err.emit(str(e))


class UnlockContainerDialog(QDialog):
    """Desktop Unlock Dialog mirroring every mobile VeraPocket option (Password, PIM, Keyfiles, Cipher, Hash, Hidden Volume)."""

    def __init__(self, container_path: str, journal_dir: Path, parent=None) -> None:
        super().__init__(parent)
        self.container_path = container_path
        self.journal_dir = journal_dir
        self.unlocked_volume: GuardedVeraCryptVolume | None = None
        self.unlocked_fs: VaultFileSystem | None = None
        self._worker: _UnlockWorker | None = None
        self._keyfiles: list[str] = []

        self.setWindowTitle("ปลดล็อกคอนเทนเนอร์ VeraCrypt")
        self.setMinimumWidth(520)

        layout = QVBoxLayout(self)
        layout.setSpacing(10)

        title = QLabel(f"🔐 {Path(container_path).name}")
        title.setStyleSheet("font-size: 16px; font-weight: 700; color: #059669;")
        layout.addWidget(title)

        path_lbl = QLabel(container_path)
        path_lbl.setStyleSheet("color: #64748B; font-size: 11px;")
        path_lbl.setWordWrap(True)
        layout.addWidget(path_lbl)

        form = QFormLayout()
        form.setSpacing(8)

        # Password with show/hide
        pw_row = QHBoxLayout()
        self.pw_edit = QLineEdit()
        self.pw_edit.setEchoMode(QLineEdit.EchoMode.Password)
        self.pw_edit.setPlaceholderText("กรอกรหัสผ่านโวลุ่ม (เว้นว่างได้หากใช้เฉพาะ Keyfile)")
        self.pw_toggle = QPushButton("แสดง")
        self.pw_toggle.setFixedWidth(64)
        self.pw_toggle.clicked.connect(self._toggle_pw)
        pw_row.addWidget(self.pw_edit, 1)
        pw_row.addWidget(self.pw_toggle)
        form.addRow("รหัสผ่าน:", pw_row)

        self.pim_spin = QSpinBox()
        self.pim_spin.setRange(0, 999999)
        self.pim_spin.setSpecialValueText("0 (ค่าเริ่มต้นมาตรฐาน)")
        form.addRow("PIM:", self.pim_spin)

        # Hash & Cipher
        self.hash_combo = QComboBox()
        self.hash_combo.addItem("อัตโนมัติ (Auto PBKDF2)", None)
        for h in VeraCryptHash:
            self.hash_combo.addItem(h.display_name, h)
        form.addRow("อัลกอริทึม Hash:", self.hash_combo)

        self.cipher_combo = QComboBox()
        self.cipher_combo.addItem("อัตโนมัติ (Auto All 8 Ciphers)", None)
        for c in VeraCryptCipher:
            self.cipher_combo.addItem(c.display_name, c)
        form.addRow("อัลกอริทึมเข้ารหัส:", self.cipher_combo)

        # Keyfiles
        kf_row = QHBoxLayout()
        self.kf_label = QLabel("ไม่ได้เลือก Keyfile")
        self.kf_label.setStyleSheet("color: #64748B;")
        kf_add = QPushButton("เลือก Keyfile...")
        kf_add.clicked.connect(self._pick_keyfiles)
        kf_clear = QPushButton("ล้าง")
        kf_clear.setFixedWidth(56)
        kf_clear.clicked.connect(self._clear_keyfiles)
        kf_row.addWidget(self.kf_label, 1)
        kf_row.addWidget(kf_add)
        kf_row.addWidget(kf_clear)
        form.addRow("Keyfiles:", kf_row)

        layout.addLayout(form)

        # Safety & Advanced options
        adv_box = QGroupBox("ตัวเลือกความปลอดภัย & ขั้นสูง")
        adv_lay = QVBoxLayout(adv_box)
        self.readonly_chk = QCheckBox("เปิดแบบ Read-Only Shield (แนะนำ — ป้องกันแก้ไขไฟล์โดยไม่ตั้งใจ)")
        self.readonly_chk.setChecked(True)
        adv_lay.addWidget(self.readonly_chk)

        self.backup_hdr_chk = QCheckBox("บังคับเปิดด้วย Embedded Backup Header (กรณี Header หลักเสียหาย)")
        adv_lay.addWidget(self.backup_hdr_chk)

        self.hidden_chk = QCheckBox("เปิด Hidden Volume (โวลุ่มซ่อน)")
        adv_lay.addWidget(self.hidden_chk)

        self.protect_hidden_chk = QCheckBox("ป้องกัน Hidden Volume ขณะเขียนลง Outer Volume")
        adv_lay.addWidget(self.protect_hidden_chk)

        self.protect_panel = QFrame()
        p_form = QFormLayout(self.protect_panel)
        p_form.setContentsMargins(16, 4, 0, 0)
        self.hidden_pw_edit = QLineEdit()
        self.hidden_pw_edit.setEchoMode(QLineEdit.EchoMode.Password)
        self.hidden_pw_edit.setPlaceholderText("รหัสผ่านของ Hidden Volume ที่ต้องการป้องกัน")
        self.hidden_pim_spin = QSpinBox()
        self.hidden_pim_spin.setRange(0, 999999)
        p_form.addRow("รหัส Hidden:", self.hidden_pw_edit)
        p_form.addRow("PIM Hidden:", self.hidden_pim_spin)
        self.protect_panel.setVisible(False)
        adv_lay.addWidget(self.protect_panel)
        self.protect_hidden_chk.toggled.connect(self.protect_panel.setVisible)

        layout.addWidget(adv_box)

        # Progress + status
        self.status_lbl = QLabel("")
        self.status_lbl.setWordWrap(True)
        layout.addWidget(self.status_lbl)

        self.progress = QProgressBar()
        self.progress.setRange(0, 0)
        self.progress.setVisible(False)
        layout.addWidget(self.progress)

        # Buttons
        btn_row = QHBoxLayout()
        btn_row.addStretch(1)
        self.cancel_btn = QPushButton("ยกเลิก")
        self.cancel_btn.clicked.connect(self._on_cancel)
        self.unlock_btn = QPushButton("ปลดล็อกโวลุ่ม")
        self.unlock_btn.setObjectName("PrimaryBtn")
        self.unlock_btn.setDefault(True)
        self.unlock_btn.clicked.connect(self._start_unlock)
        btn_row.addWidget(self.cancel_btn)
        btn_row.addWidget(self.unlock_btn)
        layout.addLayout(btn_row)

        self.pw_edit.setFocus()

    def _toggle_pw(self) -> None:
        if self.pw_edit.echoMode() == QLineEdit.EchoMode.Password:
            self.pw_edit.setEchoMode(QLineEdit.EchoMode.Normal)
            self.pw_toggle.setText("ซ่อน")
        else:
            self.pw_edit.setEchoMode(QLineEdit.EchoMode.Password)
            self.pw_toggle.setText("แสดง")

    def _pick_keyfiles(self) -> None:
        paths, _ = QFileDialog.getOpenFileNames(self, "เลือกไฟล์ Keyfile (เลือกได้หลายไฟล์)")
        if paths:
            for p in paths:
                if p not in self._keyfiles:
                    self._keyfiles.append(p)
            names = ", ".join(Path(p).name for p in self._keyfiles)
            self.kf_label.setText(f"{len(self._keyfiles)} ไฟล์: {names}")
            self.kf_label.setStyleSheet("color: #059669;")

    def _clear_keyfiles(self) -> None:
        self._keyfiles.clear()
        self.kf_label.setText("ไม่ได้เลือก Keyfile")
        self.kf_label.setStyleSheet("color: #64748B;")

    def _start_unlock(self) -> None:
        pw = self.pw_edit.text()
        if not pw and not self._keyfiles:
            self.status_lbl.setText("⚠️ กรุณากรอกรหัสผ่าน หรือเลือกอย่างน้อย 1 Keyfile")
            self.status_lbl.setStyleSheet("color: #B45309;")
            return

        self.unlock_btn.setEnabled(False)
        self.progress.setVisible(True)
        self.status_lbl.setText("กำลังถอดรหัส Header (PBKDF2 / Argon2id) โปรดรอสักครู่...")
        self.status_lbl.setStyleSheet("color: #059669;")

        protect_pw = self.hidden_pw_edit.text() if self.protect_hidden_chk.isChecked() else None
        self._worker = _UnlockWorker(
            file_path=self.container_path,
            password=pw,
            journal_dir=self.journal_dir,
            pim=self.pim_spin.value(),
            keyfiles=list(self._keyfiles),
            preferred_hash=self.hash_combo.currentData(),
            preferred_cipher=self.cipher_combo.currentData(),
            read_only=self.readonly_chk.isChecked(),
            force_backup=self.backup_hdr_chk.isChecked(),
            open_hidden=self.hidden_chk.isChecked(),
            protect_hidden_pw=protect_pw,
            protect_hidden_pim=self.hidden_pim_spin.value(),
        )
        self._worker.finished_ok.connect(self._on_unlock_ok)
        self._worker.finished_err.connect(self._on_unlock_err)
        self._worker.start()

    def _on_unlock_ok(self, vol: GuardedVeraCryptVolume, fs: VaultFileSystem) -> None:
        self.unlocked_volume = vol
        self.unlocked_fs = fs
        self.accept()

    def _on_unlock_err(self, msg: str) -> None:
        self.progress.setVisible(False)
        self.unlock_btn.setEnabled(True)
        self.status_lbl.setText(f"❌ {msg}")
        self.status_lbl.setStyleSheet("color: #DC2626;")

    def _on_cancel(self) -> None:
        if self._worker is not None and self._worker.isRunning():
            self._worker.abort_event.set()
            self.status_lbl.setText("กำลังยกเลิก...")
            return
        self.reject()

    def done(self, r: int) -> None:
        self.pw_edit.clear()
        self.hidden_pw_edit.clear()
        super().done(r)


class _CreateWorker(QThread):
    progress_sig = Signal(int)
    finished_ok = Signal(str)
    finished_err = Signal(str)

    def __init__(
        self,
        dest_path: str,
        total_bytes: int,
        password: str,
        cipher: VeraCryptCipher,
        hash_alg: VeraCryptHash,
        pim: int,
        keyfiles: list[str],
        label: str,
    ) -> None:
        super().__init__()
        self._args = (dest_path, total_bytes, password, cipher, hash_alg, pim, keyfiles, label)

    def run(self) -> None:
        dest_path, total_bytes, password, cipher, hash_alg, pim, keyfiles, label = self._args
        self._args = None
        try:
            with FileBlockSource(dest_path, read_only=False) as src:
                GuardedVeraCryptVolume.create_container(
                    block_source=src,
                    total_container_bytes=total_bytes,
                    password=password,
                    cipher=cipher,
                    hash_alg=hash_alg,
                    pim=pim,
                    keyfiles=keyfiles,
                    volume_label=label,
                    on_progress=lambda p: self.progress_sig.emit(int(p * 100)),
                )
            self.finished_ok.emit(dest_path)
        except Exception as e:
            try:
                Path(dest_path).unlink(missing_ok=True)
            except Exception:
                pass
            self.finished_err.emit(str(e))


class CreateContainerDialog(QDialog):
    """Create new VeraCrypt container with preset sizes + Custom Size (1 MB - 32 GB)."""

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.created_path: str | None = None
        self._keyfiles: list[str] = []
        self._worker: _CreateWorker | None = None

        self.setWindowTitle("สร้างคอนเทนเนอร์ VeraCrypt ใหม่ (.hc)")
        self.setMinimumWidth(540)

        layout = QVBoxLayout(self)
        layout.setSpacing(10)

        title = QLabel("🛡️ สร้างคอนเทนเนอร์เข้ารหัส VeraCrypt ใหม่")
        title.setStyleSheet("font-size: 16px; font-weight: 700; color: #059669;")
        layout.addWidget(title)

        form = QFormLayout()
        form.setSpacing(8)

        # Save path
        dest_row = QHBoxLayout()
        self.dest_edit = QLineEdit()
        self.dest_edit.setPlaceholderText("เลือกตำแหน่งและชื่อไฟล์ เช่น D:/my_vault.hc")
        browse_btn = QPushButton("เลือกไฟล์...")
        browse_btn.clicked.connect(self._browse_dest)
        dest_row.addWidget(self.dest_edit, 1)
        dest_row.addWidget(browse_btn)
        form.addRow("บันทึกที่:", dest_row)

        # Size presets + custom MB/GB
        size_col = QVBoxLayout()
        preset_row = QHBoxLayout()
        self._preset_btns: list[QPushButton] = []
        for lbl, mb in (("10 MB", 10), ("50 MB", 50), ("100 MB", 100), ("500 MB", 500), ("1 GB", 1024)):
            b = QPushButton(lbl)
            b.setCheckable(True)
            b.clicked.connect(lambda _chk, val=mb, btn=b: self._select_preset(val, btn))
            preset_row.addWidget(b)
            self._preset_btns.append(b)
        size_col.addLayout(preset_row)

        custom_row = QHBoxLayout()
        self.custom_size_spin = QSpinBox()
        self.custom_size_spin.setRange(1, 32768)
        self.custom_size_spin.setValue(50)
        self.size_unit_combo = QComboBox()
        self.size_unit_combo.addItems(["MB", "GB"])
        self.size_unit_combo.currentTextChanged.connect(self._on_unit_changed)
        custom_row.addWidget(QLabel("ขนาดที่ต้องการ (1 MB – 32 GB):"))
        custom_row.addWidget(self.custom_size_spin)
        custom_row.addWidget(self.size_unit_combo)
        size_col.addLayout(custom_row)
        form.addRow("ขนาดโวลุ่ม:", size_col)
        self._preset_btns[1].setChecked(True)  # 50 MB default

        self.pw_edit = QLineEdit()
        self.pw_edit.setEchoMode(QLineEdit.EchoMode.Password)
        self.pw_edit.setPlaceholderText("ตั้งรหัสผ่าน (แนะนำ 12 ตัวอักษรขึ้นไป)")
        form.addRow("รหัสผ่าน:", self.pw_edit)

        self.pw2_edit = QLineEdit()
        self.pw2_edit.setEchoMode(QLineEdit.EchoMode.Password)
        self.pw2_edit.setPlaceholderText("ยืนยันรหัสผ่านอีกครั้ง")
        form.addRow("ยืนยันรหัสผ่าน:", self.pw2_edit)

        self.cipher_combo = QComboBox()
        for c in VeraCryptCipher:
            self.cipher_combo.addItem(c.display_name, c)
        form.addRow("การเข้ารหัส:", self.cipher_combo)

        self.hash_combo = QComboBox()
        for h in VeraCryptHash:
            self.hash_combo.addItem(h.display_name, h)
        form.addRow("ฟังก์ชัน Hash:", self.hash_combo)

        self.pim_spin = QSpinBox()
        self.pim_spin.setRange(0, 999999)
        self.pim_spin.setSpecialValueText("0 (ค่าเริ่มต้นมาตรฐาน)")
        form.addRow("PIM:", self.pim_spin)

        self.label_edit = QLineEdit("VERAPOCKET")
        self.label_edit.setMaxLength(11)
        form.addRow("ป้ายชื่อโวลุ่ม:", self.label_edit)

        kf_row = QHBoxLayout()
        self.kf_label = QLabel("ไม่ได้เลือก Keyfile (ไม่บังคับ)")
        self.kf_label.setStyleSheet("color: #64748B;")
        kf_add = QPushButton("เพิ่ม Keyfile...")
        kf_add.clicked.connect(self._pick_keyfiles)
        kf_row.addWidget(self.kf_label, 1)
        kf_row.addWidget(kf_add)
        form.addRow("Keyfiles:", kf_row)

        layout.addLayout(form)

        self.status_lbl = QLabel("")
        self.status_lbl.setWordWrap(True)
        layout.addWidget(self.status_lbl)

        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        self.progress.setVisible(False)
        layout.addWidget(self.progress)

        btn_row = QHBoxLayout()
        btn_row.addStretch(1)
        self.cancel_btn = QPushButton("ยกเลิก")
        self.cancel_btn.clicked.connect(self.reject)
        self.create_btn = QPushButton("สร้างและฟอร์แมตโวลุ่ม")
        self.create_btn.setObjectName("PrimaryBtn")
        self.create_btn.clicked.connect(self._start_create)
        btn_row.addWidget(self.cancel_btn)
        btn_row.addWidget(self.create_btn)
        layout.addLayout(btn_row)

    def _select_preset(self, mb: int, clicked: QPushButton) -> None:
        for b in self._preset_btns:
            b.setChecked(b is clicked)
        if mb >= 1024 and mb % 1024 == 0:
            self.size_unit_combo.setCurrentText("GB")
            self.custom_size_spin.setValue(mb // 1024)
        else:
            self.size_unit_combo.setCurrentText("MB")
            self.custom_size_spin.setValue(mb)

    def _on_unit_changed(self, unit: str) -> None:
        if unit == "GB":
            self.custom_size_spin.setRange(1, 32)
            if self.custom_size_spin.value() > 32:
                self.custom_size_spin.setValue(1)
        else:
            self.custom_size_spin.setRange(1, 32768)

    def _browse_dest(self) -> None:
        path, _ = QFileDialog.getSaveFileName(
            self,
            "บันทึกคอนเทนเนอร์ VeraCrypt ใหม่",
            str(Path.home() / "my_vault.hc"),
            "VeraCrypt Container (*.hc *.vc);;All Files (*)",
        )
        if path:
            if not (path.lower().endswith(".hc") or path.lower().endswith(".vc")):
                path += ".hc"
            self.dest_edit.setText(path)

    def _pick_keyfiles(self) -> None:
        paths, _ = QFileDialog.getOpenFileNames(self, "เลือกไฟล์ Keyfile")
        if paths:
            self._keyfiles = list(paths)
            self.kf_label.setText(f"{len(paths)} ไฟล์: " + ", ".join(Path(p).name for p in paths))
            self.kf_label.setStyleSheet("color: #059669;")

    def _start_create(self) -> None:
        dest = self.dest_edit.text().strip()
        if not dest:
            self._browse_dest()
            dest = self.dest_edit.text().strip()
            if not dest:
                return
        pw = self.pw_edit.text()
        if pw != self.pw2_edit.text():
            self.status_lbl.setText("⚠️ รหัสผ่านทั้งสองช่องไม่ตรงกัน")
            self.status_lbl.setStyleSheet("color: #B45309;")
            return
        if not pw and not self._keyfiles:
            self.status_lbl.setText("⚠️ กรุณาตั้งรหัสผ่าน หรือเลือกอย่างน้อย 1 Keyfile")
            self.status_lbl.setStyleSheet("color: #B45309;")
            return

        val = self.custom_size_spin.value()
        unit = self.size_unit_combo.currentText()
        total_bytes = val * (1024 * 1024 * 1024 if unit == "GB" else 1024 * 1024)
        if total_bytes < 1024 * 1024 or total_bytes > 32 * 1024 * 1024 * 1024:
            self.status_lbl.setText("⚠️ ขนาดต้องอยู่ระหว่าง 1 MB ถึง 32 GB")
            return

        cipher: VeraCryptCipher = self.cipher_combo.currentData()
        hash_alg: VeraCryptHash = self.hash_combo.currentData()
        if hash_alg.is_argon2 and cipher.xts_total_key_bytes > 64:
            self.status_lbl.setText("⚠️ Argon2id รองรับเฉพาะอัลกอริทึมเดี่ยว (AES-256 / Serpent-256 / Twofish-256)")
            self.status_lbl.setStyleSheet("color: #B45309;")
            return

        self.create_btn.setEnabled(False)
        self.cancel_btn.setEnabled(False)
        self.progress.setVisible(True)
        self.progress.setValue(2)
        self.status_lbl.setText("กำลังเข้ารหัส Header และฟอร์แมตพื้นที่โวลุ่มด้วย XTS...")
        self.status_lbl.setStyleSheet("color: #059669;")

        self._worker = _CreateWorker(
            dest_path=dest,
            total_bytes=total_bytes,
            password=pw,
            cipher=cipher,
            hash_alg=hash_alg,
            pim=self.pim_spin.value(),
            keyfiles=list(self._keyfiles),
            label=self.label_edit.text().strip() or "VERAPOCKET",
        )
        self._worker.progress_sig.connect(self.progress.setValue)
        self._worker.finished_ok.connect(self._on_ok)
        self._worker.finished_err.connect(self._on_err)
        self._worker.start()

    def _on_ok(self, path: str) -> None:
        self.created_path = path
        self.accept()

    def _on_err(self, msg: str) -> None:
        self.progress.setVisible(False)
        self.create_btn.setEnabled(True)
        self.cancel_btn.setEnabled(True)
        self.status_lbl.setText(f"❌ สร้างคอนเทนเนอร์ไม่สำเร็จ: {msg}")
        self.status_lbl.setStyleSheet("color: #DC2626;")

    def done(self, r: int) -> None:
        self.pw_edit.clear()
        self.pw2_edit.clear()
        super().done(r)


class RenameEntryDialog(QDialog):
    def __init__(self, entry: VaultFileEntry, parent=None) -> None:
        super().__init__(parent)
        self.entry = entry
        self.new_name: str | None = None
        self.setWindowTitle("เปลี่ยนชื่อโฟลเดอร์" if entry.is_directory else "เปลี่ยนชื่อไฟล์")
        self.setMinimumWidth(420)

        layout = QVBoxLayout(self)
        layout.addWidget(QLabel(f"ชื่อเดิม: {entry.name}"))

        self.name_edit = QLineEdit(entry.name)
        layout.addWidget(self.name_edit)

        self.warn_lbl = QLabel("")
        self.warn_lbl.setStyleSheet("color: #B45309; font-size: 12px;")
        self.warn_lbl.setWordWrap(True)
        layout.addWidget(self.warn_lbl)

        self._orig_ext = entry.name[entry.name.rfind(".") :].lower() if (not entry.is_directory and "." in entry.name) else ""
        self.name_edit.textChanged.connect(self._check_ext)

        btn_row = QHBoxLayout()
        btn_row.addStretch(1)
        cancel = QPushButton("ยกเลิก")
        cancel.clicked.connect(self.reject)
        ok = QPushButton("บันทึกชื่อใหม่")
        ok.setObjectName("PrimaryBtn")
        ok.setDefault(True)
        ok.clicked.connect(self._confirm)
        btn_row.addWidget(cancel)
        btn_row.addWidget(ok)
        layout.addLayout(btn_row)

        # Select stem before extension for convenient desktop UX!
        if not entry.is_directory and "." in entry.name:
            self.name_edit.setSelection(0, entry.name.rfind("."))
        else:
            self.name_edit.selectAll()
        self.name_edit.setFocus()

    def _check_ext(self, text: str) -> None:
        if not self._orig_ext:
            self.warn_lbl.setText("")
            return
        cur_ext = text[text.rfind(".") :].lower() if "." in text else ""
        if cur_ext != self._orig_ext:
            self.warn_lbl.setText(f"⚠️ หมายเหตุ: นามสกุลเดิมคือ {self._orig_ext} การเปลี่ยนนามสกุลอาจทำให้เปิดไฟล์ไม่ได้")
        else:
            self.warn_lbl.setText("")

    def _confirm(self) -> None:
        cleaned = self.name_edit.text().strip()
        if not cleaned:
            self.warn_lbl.setText("⚠️ กรุณากรอกชื่อใหม่")
            return
        self.new_name = cleaned
        self.accept()


class MoveTargetDialog(QDialog):
    """Tree picker for selecting target destination folder inside the vault."""

    def __init__(self, fs: VaultFileSystem, excluded_paths: set[str], parent=None) -> None:
        super().__init__(parent)
        self.selected_dir: str | None = None
        self.setWindowTitle("เลือกโฟลเดอร์ปลายทางในโวลุ่ม")
        self.setMinimumSize(420, 400)

        layout = QVBoxLayout(self)
        layout.addWidget(QLabel("เลือกโฟลเดอร์ที่ต้องการย้ายไป:"))

        self.tree = QTreeWidget()
        self.tree.setHeaderHidden(True)
        root_item = QTreeWidgetItem(["📁 Root (/)"])
        root_item.setData(0, Qt.ItemDataRole.UserRole, "/")
        self.tree.addTopLevelItem(root_item)

        def populate(parent_item: QTreeWidgetItem, dir_path: str) -> None:
            try:
                for entry in fs.list_directory(dir_path):
                    if entry.is_directory and entry.path not in excluded_paths:
                        child = QTreeWidgetItem([f"📁 {entry.name}"])
                        child.setData(0, Qt.ItemDataRole.UserRole, entry.path)
                        parent_item.addChild(child)
                        populate(child, entry.path)
            except Exception:
                pass

        populate(root_item, "/")
        root_item.setExpanded(True)
        self.tree.setCurrentItem(root_item)
        layout.addWidget(self.tree, 1)

        btn_row = QHBoxLayout()
        btn_row.addStretch(1)
        cancel = QPushButton("ยกเลิก")
        cancel.clicked.connect(self.reject)
        ok = QPushButton("ย้ายมาที่นี่")
        ok.setObjectName("PrimaryBtn")
        ok.clicked.connect(self._accept_selected)
        btn_row.addWidget(cancel)
        btn_row.addWidget(ok)
        layout.addLayout(btn_row)

    def _accept_selected(self) -> None:
        item = self.tree.currentItem()
        if item is not None:
            self.selected_dir = item.data(0, Qt.ItemDataRole.UserRole)
            self.accept()


class _ShaWorker(QThread):
    done = Signal(str)

    def __init__(self, fs: VaultFileSystem, path: str) -> None:
        super().__init__()
        self._fs = fs
        self._path = path

    def run(self) -> None:
        try:
            h = hashlib.sha256()
            with self._fs.open_file_reader(self._path) as r:
                pos = 0
                while pos < r.size_bytes:
                    chunk = r.read_at(pos, 128 * 1024)
                    if not chunk:
                        break
                    h.update(chunk)
                    pos += len(chunk)
            self.done.emit(h.hexdigest())
        except Exception as e:
            self.done.emit(f"ข้อผิดพลาด: {e}")


class FileDetailsDialog(QDialog):
    """Rich file/folder details dialog showing Created + Modified dates, EXIF, folder totals, and streaming SHA-256."""

    def __init__(self, fs: VaultFileSystem, entry: VaultFileEntry, parent=None) -> None:
        super().__init__(parent)
        self._fs = fs
        self._entry = entry
        self._sha_worker: _ShaWorker | None = None

        self.setWindowTitle(f"ข้อมูล{'โฟลเดอร์' if entry.is_directory else 'ไฟล์'}: {entry.name}")
        self.setMinimumWidth(480)

        layout = QVBoxLayout(self)
        form = QFormLayout()
        form.setSpacing(8)

        def add_row(label: str, value: str) -> None:
            lbl = QLabel(value)
            lbl.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            lbl.setWordWrap(True)
            form.addRow(f"<b>{label}:</b>", lbl)

        add_row("ชื่อ", entry.name)
        add_row("ตำแหน่งในโวลุ่ม", entry.path)
        add_row("ประเภท", classify_file(entry.name, entry.is_directory))
        if not entry.is_directory:
            add_row("MIME Type", guess_mime_type(entry.name))
            add_row("ขนาดไฟล์", f"{format_bytes(entry.size_bytes)} ({entry.size_bytes:,} ไบต์)")
        else:
            files_cnt, dirs_cnt, total_sz = fs.compute_folder_stats(entry.path)
            add_row("เนื้อหาด้านใน", f"{files_cnt:,} ไฟล์, {dirs_cnt:,} โฟลเดอร์ย่อย")
            add_row("ขนาดรวม", f"{format_bytes(total_sz)} ({total_sz:,} ไบต์)")

        add_row("วันที่สร้าง", format_timestamp_full(entry.created_epoch_ms))
        add_row("วันที่แก้ไขล่าสุด", format_timestamp_full(entry.last_modified_epoch_ms))
        add_row("ระบบไฟล์ / Cluster", f"{fs.fs_kind.label} • Cluster #{entry.first_cluster}")

        # Inspect EXIF for images (RAM-only, up to 32 MB)
        if not entry.is_directory and is_image(entry.name) and entry.size_bytes <= 32 * 1024 * 1024:
            try:
                raw = fs.read_file(entry.path)
                exif_info = inspect_image_exif_from_bytes(raw)
                if "resolution" in exif_info:
                    add_row("ความละเอียดภาพ", exif_info["resolution"])
                if "exif_date" in exif_info:
                    add_row("วันที่ถ่าย (EXIF)", exif_info["exif_date"])
                if "camera" in exif_info:
                    add_row("อุปกรณ์ถ่ายภาพ", exif_info["camera"])
            except Exception:
                pass

        layout.addLayout(form)

        if not entry.is_directory:
            sha_box = QGroupBox("ตรวจสอบความถูกต้อง (SHA-256)")
            sha_lay = QVBoxLayout(sha_box)
            self.sha_lbl = QLabel("กดปุ่มด้านล่างเพื่อคำนวณค่าแฮชแบบสตรีม (ไม่สร้างไฟล์ชั่วคราว)")
            self.sha_lbl.setWordWrap(True)
            self.sha_lbl.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            self.sha_lbl.setFont(QFont("Consolas", 10))
            self.sha_btn = QPushButton("คำนวณ SHA-256")
            self.sha_btn.clicked.connect(self._compute_sha)
            sha_lay.addWidget(self.sha_lbl)
            sha_lay.addWidget(self.sha_btn)
            layout.addWidget(sha_box)

        btn_row = QHBoxLayout()
        btn_row.addStretch(1)
        close_btn = QPushButton("ปิด")
        close_btn.setObjectName("PrimaryBtn")
        close_btn.clicked.connect(self.accept)
        btn_row.addWidget(close_btn)
        layout.addLayout(btn_row)

    def _compute_sha(self) -> None:
        self.sha_btn.setEnabled(False)
        self.sha_lbl.setText("กำลังคำนวณ SHA-256...")
        self._sha_worker = _ShaWorker(self._fs, self._entry.path)
        self._sha_worker.done.connect(self._on_sha_done)
        self._sha_worker.start()

    def _on_sha_done(self, digest: str) -> None:
        self.sha_lbl.setText(digest)
        self.sha_btn.setEnabled(True)

    def wipe_and_close(self) -> None:
        if self._sha_worker is not None and self._sha_worker.isRunning():
            try:
                self._sha_worker.quit()
                self._sha_worker.wait(500)
            except Exception:
                pass
        self.reject()


class VolumeHealthDialog(QDialog):
    """Volume Health Inspector, WAL Rollback, Header Repair, and External .vcbak Backup/Restore."""

    def __init__(
        self,
        volume: GuardedVeraCryptVolume,
        fs: VaultFileSystem,
        on_changed: Callable[[], None],
        parent=None,
    ) -> None:
        super().__init__(parent)
        self._volume = volume
        self._fs = fs
        self._on_changed = on_changed

        self.setWindowTitle("สุขภาพโวลุ่ม & การกู้คืน Header (Anti-Corruption)")
        self.setMinimumWidth(560)

        layout = QVBoxLayout(self)
        self.info_lbl = QLabel()
        self.info_lbl.setWordWrap(True)
        layout.addWidget(self.info_lbl)

        self.usage_bar = QProgressBar()
        layout.addWidget(self.usage_bar)

        self.issues_list = QListWidget()
        self.issues_list.setMaximumHeight(130)
        layout.addWidget(self.issues_list)

        actions_box = QGroupBox("เครื่องมือซ่อมแซม & สำรอง Header")
        actions_lay = QVBoxLayout(actions_box)

        row1 = QHBoxLayout()
        self.scan_btn = QPushButton("ตรวจสุขภาพระบบไฟล์อีกครั้ง")
        self.scan_btn.clicked.connect(self._refresh)
        self.rollback_btn = QPushButton("Rollback Journal ค้าง")
        self.rollback_btn.clicked.connect(self._rollback_wal)
        row1.addWidget(self.scan_btn)
        row1.addWidget(self.rollback_btn)
        actions_lay.addLayout(row1)

        row2 = QHBoxLayout()
        self.repair_btn = QPushButton("ซ่อมแซม Header หลัก & สำรอง")
        self.repair_btn.clicked.connect(self._repair_headers)
        self.backup_btn = QPushButton("สำรอง Header (.vcbak)")
        self.backup_btn.clicked.connect(self._export_vcbak)
        self.restore_btn = QPushButton("กู้คืนจาก .vcbak")
        self.restore_btn.clicked.connect(self._restore_vcbak)
        row2.addWidget(self.repair_btn)
        row2.addWidget(self.backup_btn)
        row2.addWidget(self.restore_btn)
        actions_lay.addLayout(row2)

        layout.addWidget(actions_box)

        btn_row = QHBoxLayout()
        btn_row.addStretch(1)
        close_btn = QPushButton("ปิด")
        close_btn.setObjectName("PrimaryBtn")
        close_btn.clicked.connect(self.accept)
        btn_row.addWidget(close_btn)
        layout.addLayout(btn_row)

        self._refresh()

    def _refresh(self) -> None:
        st = self._volume.get_shield_status()
        rep = self._fs.inspect_integrity()

        pct = int((rep.used_bytes * 100) / max(1, rep.total_bytes))
        self.usage_bar.setValue(pct)
        self.usage_bar.setFormat(
            f"พื้นที่ใช้งาน {format_bytes(rep.used_bytes)} / {format_bytes(rep.total_bytes)} ({pct}%)"
        )

        status_icon = "✅ ระบบไฟล์สมบูรณ์ 100%" if rep.is_healthy else "⚠️ พบข้อสังเกตในระบบไฟล์"
        hdr_primary = "✅ ปกติ" if st.primary_header_valid else "❌ เสียหาย"
        hdr_backup = "✅ พร้อมใช้งาน" if st.embedded_backup_header_valid else "⚠️ ไม่พบ"
        wal_text = (
            f"⚠️ มีธุรกรรมค้าง ({st.pending_journal.operation_name})"
            if st.pending_journal
            else "✅ ไม่มีธุรกรรมค้าง"
        )
        self.info_lbl.setText(
            f"<h3>{status_icon}</h3>"
            f"<b>ระบบไฟล์:</b> {rep.fs_kind.label} • <b>ป้ายชื่อ:</b> {self._fs.volume_label}<br>"
            f"<b>การเข้ารหัส:</b> {st.cipher.display_name} • <b>Hash:</b> {st.hash_alg.display_name} • <b>PIM:</b> {st.pim}<br>"
            f"<b>จำนวน:</b> {rep.total_files:,} ไฟล์, {rep.total_directories:,} โฟลเดอร์<br>"
            f"<b>Header หลัก:</b> {hdr_primary} • <b>Embedded Backup Header:</b> {hdr_backup}<br>"
            f"<b>WAL Journal:</b> {wal_text}<br>"
            f"<b>Hidden Volume Protection:</b> {'🛡️ เปิดใช้งาน' if st.hidden_volume_protection_active else 'ไม่ได้เปิด'}"
        )

        self.issues_list.clear()
        if rep.issues:
            for iss in rep.issues:
                self.issues_list.addItem(f"⚠️ {iss}")
        else:
            self.issues_list.addItem("✅ ไม่พบ Cluster ชนกัน, ไม่พบ Orphan Cluster และ FAT Mirror ตรงกันสมบูรณ์")

        self.rollback_btn.setEnabled(st.pending_journal is not None)

    def _ask_password(self, prompt: str) -> str | None:
        dlg = QDialog(self)
        dlg.setWindowTitle("ยืนยันรหัสผ่านโวลุ่ม")
        lay = QVBoxLayout(dlg)
        lay.addWidget(QLabel(prompt))
        edit = QLineEdit()
        edit.setEchoMode(QLineEdit.EchoMode.Password)
        lay.addWidget(edit)
        row = QHBoxLayout()
        row.addStretch(1)
        c = QPushButton("ยกเลิก")
        c.clicked.connect(dlg.reject)
        ok = QPushButton("ยืนยัน")
        ok.setObjectName("PrimaryBtn")
        ok.clicked.connect(dlg.accept)
        row.addWidget(c)
        row.addWidget(ok)
        lay.addLayout(row)
        if dlg.exec() == QDialog.DialogCode.Accepted:
            val = edit.text()
            edit.clear()
            return val
        edit.clear()
        return None

    def _rollback_wal(self) -> None:
        try:
            restored = self._volume.rollback_interrupted_journal()
            QMessageBox.information(self, "Rollback สำเร็จ", f"กู้คืนเซกเตอร์เดิมสำเร็จ {restored} เซกเตอร์")
            self._refresh()
            self._on_changed()
        except Exception as e:
            QMessageBox.warning(self, "Rollback ไม่สำเร็จ", str(e))

    def _repair_headers(self) -> None:
        pw = self._ask_password("กรอกรหัสผ่านโวลุ่มเพื่อสร้างและเขียนซ่อมแซมทั้ง Primary & Backup Header:")
        if pw is None:
            return
        try:
            self._volume.repair_both_volume_headers(pw)
            QMessageBox.information(self, "ซ่อมแซมสำเร็จ", "ซ่อมแซมทั้ง Primary Header และ Embedded Backup Header เรียบร้อยแล้ว")
            self._refresh()
            self._on_changed()
        except Exception as e:
            QMessageBox.warning(self, "ซ่อมแซมไม่สำเร็จ", str(e))

    def _export_vcbak(self) -> None:
        pw = self._ask_password("กรอกรหัสผ่านโวลุ่มเพื่อสร้างไฟล์สำรอง Header (.vcbak):")
        if pw is None:
            return
        dest, _ = QFileDialog.getSaveFileName(
            self, "บันทึกไฟล์สำรอง Header", str(Path.home() / "header_backup.vcbak"), "VeraCrypt Header Backup (*.vcbak)"
        )
        if not dest:
            return
        try:
            data = self._volume.export_external_header_backup(pw)
            Path(dest).write_bytes(data)
            QMessageBox.information(self, "สำรองสำเร็จ", f"บันทึกไฟล์สำรอง Header (.vcbak) ที่:\n{dest}")
        except Exception as e:
            QMessageBox.warning(self, "สำรองไม่สำเร็จ", str(e))

    def _restore_vcbak(self) -> None:
        src, _ = QFileDialog.getOpenFileName(
            self, "เลือกไฟล์สำรอง Header (.vcbak)", "", "VeraCrypt Header Backup (*.vcbak);;All Files (*)"
        )
        if not src:
            return
        confirm = QMessageBox.question(
            self,
            "ยืนยันกู้คืน Header",
            f"ต้องการเขียนทับ Volume Header จากไฟล์ '{Path(src).name}' ใช่หรือไม่?",
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
        )
        if confirm != QMessageBox.StandardButton.Yes:
            return
        try:
            self._volume.restore_external_header_backup(Path(src).read_bytes())
            QMessageBox.information(self, "กู้คืนสำเร็จ", "กู้คืน Volume Header จาก .vcbak สำเร็จแล้ว")
            self._refresh()
            self._on_changed()
        except Exception as e:
            QMessageBox.warning(self, "กู้คืนไม่สำเร็จ", str(e))

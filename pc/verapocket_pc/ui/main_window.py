from __future__ import annotations

import gc
import io
import os
import time
from pathlib import Path

from PIL import Image, ImageOps
from PySide6.QtCore import QEvent, QSize, Qt, QTimer
from PySide6.QtGui import (
    QAction,
    QDragEnterEvent,
    QDropEvent,
    QImage,
    QKeySequence,
    QPixmap,
    QShortcut,
)
from PySide6.QtWidgets import (
    QAbstractItemView,
    QCheckBox,
    QComboBox,
    QDialog,
    QFileDialog,
    QFrame,
    QHBoxLayout,
    QHeaderView,
    QInputDialog,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMainWindow,
    QMenu,
    QMessageBox,
    QProgressBar,
    QPushButton,
    QSplitter,
    QStackedWidget,
    QStatusBar,
    QSystemTrayIcon,
    QTableWidget,
    QTableWidgetItem,
    QTreeWidget,
    QTreeWidgetItem,
    QVBoxLayout,
    QWidget,
)

from .. import APP_CREDIT, APP_NAME, APP_VERSION
from ..core.config import AppConfig
from ..core.media_classifier import (
    MediaCategory,
    classify_file,
    format_bytes,
    format_timestamp,
    is_image,
    is_pdf,
    is_text_file,
    is_video,
    matches_category,
)
from ..fs.base import VaultFileEntry, VaultFileSystem, normalize_vault_path, parent_path_of
from ..guard.volume import GuardedVeraCryptVolume, UncommittedJournalException
from .dialogs import (
    CreateContainerDialog,
    FileDetailsDialog,
    MoveTargetDialog,
    RenameEntryDialog,
    UnlockContainerDialog,
    VolumeHealthDialog,
)
from .theme import apply_soft_shadow, build_app_icon, build_shield_pixmap
from .viewers import (
    InAppPdfViewerDialog,
    InAppPhotoViewerDialog,
    InAppTextViewerDialog,
    InAppVideoPlayerDialog,
)


def _file_timestamps_ms(path: Path) -> tuple[int, int]:
    """Returns (last_modified_ms, created_ms) preserving original OS file dates."""
    st = path.stat()
    mod_ms = int(st.st_mtime * 1000)
    # On Windows st_ctime is real creation time; on macOS/Linux st_birthtime if available
    birth = getattr(st, "st_birthtime", None)
    if birth is not None and birth > 0:
        crt_ms = int(birth * 1000)
    elif os.name == "nt":
        crt_ms = int(st.st_ctime * 1000)
    else:
        crt_ms = mod_ms
    return mod_ms, (crt_ms if crt_ms > 0 else mod_ms)


def _entry_emoji(entry: VaultFileEntry) -> str:
    if entry.is_directory:
        return "📁"
    if is_image(entry.name):
        return "🖼️"
    if is_video(entry.name):
        return "🎬"
    if is_pdf(entry.name):
        return "📄"
    if is_text_file(entry.name):
        return "📝"
    return "📦"


class VeraPocketMainWindow(QMainWindow):
    def __init__(self, initial_container: str | None = None) -> None:
        super().__init__()
        self.config = AppConfig()
        self.volume: GuardedVeraCryptVolume | None = None
        self.fs: VaultFileSystem | None = None
        self.container_path: str | None = None
        self.current_path: str = "/"
        self._nav_history: list[str] = []
        self._current_entries: list[VaultFileEntry] = []
        self._filtered_entries: list[VaultFileEntry] = []
        self._active_category: MediaCategory = MediaCategory.ALL
        self._grid_mode: bool = False
        self._thumb_cache: dict[str, QPixmap] = {}
        self._active_vault_dialogs: list[QDialog] = []
        self._last_activity_ts = time.monotonic()

        self.setWindowTitle(f"{APP_NAME} v{APP_VERSION}")
        self.setWindowIcon(build_app_icon())
        self.resize(1240, 780)
        self.setMinimumSize(940, 620)
        self.setAcceptDrops(True)

        self.stack = QStackedWidget()
        self.setCentralWidget(self.stack)

        self.home_page = self._build_home_page()
        self.vault_page = self._build_vault_page()
        self.stack.addWidget(self.home_page)
        self.stack.addWidget(self.vault_page)

        self.status_bar = QStatusBar()
        self.setStatusBar(self.status_bar)
        self.status_bar.showMessage(f"{APP_NAME} v{APP_VERSION} • {APP_CREDIT} • 100% Offline Zero-Temp-File")

        self._setup_tray()
        self._setup_shortcuts()

        # Idle auto-lock timer
        self._idle_timer = QTimer(self)
        self._idle_timer.setInterval(15_000)
        self._idle_timer.timeout.connect(self._check_idle_lock)
        self._idle_timer.start()

        self._refresh_home_recents()

        if initial_container and Path(initial_container).is_file():
            QTimer.singleShot(150, lambda: self.open_unlock_dialog(initial_container))

    # ==========================================================================
    # System Tray (PC Counterpart of Android Lock Notification Bar)
    # ==========================================================================
    def _setup_tray(self) -> None:
        self.tray_icon: QSystemTrayIcon | None = None
        if QSystemTrayIcon.isSystemTrayAvailable():
            tray = QSystemTrayIcon(build_app_icon(), self)
            tray.setToolTip(f"{APP_NAME} — ล็อกอยู่")
            menu = QMenu()
            act_show = QAction("เปิดหน้าต่าง VeraPocket PC", self)
            act_show.triggered.connect(self._restore_window)
            act_lock = QAction("🔒 ล็อกโวลุ่มทันที (Lock)", self)
            act_lock.triggered.connect(self.lock_vault)
            act_quit = QAction("ปิดโปรแกรม", self)
            act_quit.triggered.connect(self.close)
            menu.addAction(act_show)
            menu.addAction(act_lock)
            menu.addSeparator()
            menu.addAction(act_quit)
            tray.setContextMenu(menu)
            tray.activated.connect(
                lambda reason: self._restore_window()
                if reason == QSystemTrayIcon.ActivationReason.DoubleClick
                else None
            )
            self.tray_icon = tray

    def _restore_window(self) -> None:
        self.showNormal()
        self.activateWindow()
        self.raise_()

    def _setup_shortcuts(self) -> None:
        QShortcut(QKeySequence("Ctrl+L"), self, activated=self.lock_vault)
        QShortcut(QKeySequence("F2"), self, activated=self._rename_selected)
        QShortcut(QKeySequence("Delete"), self, activated=self._delete_selected)
        QShortcut(QKeySequence("Alt+Return"), self, activated=self._details_selected)
        QShortcut(QKeySequence("Ctrl+F"), self, activated=lambda: self.search_edit.setFocus() if self.fs else None)
        QShortcut(QKeySequence("Backspace"), self, activated=self._go_up_if_not_typing)

    def _go_up_if_not_typing(self) -> None:
        if self.fs is not None and not isinstance(self.focusWidget(), QLineEdit):
            self._navigate_up()

    def _touch_activity(self) -> None:
        self._last_activity_ts = time.monotonic()

    def _check_idle_lock(self) -> None:
        if self.volume is None:
            return
        mins = self.config.auto_lock_idle_minutes
        if mins > 0 and (time.monotonic() - self._last_activity_ts) >= mins * 60:
            self.lock_vault(banner_msg=f"ล็อกโวลุ่มอัตโนมัติเนื่องจากไม่มีการใช้งานเกิน {mins} นาที")

    def changeEvent(self, event: QEvent) -> None:
        super().changeEvent(event)
        if event.type() == QEvent.Type.WindowStateChange:
            if self.isMinimized() and self.volume is not None and self.config.lock_on_minimize:
                self.lock_vault(banner_msg="ล็อกโวลุ่มอัตโนมัติเมื่อย่อหน้าต่าง")

    # ==========================================================================
    # Home Screen (Locked State)
    # ==========================================================================
    def _build_home_page(self) -> QWidget:
        page = QWidget()
        page.setObjectName("PageBg")
        outer = QVBoxLayout(page)
        outer.setContentsMargins(36, 28, 36, 24)
        outer.setSpacing(20)

        # Hero Card
        hero = QFrame()
        hero.setObjectName("HeroCard")
        apply_soft_shadow(hero, blur=24, y_offset=4, alpha=18)
        hero_lay = QHBoxLayout(hero)
        hero_lay.setContentsMargins(28, 24, 28, 24)
        hero_lay.setSpacing(20)

        icon_lbl = QLabel()
        icon_lbl.setPixmap(build_shield_pixmap(76))
        hero_lay.addWidget(icon_lbl)

        title_col = QVBoxLayout()
        title_col.setSpacing(6)
        h1 = QLabel(f"{APP_NAME}")
        h1.setStyleSheet("font-size: 26px; font-weight: 800; color: #064E3B;")
        sub = QLabel(
            "ตู้เซฟเข้ารหัส VeraCrypt ระดับเดสก์ท็อป • 100% ออฟไลน์ • ไม่สร้างไฟล์ชั่วคราวลงดิสก์ (Zero Temp File)\n"
            "รองรับ AES / Serpent / Twofish / Cascade, FAT12/16/32 & exFAT, WAL กันไฟล์พัง, ลากไฟล์ .hc มาวางเพื่อเปิดได้ทันที"
        )
        sub.setStyleSheet("color: #475569; font-size: 13px;")
        sub.setWordWrap(True)
        title_col.addWidget(h1)
        title_col.addWidget(sub)
        hero_lay.addLayout(title_col, 1)

        action_col = QVBoxLayout()
        action_col.setSpacing(10)
        open_btn = QPushButton("📂  เปิด VeraCrypt")
        open_btn.setObjectName("PrimaryBtn")
        open_btn.setMinimumSize(200, 44)
        open_btn.clicked.connect(self._browse_and_open_container)

        create_btn = QPushButton("➕  สร้างคอนเทนเนอร์ใหม่")
        create_btn.setMinimumSize(200, 40)
        create_btn.clicked.connect(self._open_create_dialog)

        action_col.addWidget(open_btn)
        action_col.addWidget(create_btn)
        hero_lay.addLayout(action_col)
        outer.addWidget(hero)

        # Middle split: Recent containers (left) + Security settings (right)
        mid = QHBoxLayout()
        mid.setSpacing(20)

        rec_card = QFrame()
        rec_card.setObjectName("Card")
        apply_soft_shadow(rec_card, blur=18, y_offset=3, alpha=14)
        rec_lay = QVBoxLayout(rec_card)
        rec_lay.setContentsMargins(20, 18, 20, 18)
        rec_lay.setSpacing(10)
        rec_hdr = QLabel("🕒 คอนเทนเนอร์ที่เปิดล่าสุด")
        rec_hdr.setStyleSheet("font-weight: 700; font-size: 15px; color: #0F172A;")
        rec_sub = QLabel("ดับเบิลคลิกเพื่อเปิด หรือลากไฟล์ .hc / .vc มาวางลงบนหน้าต่างนี้ได้ทันที")
        rec_sub.setStyleSheet("font-size: 12px; color: #64748B;")
        rec_lay.addWidget(rec_hdr)
        rec_lay.addWidget(rec_sub)

        self.recent_list = QListWidget()
        self.recent_list.setSpacing(3)
        self.recent_list.itemDoubleClicked.connect(self._on_recent_double_click)
        self.recent_list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.recent_list.customContextMenuRequested.connect(self._on_recent_context_menu)
        rec_lay.addWidget(self.recent_list, 1)
        mid.addWidget(rec_card, 3)

        sec_card = QFrame()
        sec_card.setObjectName("Card")
        apply_soft_shadow(sec_card, blur=18, y_offset=3, alpha=14)
        sec_lay = QVBoxLayout(sec_card)
        sec_lay.setContentsMargins(20, 18, 20, 18)
        sec_lay.setSpacing(12)
        sec_hdr = QLabel("🛡️ ตั้งค่าความปลอดภัยเดสก์ท็อป")
        sec_hdr.setStyleSheet("font-weight: 700; font-size: 15px; color: #047857;")
        sec_lay.addWidget(sec_hdr)

        idle_row = QHBoxLayout()
        idle_row.addWidget(QLabel("ล็อกอัตโนมัติเมื่อไม่ใช้งาน:"))
        self.idle_combo = QComboBox()
        for label, mins in (("ปิด", 0), ("5 นาที", 5), ("15 นาที", 15), ("30 นาที", 30)):
            self.idle_combo.addItem(label, mins)
        cur_idle = self.config.auto_lock_idle_minutes
        idx = next((i for i in range(self.idle_combo.count()) if self.idle_combo.itemData(i) == cur_idle), 2)
        self.idle_combo.setCurrentIndex(idx)
        self.idle_combo.currentIndexChanged.connect(self._on_idle_changed)
        idle_row.addWidget(self.idle_combo)
        sec_lay.addLayout(idle_row)

        self.lock_min_chk = QCheckBox("ล็อกโวลุ่มทันทีเมื่อย่อหน้าต่าง (Minimize)")
        self.lock_min_chk.setChecked(self.config.lock_on_minimize)
        self.lock_min_chk.toggled.connect(lambda v: setattr(self.config, "lock_on_minimize", v))
        sec_lay.addWidget(self.lock_min_chk)

        div = QFrame()
        div.setFrameShape(QFrame.Shape.HLine)
        div.setStyleSheet("background-color: #E2E8F0; max-height: 1px; border: none;")
        sec_lay.addWidget(div)

        info_bullets = QLabel(
            "• <b>Read-Only Shield</b> เปิดเป็นค่าเริ่มต้นทุกครั้งที่ Mount<br>"
            "• <b>Write-Ahead Journal (WAL)</b> กันไฟล์พังเมื่อไฟดับ/ดิสก์หลุด<br>"
            "• <b>System Tray Quick-Lock</b> กดล็อกด่วนจากมุมขวาล่าง Windows<br>"
            "• <b>รักษาวันที่เดิมของไฟล์</b> ทั้งตอนนำเข้าและส่งออก<br>"
            "• <b>ถามยืนยันก่อนลบเสมอ</b> ป้องกันกดพลาด<br>"
            "• <b>คีย์ลัด:</b> Ctrl+L (ล็อก), F2 (เปลี่ยนชื่อ), Alt+Enter (ข้อมูลไฟล์)"
        )
        info_bullets.setStyleSheet("color: #475569; font-size: 12px; line-height: 1.6;")
        info_bullets.setWordWrap(True)
        sec_lay.addWidget(info_bullets)
        sec_lay.addStretch(1)

        credit = QLabel(f"{APP_NAME} v{APP_VERSION} • {APP_CREDIT}")
        credit.setAlignment(Qt.AlignmentFlag.AlignCenter)
        credit.setStyleSheet("color: #059669; font-weight: 700; font-size: 12px;")
        sec_lay.addWidget(credit)

        mid.addWidget(sec_card, 2)
        outer.addLayout(mid, 1)
        return page

    def _on_idle_changed(self) -> None:
        self.config.auto_lock_idle_minutes = int(self.idle_combo.currentData())

    def _refresh_home_recents(self) -> None:
        self.recent_list.clear()
        recents = self.config.load_recent_containers()
        if not recents:
            placeholder = QListWidgetItem("ยังไม่มีประวัติการเปิดคอนเทนเนอร์ — กด 'เปิด VeraCrypt' หรือลากไฟล์ .hc มาวางที่นี่")
            placeholder.setFlags(Qt.ItemFlag.NoItemFlags)
            self.recent_list.addItem(placeholder)
            return
        for item in recents:
            exists = Path(item.file_path).exists()
            badge = "⚠️ WAL ค้าง • " if item.pending_journal else ""
            missing = " [ไม่พบไฟล์]" if not exists else ""
            text = f"🔐  {item.display_name}{missing}\n     {badge}{item.file_path}"
            li = QListWidgetItem(text)
            li.setData(Qt.ItemDataRole.UserRole, item.file_path)
            self.recent_list.addItem(li)

    def _on_recent_double_click(self, item: QListWidgetItem) -> None:
        fp = item.data(Qt.ItemDataRole.UserRole)
        if fp:
            self.open_unlock_dialog(fp)

    def _on_recent_context_menu(self, pos) -> None:
        item = self.recent_list.itemAt(pos)
        if not item:
            return
        fp = item.data(Qt.ItemDataRole.UserRole)
        if not fp:
            return
        menu = QMenu(self)
        act_open = menu.addAction("🔓 เปิดโวลุ่มนี้")
        act_rm = menu.addAction("นำออกจากรายการล่าสุด")
        chosen = menu.exec(self.recent_list.mapToGlobal(pos))
        if chosen == act_open:
            self.open_unlock_dialog(fp)
        elif chosen == act_rm:
            self.config.remove_recent(fp)
            self._refresh_home_recents()

    def _browse_and_open_container(self) -> None:
        path, _ = QFileDialog.getOpenFileName(
            self,
            "เลือกไฟล์คอนเทนเนอร์ VeraCrypt",
            str(Path.home()),
            "VeraCrypt Container (*.hc *.vc);;All Files (*)",
        )
        if path:
            self.open_unlock_dialog(path)

    def _open_create_dialog(self) -> None:
        dlg = CreateContainerDialog(self)
        if dlg.exec() == CreateContainerDialog.DialogCode.Accepted and dlg.created_path:
            self.config.add_or_update_recent(dlg.created_path)
            self._refresh_home_recents()
            ans = QMessageBox.question(
                self,
                "สร้างโวลุ่มสำเร็จ",
                f"สร้างคอนเทนเนอร์ '{Path(dlg.created_path).name}' สำเร็จแล้ว!\nต้องการปลดล็อกเปิดใช้งานทันทีหรือไม่?",
                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
            )
            if ans == QMessageBox.StandardButton.Yes:
                self.open_unlock_dialog(dlg.created_path)

    def open_unlock_dialog(self, file_path: str) -> None:
        if not Path(file_path).is_file():
            QMessageBox.warning(self, "ไม่พบไฟล์", f"ไม่พบไฟล์คอนเทนเนอร์:\n{file_path}")
            return
        dlg = UnlockContainerDialog(file_path, self.config.journal_dir, self)
        if dlg.exec() == UnlockContainerDialog.DialogCode.Accepted and dlg.unlocked_volume and dlg.unlocked_fs:
            self._enter_unlocked_session(file_path, dlg.unlocked_volume, dlg.unlocked_fs)

    # ==========================================================================
    # Unlocked Vault Split-Pane Desktop Explorer
    # ==========================================================================
    def _build_vault_page(self) -> QWidget:
        page = QWidget()
        page.setObjectName("PageBg")
        root = QVBoxLayout(page)
        root.setContentsMargins(14, 12, 14, 10)
        root.setSpacing(10)

        # Row 1: Sleek Unified Top Action Bar
        bar1 = QFrame()
        bar1.setObjectName("TopBar")
        apply_soft_shadow(bar1, blur=12, y_offset=2, alpha=10)
        b1 = QHBoxLayout(bar1)
        b1.setContentsMargins(12, 7, 12, 7)
        b1.setSpacing(4)

        self.back_btn = QPushButton("◀")
        self.back_btn.setObjectName("GhostBtn")
        self.back_btn.setFixedWidth(34)
        self.back_btn.setToolTip("ย้อนกลับ")
        self.back_btn.clicked.connect(self._navigate_back)

        self.up_btn = QPushButton("▲")
        self.up_btn.setObjectName("GhostBtn")
        self.up_btn.setFixedWidth(34)
        self.up_btn.setToolTip("ขึ้นโฟลเดอร์แม่ (Backspace)")
        self.up_btn.clicked.connect(self._navigate_up)

        self.vault_title_lbl = QLabel("Vault")
        self.vault_title_lbl.setStyleSheet("font-weight: 700; font-size: 14px; color: #064E3B; padding: 0 8px;")

        self.shield_btn = QPushButton("🛡️ Read-Only")
        self.shield_btn.setObjectName("ShieldReadOnly")
        self.shield_btn.setToolTip("คลิกเพื่อสลับระหว่าง Read-Only Shield และ Safe Write (WAL)")
        self.shield_btn.clicked.connect(self._toggle_shield_mode)

        self.import_files_btn = QPushButton("📥 นำเข้าไฟล์")
        self.import_files_btn.setObjectName("GhostBtn")
        self.import_files_btn.clicked.connect(self._import_files)
        self.import_dir_btn = QPushButton("📁+ โฟลเดอร์")
        self.import_dir_btn.setObjectName("GhostBtn")
        self.import_dir_btn.setToolTip("นำเข้าทั้งโฟลเดอร์")
        self.import_dir_btn.clicked.connect(self._import_folder)
        self.mkdir_btn = QPushButton("➕ โฟลเดอร์ใหม่")
        self.mkdir_btn.setObjectName("GhostBtn")
        self.mkdir_btn.clicked.connect(self._create_new_folder)
        self.note_btn = QPushButton("📝 โน้ตใหม่")
        self.note_btn.setObjectName("GhostBtn")
        self.note_btn.clicked.connect(self._create_new_note)
        self.health_btn = QPushButton("🩺 สุขภาพ")
        self.health_btn.setObjectName("GhostBtn")
        self.health_btn.clicked.connect(self._open_health_dialog)
        self.lock_btn = QPushButton("🔒 ล็อก (Ctrl+L)")
        self.lock_btn.setObjectName("DangerBtn")
        self.lock_btn.clicked.connect(lambda: self.lock_vault())

        b1.addWidget(self.back_btn)
        b1.addWidget(self.up_btn)
        b1.addWidget(self.vault_title_lbl, 1)
        b1.addWidget(self.shield_btn)
        b1.addSpacing(4)
        b1.addWidget(self.import_files_btn)
        b1.addWidget(self.import_dir_btn)
        b1.addWidget(self.mkdir_btn)
        b1.addWidget(self.note_btn)
        b1.addWidget(self.health_btn)
        b1.addSpacing(4)
        b1.addWidget(self.lock_btn)
        root.addWidget(bar1)

        # Row 2: Slim Breadcrumb + Pill Search + View toggle
        bar2 = QHBoxLayout()
        bar2.setSpacing(10)

        self.breadcrumb_frame = QFrame()
        self.breadcrumb_frame.setStyleSheet(
            "background-color: #FFFFFF; border: 1px solid #E2E8F0; border-radius: 10px;"
        )
        self.breadcrumb_lay = QHBoxLayout(self.breadcrumb_frame)
        self.breadcrumb_lay.setContentsMargins(10, 4, 10, 4)
        self.breadcrumb_lay.setSpacing(2)
        bar2.addWidget(self.breadcrumb_frame, 1)

        self.search_edit = QLineEdit()
        self.search_edit.setObjectName("SearchBox")
        self.search_edit.setPlaceholderText("🔍 ค้นหาไฟล์... (Ctrl+F)")
        self.search_edit.setFixedWidth(240)
        self.search_edit.setClearButtonEnabled(True)
        self.search_edit.textChanged.connect(self._apply_filters_and_render)

        self.search_all_chk = QCheckBox("ทุกโฟลเดอร์")
        self.search_all_chk.toggled.connect(self._apply_filters_and_render)

        self.view_toggle_btn = QPushButton("▦ ตารางรูปย่อ")
        self.view_toggle_btn.clicked.connect(self._toggle_view_mode)

        bar2.addWidget(self.search_edit)
        bar2.addWidget(self.search_all_chk)
        bar2.addWidget(self.view_toggle_btn)
        root.addLayout(bar2)

        # Split pane: Unified White Sidebar Card | Main File Explorer
        splitter = QSplitter(Qt.Orientation.Horizontal)

        sidebar = QFrame()
        sidebar.setObjectName("SidebarCard")
        side_lay = QVBoxLayout(sidebar)
        side_lay.setContentsMargins(12, 12, 12, 12)
        side_lay.setSpacing(8)

        lbl_tree = QLabel("โครงสร้างโฟลเดอร์")
        lbl_tree.setStyleSheet("font-size: 11.5px; font-weight: 700; color: #64748B; padding-left: 4px;")
        side_lay.addWidget(lbl_tree)
        self.folder_tree = QTreeWidget()
        self.folder_tree.setHeaderHidden(True)
        self.folder_tree.itemClicked.connect(self._on_tree_clicked)
        side_lay.addWidget(self.folder_tree, 3)

        sep1 = QFrame()
        sep1.setFrameShape(QFrame.Shape.HLine)
        sep1.setStyleSheet("background-color: #EDF1F7; max-height: 1px; border: none;")
        side_lay.addWidget(sep1)

        lbl_flt = QLabel("ประเภทไฟล์")
        lbl_flt.setStyleSheet("font-size: 11.5px; font-weight: 700; color: #64748B; padding-left: 4px;")
        side_lay.addWidget(lbl_flt)
        self.filter_list = QListWidget()
        self.filter_list.setFixedHeight(228)
        self.filter_list.setVerticalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        for cat in MediaCategory:
            icon = {
                MediaCategory.ALL: "📂",
                MediaCategory.IMAGE: "🖼️",
                MediaCategory.VIDEO: "🎬",
                MediaCategory.PDF: "📄",
                MediaCategory.DOCUMENT: "📝",
                MediaCategory.FOLDER: "📁",
            }[cat]
            it = QListWidgetItem(f"{icon}  {cat.value}")
            it.setData(Qt.ItemDataRole.UserRole, cat)
            self.filter_list.addItem(it)
        self.filter_list.setCurrentRow(0)
        self.filter_list.currentItemChanged.connect(self._on_filter_changed)
        side_lay.addWidget(self.filter_list)

        sep2 = QFrame()
        sep2.setFrameShape(QFrame.Shape.HLine)
        sep2.setStyleSheet("background-color: #EDF1F7; max-height: 1px; border: none;")
        side_lay.addWidget(sep2)

        # Clean integrated volume summary footer inside sidebar
        self.vol_meta_lbl = QLabel("")
        self.vol_meta_lbl.setStyleSheet("font-size: 11.5px; color: #475569; padding: 2px 4px;")
        self.vol_meta_lbl.setWordWrap(True)
        self.vol_space_bar = QProgressBar()
        side_lay.addWidget(self.vol_meta_lbl)
        side_lay.addWidget(self.vol_space_bar)

        splitter.addWidget(sidebar)

        # Right Main Explorer
        right_pane = QWidget()
        r_lay = QVBoxLayout(right_pane)
        r_lay.setContentsMargins(0, 0, 0, 0)
        r_lay.setSpacing(8)

        self.view_stack = QStackedWidget()

        # Table View (Clean gridless rows, full non-truncated dates!)
        self.file_table = QTableWidget(0, 5)
        self.file_table.setHorizontalHeaderLabels(
            ["ชื่อ", "ประเภท", "ขนาด", "วันที่แก้ไขล่าสุด", "วันที่สร้าง"]
        )
        self.file_table.setShowGrid(False)
        self.file_table.setAlternatingRowColors(True)
        self.file_table.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
        self.file_table.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.file_table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.file_table.verticalHeader().setVisible(False)
        self.file_table.verticalHeader().setDefaultSectionSize(38)
        hdr = self.file_table.horizontalHeader()
        hdr.setSectionResizeMode(0, QHeaderView.ResizeMode.Stretch)
        hdr.setSectionResizeMode(1, QHeaderView.ResizeMode.ResizeToContents)
        hdr.setSectionResizeMode(2, QHeaderView.ResizeMode.ResizeToContents)
        hdr.setSectionResizeMode(3, QHeaderView.ResizeMode.ResizeToContents)
        hdr.setSectionResizeMode(4, QHeaderView.ResizeMode.ResizeToContents)
        self.file_table.itemDoubleClicked.connect(self._on_table_double_click)
        self.file_table.itemSelectionChanged.connect(self._update_batch_bar)
        self.file_table.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.file_table.customContextMenuRequested.connect(self._on_table_context_menu)
        self.view_stack.addWidget(self.file_table)

        # Thumbnail Grid View
        self.file_grid = QListWidget()
        self.file_grid.setObjectName("CardList")
        self.file_grid.setViewMode(QListWidget.ViewMode.IconMode)
        self.file_grid.setResizeMode(QListWidget.ResizeMode.Adjust)
        self.file_grid.setMovement(QListWidget.Movement.Static)
        self.file_grid.setIconSize(QSize(112, 112))
        self.file_grid.setGridSize(QSize(144, 158))
        self.file_grid.setWordWrap(True)
        self.file_grid.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.file_grid.itemDoubleClicked.connect(self._on_grid_double_click)
        self.file_grid.itemSelectionChanged.connect(self._update_batch_bar)
        self.file_grid.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.file_grid.customContextMenuRequested.connect(self._on_grid_context_menu)
        self.view_stack.addWidget(self.file_grid)

        r_lay.addWidget(self.view_stack, 1)

        # Batch Selection Action Bar
        self.batch_bar = QFrame()
        self.batch_bar.setObjectName("BatchBar")
        bb = QHBoxLayout(self.batch_bar)
        bb.setContentsMargins(14, 7, 14, 7)
        bb.setSpacing(8)
        self.batch_lbl = QLabel("เลือก 0 รายการ")
        self.batch_lbl.setStyleSheet("font-weight: 700; color: #065F46;")
        bb.addWidget(self.batch_lbl, 1)

        self.batch_export_btn = QPushButton("📤 ส่งออกที่เลือก...")
        self.batch_export_btn.setObjectName("PrimaryBtn")
        self.batch_export_btn.clicked.connect(self._export_selected)
        self.batch_rename_btn = QPushButton("✏️ เปลี่ยนชื่อ (F2)")
        self.batch_rename_btn.clicked.connect(self._rename_selected)
        self.batch_move_btn = QPushButton("📁 ย้ายไป...")
        self.batch_move_btn.clicked.connect(self._move_selected)
        self.batch_details_btn = QPushButton("ℹ️ ข้อมูล")
        self.batch_details_btn.clicked.connect(self._details_selected)
        self.batch_delete_btn = QPushButton("🗑️ ลบ (Del)")
        self.batch_delete_btn.setObjectName("DangerBtn")
        self.batch_delete_btn.clicked.connect(self._delete_selected)

        for b in (
            self.batch_export_btn,
            self.batch_rename_btn,
            self.batch_move_btn,
            self.batch_details_btn,
            self.batch_delete_btn,
        ):
            bb.addWidget(b)
        self.batch_bar.setVisible(False)
        r_lay.addWidget(self.batch_bar)

        splitter.addWidget(right_pane)
        splitter.setSizes([260, 950])
        root.addWidget(splitter, 1)

        return page

    # ==========================================================================
    # Session Lifecycle
    # ==========================================================================
    def _enter_unlocked_session(
        self, file_path: str, volume: GuardedVeraCryptVolume, fs: VaultFileSystem
    ) -> None:
        self.lock_vault(silent=True)
        self.container_path = file_path
        self.volume = volume
        self.fs = fs
        self.current_path = "/"
        self._nav_history.clear()
        self._thumb_cache.clear()
        self.config.add_or_update_recent(file_path)
        self._touch_activity()

        name = Path(file_path).name
        self.vault_title_lbl.setText(f"🔓 {name}")
        self.setWindowTitle(f"{name} — {APP_NAME} v{APP_VERSION}")
        self.stack.setCurrentWidget(self.vault_page)

        if self.tray_icon is not None:
            self.tray_icon.setToolTip(f"{APP_NAME} — กำลังเปิด: {name} (คลิกขวาเพื่อล็อกทันที)")
            self.tray_icon.show()

        self._update_shield_ui()
        self._refresh_folder_tree()
        self._refresh_volume_summary()
        self._navigate_to("/", push_history=False)

        if volume.opened_via_backup_header:
            QMessageBox.warning(
                self,
                "เปิดผ่าน Embedded Backup Header",
                "Header หลักเสียหาย แอปจึงกู้เปิดผ่าน Embedded Backup Header ให้สำเร็จ!\n"
                "แนะนำให้เปิดเมนู '🩺 สุขภาพ' เพื่อกด 'ซ่อมแซม Header หลัก & สำรอง'",
            )

    def _exec_vault_dialog(self, dlg: QDialog) -> int:
        self._active_vault_dialogs.append(dlg)
        try:
            return dlg.exec()
        finally:
            if dlg in self._active_vault_dialogs:
                self._active_vault_dialogs.remove(dlg)

    def _close_all_vault_dialogs(self) -> None:
        # Close tracked vault dialogs first (newest on top) so viewers stop reading before XTS wipe
        for dlg in list(reversed(self._active_vault_dialogs)):
            try:
                wipe_fn = getattr(dlg, "wipe_and_close", None)
                if callable(wipe_fn):
                    wipe_fn()
                else:
                    dlg.reject()
                    dlg.close()
            except Exception:
                pass
        self._active_vault_dialogs.clear()

        # Catch any other open child QDialog (e.g. QInputDialog / QMessageBox) owned by main window
        for child in list(self.findChildren(QDialog)):
            try:
                if child.isVisible():
                    wipe_fn = getattr(child, "wipe_and_close", None)
                    if callable(wipe_fn):
                        wipe_fn()
                    else:
                        child.reject()
                        child.close()
            except Exception:
                pass

    def _clear_breadcrumbs(self) -> None:
        while self.breadcrumb_lay.count():
            it = self.breadcrumb_lay.takeAt(0)
            w = it.widget()
            if w is not None:
                w.deleteLater()

    def lock_vault(self, silent: bool = False, banner_msg: str | None = None) -> None:
        # 1. Immediately close & wipe all open viewer/vault child dialogs (Auto-Lock & Tray Lock safe)
        self._close_all_vault_dialogs()

        # 2. Wipe XTS keys, Serpent/Twofish subkeys, Master Key, and close container handle
        if self.volume is not None:
            try:
                self.volume.close()
            except Exception:
                pass
        self.volume = None
        self.fs = None
        self.container_path = None
        self.current_path = "/"
        self._nav_history.clear()
        self._current_entries.clear()
        self._filtered_entries.clear()
        self._thumb_cache.clear()
        self.file_table.setRowCount(0)
        self.file_grid.clear()
        self.folder_tree.clear()
        self._clear_breadcrumbs()
        self.search_edit.clear()
        self.vault_title_lbl.setText("Vault")
        self.vol_meta_lbl.clear()
        self.vol_space_bar.setValue(0)
        self.vol_space_bar.setFormat("")
        self.batch_bar.setVisible(False)
        self.stack.setCurrentWidget(self.home_page)
        self.setWindowTitle(f"{APP_NAME} v{APP_VERSION}")
        if self.tray_icon is not None:
            self.tray_icon.setToolTip(f"{APP_NAME} — ล็อกอยู่")
            self.tray_icon.hide()
        self._refresh_home_recents()
        gc.collect()
        if not silent:
            msg = banner_msg or "ล็อกโวลุ่ม ปิดหน้าต่างทั้งหมด และล้างกุญแจในหน่วยความจำเรียบร้อยแล้ว"
            self.status_bar.showMessage(f"🔒 {msg}", 8000)

    def _update_shield_ui(self) -> None:
        if self.volume is None:
            return
        ro = self.volume.is_read_only_shield_active
        if ro:
            self.shield_btn.setText("🛡️ Read-Only")
            self.shield_btn.setObjectName("ShieldReadOnly")
        else:
            self.shield_btn.setText("✏️ Safe Write")
            self.shield_btn.setObjectName("ShieldSafeWrite")
        self.shield_btn.style().unpolish(self.shield_btn)
        self.shield_btn.style().polish(self.shield_btn)

        can_write = not ro
        self.import_files_btn.setEnabled(can_write)
        self.import_dir_btn.setEnabled(can_write)
        self.mkdir_btn.setEnabled(can_write)
        self.note_btn.setEnabled(can_write)
        self._update_batch_bar()

    def _toggle_shield_mode(self) -> None:
        if self.volume is None:
            return
        self._touch_activity()
        target_ro = not self.volume.is_read_only_shield_active
        try:
            self.volume.set_read_only_shield(target_ro)
            self._update_shield_ui()
            if target_ro:
                self.status_bar.showMessage("🛡️ เปิดโหมด Read-Only Shield (อ่านอย่างเดียวปลอดภัย)", 5000)
            else:
                self.status_bar.showMessage("✏️ เปิดโหมด Safe Write (WAL Anti-Corruption พร้อมใช้งาน)", 5000)
        except UncommittedJournalException as e:
            QMessageBox.warning(
                self,
                "พบ WAL Journal ค้าง",
                f"{e}\n\nกรุณาเปิดเมนู '🩺 สุขภาพ' แล้วกด Rollback Journal ก่อนสลับเป็น Safe Write",
            )
        except Exception as e:
            QMessageBox.warning(self, "สลับโหมดไม่สำเร็จ", str(e))

    def _refresh_volume_summary(self) -> None:
        if self.volume is None or self.fs is None:
            return
        st = self.volume.get_shield_status()
        rep = self.fs.inspect_integrity()
        pct = int((rep.used_bytes * 100) / max(1, rep.total_bytes))
        self.vol_meta_lbl.setText(
            f"<b>{st.cipher.display_name}</b> • {st.hash_alg.display_name}<br>"
            f"ระบบไฟล์: <b>{rep.fs_kind.label}</b> • {rep.total_files} ไฟล์, {rep.total_directories} โฟลเดอร์"
        )
        self.vol_space_bar.setValue(pct)
        self.vol_space_bar.setFormat(f"{format_bytes(rep.used_bytes)} / {format_bytes(rep.total_bytes)} ({pct}%)")

    # ==========================================================================
    # Navigation, Breadcrumbs, Sidebar Tree & Filtering
    # ==========================================================================
    def _refresh_folder_tree(self) -> None:
        if self.fs is None:
            return
        self.folder_tree.clear()
        root_item = QTreeWidgetItem(["📁 Root (/)"])
        root_item.setData(0, Qt.ItemDataRole.UserRole, "/")
        self.folder_tree.addTopLevelItem(root_item)

        def populate(parent_item: QTreeWidgetItem, dir_path: str) -> None:
            try:
                for entry in self.fs.list_directory(dir_path):
                    if entry.is_directory:
                        child = QTreeWidgetItem([f"📁 {entry.name}"])
                        child.setData(0, Qt.ItemDataRole.UserRole, entry.path)
                        parent_item.addChild(child)
                        populate(child, entry.path)
            except Exception:
                pass

        populate(root_item, "/")
        root_item.setExpanded(True)

    def _on_tree_clicked(self, item: QTreeWidgetItem, _col: int) -> None:
        path = item.data(0, Qt.ItemDataRole.UserRole)
        if path:
            self._navigate_to(path)

    def _navigate_to(self, path: str, push_history: bool = True) -> None:
        if self.fs is None:
            return
        self._touch_activity()
        norm = normalize_vault_path(path)
        if push_history and norm != self.current_path:
            self._nav_history.append(self.current_path)
        try:
            self._current_entries = self.fs.list_directory(norm)
            self.current_path = norm
            self._rebuild_breadcrumbs()
            self._apply_filters_and_render()
            self.back_btn.setEnabled(bool(self._nav_history))
            self.up_btn.setEnabled(norm != "/")
        except Exception as e:
            QMessageBox.warning(self, "เปิดโฟลเดอร์ไม่สำเร็จ", str(e))

    def _navigate_back(self) -> None:
        if self._nav_history:
            prev = self._nav_history.pop()
            self._navigate_to(prev, push_history=False)

    def _navigate_up(self) -> None:
        if self.current_path != "/":
            self._navigate_to(parent_path_of(self.current_path))

    def _rebuild_breadcrumbs(self) -> None:
        while self.breadcrumb_lay.count():
            it = self.breadcrumb_lay.takeAt(0)
            w = it.widget()
            if w is not None:
                w.deleteLater()

        def make_crumb(text: str, target: str) -> QPushButton:
            b = QPushButton(text)
            b.setFlat(True)
            b.setStyleSheet(
                "QPushButton { background: transparent; border: none; padding: 2px 5px; color: #059669; font-weight: 700; }"
                "QPushButton:hover { background: #E2E8F0; border-radius: 4px; }"
            )
            b.clicked.connect(lambda: self._navigate_to(target))
            return b

        self.breadcrumb_lay.addWidget(make_crumb("Root (/)", "/"))
        segs = [s for s in self.current_path.strip("/").split("/") if s]
        running = ""
        for seg in segs:
            running += f"/{seg}"
            sep = QLabel("›")
            sep.setStyleSheet("color: #94A3B8; padding: 0 2px;")
            self.breadcrumb_lay.addWidget(sep)
            self.breadcrumb_lay.addWidget(make_crumb(seg, running))
        self.breadcrumb_lay.addStretch(1)

    def _on_filter_changed(self, current: QListWidgetItem | None, _prev) -> None:
        if current is None:
            return
        self._active_category = current.data(Qt.ItemDataRole.UserRole) or MediaCategory.ALL
        self._apply_filters_and_render()

    def _toggle_view_mode(self) -> None:
        self._grid_mode = not self._grid_mode
        if self._grid_mode:
            self.view_stack.setCurrentWidget(self.file_grid)
            self.view_toggle_btn.setText("☰ รายการละเอียด")
        else:
            self.view_stack.setCurrentWidget(self.file_table)
            self.view_toggle_btn.setText("▦ ตารางรูปย่อ")
        self._render_entries()

    def _apply_filters_and_render(self) -> None:
        if self.fs is None:
            return
        query = self.search_edit.text().strip()
        if query and self.search_all_chk.isChecked():
            base = self.fs.search_recursive(query, "/")
        else:
            base = self._current_entries

        q_low = query.lower()
        self._filtered_entries = [
            e
            for e in base
            if matches_category(e.name, e.is_directory, self._active_category)
            and (not q_low or q_low in e.name.lower())
        ]
        self._render_entries()

    def _render_entries(self) -> None:
        show_parent = bool(self.search_edit.text().strip() and self.search_all_chk.isChecked())

        # 1. Table view
        self.file_table.setRowCount(len(self._filtered_entries))
        for row, entry in enumerate(self._filtered_entries):
            display_name = f"{_entry_emoji(entry)}  {entry.name}"
            if show_parent:
                display_name += f"   ({parent_path_of(entry.path)})"
            it_name = QTableWidgetItem(display_name)
            it_name.setData(Qt.ItemDataRole.UserRole, entry)
            it_type = QTableWidgetItem(classify_file(entry.name, entry.is_directory))
            it_size = QTableWidgetItem("-" if entry.is_directory else format_bytes(entry.size_bytes))
            it_size.setTextAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
            it_mod = QTableWidgetItem(format_timestamp(entry.last_modified_epoch_ms))
            it_crt = QTableWidgetItem(format_timestamp(entry.created_epoch_ms))

            self.file_table.setItem(row, 0, it_name)
            self.file_table.setItem(row, 1, it_type)
            self.file_table.setItem(row, 2, it_size)
            self.file_table.setItem(row, 3, it_mod)
            self.file_table.setItem(row, 4, it_crt)

        # 2. Grid view (only render thumbnails when in grid mode for instant speed)
        if self._grid_mode:
            self.file_grid.clear()
            for entry in self._filtered_entries:
                li = QListWidgetItem(entry.name)
                li.setData(Qt.ItemDataRole.UserRole, entry)
                li.setToolTip(
                    f"{entry.name}\n{classify_file(entry.name, entry.is_directory)}"
                    f" • {format_bytes(entry.size_bytes) if not entry.is_directory else ''}\n"
                    f"แก้ไข: {format_timestamp(entry.last_modified_epoch_ms)}"
                )
                pm = self._get_grid_thumbnail(entry)
                if pm is not None:
                    li.setIcon(pm)
                self.file_grid.addItem(li)

        self._update_batch_bar()
        self.status_bar.showMessage(
            f"{self.current_path} — {len(self._filtered_entries)} รายการ"
            f" ({'Read-Only Shield' if (self.volume and self.volume.is_read_only_shield_active) else 'Safe Write WAL'})"
        )

    def _get_grid_thumbnail(self, entry: VaultFileEntry) -> QPixmap | None:
        if entry.path in self._thumb_cache:
            return self._thumb_cache[entry.path]
        if not entry.is_directory and is_image(entry.name) and entry.size_bytes <= 18 * 1024 * 1024 and self.fs:
            try:
                raw = self.fs.read_file(entry.path)
                with Image.open(io.BytesIO(raw)) as pil:
                    pil = ImageOps.exif_transpose(pil)
                    pil.thumbnail((112, 112))
                    rgba = pil.convert("RGBA")
                    qimg = QImage(rgba.tobytes("raw", "RGBA"), rgba.width, rgba.height, rgba.width * 4, QImage.Format.Format_RGBA8888)
                    pm = QPixmap.fromImage(qimg.copy())
                    self._thumb_cache[entry.path] = pm
                    return pm
            except Exception:
                pass
        # Clean generated placeholder tile
        pm = QPixmap(112, 112)
        pm.fill(Qt.GlobalColor.transparent)
        return build_shield_pixmap(64) if entry.is_directory else None

    def _selected_entries(self) -> list[VaultFileEntry]:
        if self._grid_mode:
            return [it.data(Qt.ItemDataRole.UserRole) for it in self.file_grid.selectedItems() if it.data(Qt.ItemDataRole.UserRole)]
        rows = sorted({idx.row() for idx in self.file_table.selectedIndexes()})
        out: list[VaultFileEntry] = []
        for r in rows:
            it = self.file_table.item(r, 0)
            if it is not None:
                e = it.data(Qt.ItemDataRole.UserRole)
                if e is not None:
                    out.append(e)
        return out

    def _update_batch_bar(self) -> None:
        sel = self._selected_entries()
        self.batch_bar.setVisible(bool(sel))
        if not sel:
            return
        can_write = self.volume is not None and not self.volume.is_read_only_shield_active
        self.batch_lbl.setText(f"เลือกอยู่ {len(sel)} รายการ")
        self.batch_rename_btn.setEnabled(can_write and len(sel) == 1)
        self.batch_details_btn.setEnabled(len(sel) == 1)
        self.batch_move_btn.setEnabled(can_write)
        self.batch_delete_btn.setEnabled(can_write)

    # ==========================================================================
    # Open / Preview (100% Zero Temp File!)
    # ==========================================================================
    def _on_table_double_click(self, item: QTableWidgetItem) -> None:
        first = self.file_table.item(item.row(), 0)
        if first:
            entry = first.data(Qt.ItemDataRole.UserRole)
            if entry:
                self._open_entry(entry)

    def _on_grid_double_click(self, item: QListWidgetItem) -> None:
        entry = item.data(Qt.ItemDataRole.UserRole)
        if entry:
            self._open_entry(entry)

    def _open_entry(self, entry: VaultFileEntry) -> None:
        if self.fs is None or self.volume is None:
            return
        self._touch_activity()
        if entry.is_directory:
            self._navigate_to(entry.path)
            return

        if is_image(entry.name):
            imgs = [e for e in self._filtered_entries if not e.is_directory and is_image(e.name)]
            if entry not in imgs:
                imgs = [entry]
            idx = imgs.index(entry)
            self._exec_vault_dialog(
                InAppPhotoViewerDialog(self.fs, imgs, idx, lambda e: self._export_entries([e]), self)
            )
            return

        if is_video(entry.name):
            vids = [e for e in self._filtered_entries if not e.is_directory and is_video(e.name)]
            if entry not in vids:
                vids = [entry]
            idx = vids.index(entry)
            self._exec_vault_dialog(
                InAppVideoPlayerDialog(self.fs, vids, idx, lambda e: self._export_entries([e]), self)
            )
            return

        if is_pdf(entry.name):
            self._exec_vault_dialog(
                InAppPdfViewerDialog(self.fs, entry, lambda e: self._export_entries([e]), self)
            )
            return

        if is_text_file(entry.name) or entry.size_bytes <= 256 * 1024:
            # Inspect first 4KB for null bytes to check if UTF-8 text
            try:
                head = self.fs.read_file(entry.path)[:4096]
                if is_text_file(entry.name) or b"\x00" not in head:
                    can_edit = not self.volume.is_read_only_shield_active
                    self._exec_vault_dialog(
                        InAppTextViewerDialog(
                            self.fs,
                            entry,
                            can_edit,
                            on_saved=self._reload_current_dir,
                            on_export=lambda e: self._export_entries([e]),
                            parent=self,
                        )
                    )
                    return
            except Exception:
                pass

        # Binary / other file -> open Rich Details Dialog (with export + SHA-256)
        self._exec_vault_dialog(FileDetailsDialog(self.fs, entry, self))

    # ==========================================================================
    # Context Menus
    # ==========================================================================
    def _on_table_context_menu(self, pos) -> None:
        self._show_entry_context_menu(self.file_table.viewport().mapToGlobal(pos))

    def _on_grid_context_menu(self, pos) -> None:
        self._show_entry_context_menu(self.file_grid.viewport().mapToGlobal(pos))

    def _show_entry_context_menu(self, global_pos) -> None:
        sel = self._selected_entries()
        if not sel:
            return
        can_write = self.volume is not None and not self.volume.is_read_only_shield_active
        menu = QMenu(self)
        act_open = menu.addAction("👁️ เปิดดู" if len(sel) == 1 else "เปิดรายการแรก")
        act_export = menu.addAction(f"📤 ส่งออกไปยังโฟลเดอร์... ({len(sel)} รายการ)")
        menu.addSeparator()
        act_rename = menu.addAction("✏️ เปลี่ยนชื่อ (F2)")
        act_rename.setEnabled(can_write and len(sel) == 1)
        act_move = menu.addAction("📁 ย้ายไปยังโฟลเดอร์...")
        act_move.setEnabled(can_write)
        act_details = menu.addAction("ℹ️ ข้อมูลไฟล์/โฟลเดอร์ (Alt+Enter)")
        act_details.setEnabled(len(sel) == 1)
        menu.addSeparator()
        act_delete = menu.addAction(f"🗑️ ลบ ({len(sel)} รายการ)...")
        act_delete.setEnabled(can_write)

        chosen = menu.exec(global_pos)
        if chosen == act_open:
            self._open_entry(sel[0])
        elif chosen == act_export:
            self._export_entries(sel)
        elif chosen == act_rename:
            self._rename_selected()
        elif chosen == act_move:
            self._move_selected()
        elif chosen == act_details:
            self._details_selected()
        elif chosen == act_delete:
            self._delete_selected()

    # ==========================================================================
    # Import, Export (with Preserved Dates!), MkDir, Note, Rename, Move, Delete
    # ==========================================================================
    def _require_safe_write(self) -> bool:
        if self.volume is None or self.fs is None:
            return False
        if self.volume.is_read_only_shield_active:
            QMessageBox.information(
                self,
                "โหมด Read-Only เปิดอยู่",
                "กรุณากดปุ่ม '🛡️ Read-Only' ด้านบนเพื่อสลับเป็น '✏️ Safe Write' ก่อนแก้ไขโวลุ่มครับ",
            )
            return False
        return True

    def _import_files(self) -> None:
        if not self._require_safe_write():
            return
        paths, _ = QFileDialog.getOpenFileNames(self, "เลือกไฟล์ที่ต้องการนำเข้า (เลือกได้หลายไฟล์)")
        if paths:
            self._import_host_paths([Path(p) for p in paths])

    def _import_folder(self) -> None:
        if not self._require_safe_write():
            return
        folder = QFileDialog.getExistingDirectory(self, "เลือกโฟลเดอร์ที่ต้องการนำเข้าทั้งโฟลเดอร์")
        if folder:
            self._import_host_paths([Path(folder)])

    def _import_host_paths(self, host_paths: list[Path]) -> None:
        if not self._require_safe_write() or self.fs is None:
            return
        self._touch_activity()
        imported_count = 0
        try:
            def import_one(src: Path, vault_dir: str) -> None:
                nonlocal imported_count
                name = src.name
                target = f"/{name}" if vault_dir == "/" else f"{vault_dir}/{name}"
                if src.is_dir():
                    try:
                        self.fs.create_directory(target)
                    except IOError:
                        pass  # Folder may already exist
                    for child in sorted(src.iterdir()):
                        import_one(child, target)
                elif src.is_file():
                    mod_ms, crt_ms = _file_timestamps_ms(src)
                    data = src.read_bytes()
                    self.fs.write_file(
                        target, data, last_modified_epoch_ms=mod_ms, created_epoch_ms=crt_ms
                    )
                    imported_count += 1

            for p in host_paths:
                import_one(p, self.current_path)

            self._reload_current_dir(refresh_tree=True)
            self.status_bar.showMessage(
                f"✅ นำเข้าสำเร็จ {imported_count} ไฟล์ (รักษาวันที่เดิมของไฟล์ครบถ้วน)", 6000
            )
        except Exception as e:
            self._reload_current_dir(refresh_tree=True)
            QMessageBox.warning(self, "นำเข้าไม่สำเร็จ", str(e))

    def _export_selected(self) -> None:
        sel = self._selected_entries()
        if sel:
            self._export_entries(sel)

    def _export_entries(self, entries: list[VaultFileEntry]) -> None:
        if self.fs is None or not entries:
            return
        self._touch_activity()
        dest_dir = QFileDialog.getExistingDirectory(self, "เลือกโฟลเดอร์ปลายทางสำหรับส่งออก")
        if not dest_dir:
            return
        dest_root = Path(dest_dir)
        exported_count = 0
        try:
            def unique_path(parent: Path, name: str) -> Path:
                cand = parent / name
                if not cand.exists():
                    return cand
                stem = cand.stem
                suf = cand.suffix
                n = 1
                while True:
                    c2 = parent / f"{stem} ({n}){suf}"
                    if not c2.exists():
                        return c2
                    n += 1

            def export_one(entry: VaultFileEntry, host_dir: Path) -> None:
                nonlocal exported_count
                if entry.is_directory:
                    sub = host_dir / entry.name
                    sub.mkdir(parents=True, exist_ok=True)
                    for child in self.fs.list_directory(entry.path):
                        export_one(child, sub)
                else:
                    out_file = unique_path(host_dir, entry.name)
                    with self.fs.open_file_reader(entry.path) as r, open(out_file, "wb") as fp:
                        pos = 0
                        while pos < r.size_bytes:
                            chunk = r.read_at(pos, 128 * 1024)
                            if not chunk:
                                break
                            fp.write(chunk)
                            pos += len(chunk)
                    # Restore exact original file modification timestamp!
                    if entry.last_modified_epoch_ms > 0:
                        ts = entry.last_modified_epoch_ms / 1000.0
                        try:
                            os.utime(out_file, (ts, ts))
                        except Exception:
                            pass
                    exported_count += 1

            for e in entries:
                export_one(e, dest_root)

            self.status_bar.showMessage(
                f"📤 ส่งออกสำเร็จ {exported_count} ไฟล์ ไปที่ {dest_dir} (คืนวันที่เดิมเรียบร้อย)", 7000
            )
            QMessageBox.information(
                self,
                "ส่งออกสำเร็จ",
                f"ส่งออกเรียบร้อย {exported_count} ไฟล์ ไปยัง:\n{dest_dir}\n(รักษาชื่อไฟล์และวันที่เดิมครบถ้วน)",
            )
        except Exception as e:
            QMessageBox.warning(self, "ส่งออกไม่สำเร็จ", str(e))

    def _create_new_folder(self) -> None:
        if not self._require_safe_write() or self.fs is None:
            return
        name, ok = QInputDialog.getText(self, "สร้างโฟลเดอร์ใหม่", "ชื่อโฟลเดอร์:")
        if not ok or not name.strip():
            return
        target = f"/{name.strip()}" if self.current_path == "/" else f"{self.current_path}/{name.strip()}"
        try:
            self.fs.create_directory(target)
            self._reload_current_dir(refresh_tree=True)
        except Exception as e:
            QMessageBox.warning(self, "สร้างโฟลเดอร์ไม่สำเร็จ", str(e))

    def _create_new_note(self) -> None:
        if not self._require_safe_write() or self.fs is None:
            return
        name, ok = QInputDialog.getText(self, "สร้างบันทึกข้อความใหม่", "ชื่อไฟล์โน้ต (.txt):", text="note.txt")
        if not ok or not name.strip():
            return
        fname = name.strip()
        if "." not in fname:
            fname += ".txt"
        target = f"/{fname}" if self.current_path == "/" else f"{self.current_path}/{fname}"
        try:
            self.fs.write_file(target, b"")
            self._reload_current_dir()
            entries = self.fs.list_directory(self.current_path)
            created = next((e for e in entries if e.name.lower() == fname.lower()), None)
            if created:
                self._open_entry(created)
        except Exception as e:
            QMessageBox.warning(self, "สร้างโน้ตไม่สำเร็จ", str(e))

    def _rename_selected(self) -> None:
        if not self._require_safe_write() or self.fs is None:
            return
        sel = self._selected_entries()
        if len(sel) != 1:
            return
        entry = sel[0]
        dlg = RenameEntryDialog(entry, self)
        if self._exec_vault_dialog(dlg) == RenameEntryDialog.DialogCode.Accepted and dlg.new_name:
            try:
                self.fs.rename(entry.path, dlg.new_name)
                self._reload_current_dir(refresh_tree=entry.is_directory)
                self.status_bar.showMessage(f"✏️ เปลี่ยนชื่อเป็น '{dlg.new_name}' สำเร็จ", 5000)
            except Exception as e:
                QMessageBox.warning(self, "เปลี่ยนชื่อไม่สำเร็จ", str(e))

    def _move_selected(self) -> None:
        if not self._require_safe_write() or self.fs is None:
            return
        sel = self._selected_entries()
        if not sel:
            return
        excluded = {e.path for e in sel if e.is_directory}
        dlg = MoveTargetDialog(self.fs, excluded, self)
        if self._exec_vault_dialog(dlg) == MoveTargetDialog.DialogCode.Accepted and dlg.selected_dir is not None:
            try:
                for e in sel:
                    self.fs.move(e.path, dlg.selected_dir)
                self._reload_current_dir(refresh_tree=True)
                self.status_bar.showMessage(f"📁 ย้าย {len(sel)} รายการไปยัง {dlg.selected_dir} สำเร็จ", 5000)
            except Exception as e:
                self._reload_current_dir(refresh_tree=True)
                QMessageBox.warning(self, "ย้ายไม่สำเร็จ", str(e))

    def _details_selected(self) -> None:
        if self.fs is None:
            return
        sel = self._selected_entries()
        if len(sel) == 1:
            self._exec_vault_dialog(FileDetailsDialog(self.fs, sel[0], self))

    def _delete_selected(self) -> None:
        if not self._require_safe_write() or self.fs is None:
            return
        sel = self._selected_entries()
        if not sel:
            return
        # Mandatory confirmation on EVERY delete!
        if len(sel) == 1:
            msg = f"ยืนยันการลบ '{sel[0].name}' ออกจากโวลุ่มอย่างถาวรใช่หรือไม่?\n(การลบไม่สามารถย้อนกลับได้)"
        else:
            preview = "\n".join(f"• {e.name}" for e in sel[:8])
            if len(sel) > 8:
                preview += f"\n...และอีก {len(sel) - 8} รายการ"
            msg = f"ยืนยันการลบทั้งหมด {len(sel)} รายการออกจากโวลุ่มอย่างถาวรใช่หรือไม่?\n\n{preview}"
        ans = QMessageBox.warning(
            self,
            "ยืนยันการลบ",
            msg,
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
            QMessageBox.StandardButton.No,
        )
        if ans != QMessageBox.StandardButton.Yes:
            return
        try:
            any_dir = any(e.is_directory for e in sel)
            for e in sel:
                self.fs.delete(e.path)
                self._thumb_cache.pop(e.path, None)
            self._reload_current_dir(refresh_tree=any_dir)
            self.status_bar.showMessage(f"🗑️ ลบสำเร็จ {len(sel)} รายการ", 5000)
        except Exception as e:
            self._reload_current_dir(refresh_tree=True)
            QMessageBox.warning(self, "ลบไม่สำเร็จ", str(e))

    def _open_health_dialog(self) -> None:
        if self.volume is None or self.fs is None:
            return
        self._exec_vault_dialog(
            VolumeHealthDialog(self.volume, self.fs, on_changed=self._refresh_volume_summary, parent=self)
        )

    def _reload_current_dir(self, refresh_tree: bool = False) -> None:
        if self.fs is None:
            return
        if refresh_tree:
            self._refresh_folder_tree()
        self._navigate_to(self.current_path, push_history=False)
        self._refresh_volume_summary()

    # ==========================================================================
    # Desktop Drag & Drop (Home -> Open .hc/.vc | Unlocked -> Import Files/Folders!)
    # ==========================================================================
    def dragEnterEvent(self, event: QDragEnterEvent) -> None:
        if event.mimeData().hasUrls():
            event.acceptProposedAction()

    def dropEvent(self, event: QDropEvent) -> None:
        urls = event.mimeData().urls()
        local_paths = [Path(u.toLocalFile()) for u in urls if u.isLocalFile()]
        if not local_paths:
            return
        if self.fs is None:
            # Home screen: open the dropped container file
            first = local_paths[0]
            if first.is_file():
                self.open_unlock_dialog(str(first))
        else:
            # Unlocked vault: import all dropped files/folders preserving timestamps!
            self._import_host_paths(local_paths)

    def closeEvent(self, event) -> None:
        self.lock_vault(silent=True)
        super().closeEvent(event)

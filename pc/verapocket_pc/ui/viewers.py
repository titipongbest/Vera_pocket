from __future__ import annotations

import io
from typing import Callable

import pypdfium2 as pdfium
from PIL import Image, ImageOps
from PySide6.QtCore import QIODevice, Qt, QUrl
from PySide6.QtGui import QFont, QImage, QKeyEvent, QPixmap, QTransform, QWheelEvent
from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
from PySide6.QtMultimediaWidgets import QVideoWidget
from PySide6.QtWidgets import (
    QDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QMessageBox,
    QPlainTextEdit,
    QPushButton,
    QScrollArea,
    QSlider,
    QSpinBox,
    QVBoxLayout,
    QWidget,
)

from ..fs.base import VaultFileEntry, VaultFileReader, VaultFileSystem


def _pil_to_qpixmap(img: Image.Image) -> QPixmap:
    rgb = img.convert("RGBA")
    data = rgb.tobytes("raw", "RGBA")
    qimg = QImage(data, rgb.width, rgb.height, rgb.width * 4, QImage.Format.Format_RGBA8888)
    return QPixmap.fromImage(qimg.copy())


def _format_ms(ms: int) -> str:
    total_sec = max(0, ms // 1000)
    h = total_sec // 3600
    m = (total_sec % 3600) // 60
    s = total_sec % 60
    return f"{h}:{m:02d}:{s:02d}" if h > 0 else f"{m:02d}:{s:02d}"


# ==============================================================================
# 1. Zero-Temp-File In-App Photo Viewer (with Keyboard ←/→, Zoom, Rotate, Export)
# ==============================================================================
class InAppPhotoViewerDialog(QDialog):
    def __init__(
        self,
        fs: VaultFileSystem,
        siblings: list[VaultFileEntry],
        initial_index: int,
        on_export: Callable[[VaultFileEntry], None],
        parent=None,
    ) -> None:
        super().__init__(parent)
        self._fs = fs
        self._siblings = siblings
        self._index = max(0, min(initial_index, len(siblings) - 1))
        self._on_export = on_export
        self._base_pixmap: QPixmap | None = None
        self._zoom = 1.0
        self._fit_mode = True
        self._rotation = 0

        self.setWindowTitle("ดูรูปภาพใน RAM (Zero Temp File)")
        self.resize(1040, 740)

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        # Top toolbar
        top = QFrame()
        top.setStyleSheet("background-color: #FFFFFF; border-bottom: 1px solid #DCE3EC;")
        top_lay = QHBoxLayout(top)
        top_lay.setContentsMargins(12, 8, 12, 8)

        self.title_lbl = QLabel()
        self.title_lbl.setStyleSheet("font-weight: 700; font-size: 14px; color: #111827;")
        self.counter_lbl = QLabel()
        self.counter_lbl.setStyleSheet("color: #059669; font-size: 12px;")

        top_lay.addWidget(self.title_lbl, 1)
        top_lay.addWidget(self.counter_lbl)

        self.prev_btn = QPushButton("◀ ก่อนหน้า")
        self.prev_btn.clicked.connect(self._prev)
        self.next_btn = QPushButton("ถัดไป ▶")
        self.next_btn.clicked.connect(self._next)
        self.zoom_out_btn = QPushButton("−")
        self.zoom_out_btn.setFixedWidth(34)
        self.zoom_out_btn.clicked.connect(lambda: self._adjust_zoom(0.8))
        self.fit_btn = QPushButton("พอดีจอ")
        self.fit_btn.clicked.connect(self._reset_fit)
        self.zoom_in_btn = QPushButton("+")
        self.zoom_in_btn.setFixedWidth(34)
        self.zoom_in_btn.clicked.connect(lambda: self._adjust_zoom(1.25))
        self.rot_btn = QPushButton("↻ หมุน")
        self.rot_btn.clicked.connect(self._rotate)
        self.export_btn = QPushButton("ส่งออก")
        self.export_btn.clicked.connect(lambda: self._on_export(self._siblings[self._index]))
        close_btn = QPushButton("ปิด")
        close_btn.clicked.connect(self.accept)

        for b in (
            self.prev_btn,
            self.next_btn,
            self.zoom_out_btn,
            self.fit_btn,
            self.zoom_in_btn,
            self.rot_btn,
            self.export_btn,
            close_btn,
        ):
            top_lay.addWidget(b)
        root.addWidget(top)

        # Scrollable dark image canvas
        self.scroll = QScrollArea()
        self.scroll.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.scroll.setWidgetResizable(False)
        self.scroll.setStyleSheet("background-color: #E9EEF5; border: none;")
        self.img_label = QLabel()
        self.img_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.scroll.setWidget(self.img_label)
        root.addWidget(self.scroll, 1)

        self._load_current()

    def _load_current(self) -> None:
        entry = self._siblings[self._index]
        self.title_lbl.setText(entry.name)
        self.counter_lbl.setText(f"{self._index + 1} / {len(self._siblings)}")
        self.prev_btn.setEnabled(self._index > 0)
        self.next_btn.setEnabled(self._index < len(self._siblings) - 1)
        self._fit_mode = True
        self._zoom = 1.0
        self._rotation = 0
        try:
            raw = self._fs.read_file(entry.path)
            with Image.open(io.BytesIO(raw)) as pil_img:
                fixed = ImageOps.exif_transpose(pil_img)
                self._base_pixmap = _pil_to_qpixmap(fixed)
            self._render_pixmap()
        except Exception as e:
            self._base_pixmap = None
            self.img_label.setText(f"ไม่สามารถแสดงรูปภาพนี้ได้:\n{e}")
            self.img_label.adjustSize()

    def _render_pixmap(self) -> None:
        if self._base_pixmap is None:
            return
        pm = self._base_pixmap
        if self._rotation % 360 != 0:
            pm = pm.transformed(QTransform().rotate(self._rotation), Qt.TransformationMode.SmoothTransformation)
        if self._fit_mode:
            vp = self.scroll.viewport().size()
            scaled = pm.scaled(
                max(64, vp.width() - 16),
                max(64, vp.height() - 16),
                Qt.AspectRatioMode.KeepAspectRatio,
                Qt.TransformationMode.SmoothTransformation,
            )
            self.img_label.setPixmap(scaled)
            self.img_label.resize(scaled.size())
        else:
            w = max(32, int(pm.width() * self._zoom))
            h = max(32, int(pm.height() * self._zoom))
            scaled = pm.scaled(
                w, h, Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.SmoothTransformation
            )
            self.img_label.setPixmap(scaled)
            self.img_label.resize(scaled.size())

    def _adjust_zoom(self, factor: float) -> None:
        if self._base_pixmap is None:
            return
        if self._fit_mode:
            cur_pm = self.img_label.pixmap()
            self._zoom = (cur_pm.width() / max(1, self._base_pixmap.width())) if cur_pm else 1.0
            self._fit_mode = False
        self._zoom = max(0.1, min(6.0, self._zoom * factor))
        self._render_pixmap()

    def _reset_fit(self) -> None:
        self._fit_mode = True
        self._render_pixmap()

    def _rotate(self) -> None:
        self._rotation = (self._rotation + 90) % 360
        self._render_pixmap()

    def _prev(self) -> None:
        if self._index > 0:
            self._index -= 1
            self._load_current()

    def _next(self) -> None:
        if self._index < len(self._siblings) - 1:
            self._index += 1
            self._load_current()

    def resizeEvent(self, event) -> None:
        super().resizeEvent(event)
        if self._fit_mode:
            self._render_pixmap()

    def wheelEvent(self, event: QWheelEvent) -> None:
        if event.angleDelta().y() > 0:
            self._adjust_zoom(1.15)
        elif event.angleDelta().y() < 0:
            self._adjust_zoom(0.87)

    def keyPressEvent(self, event: QKeyEvent) -> None:
        k = event.key()
        if k == Qt.Key.Key_Left:
            self._prev()
        elif k == Qt.Key.Key_Right:
            self._next()
        elif k in (Qt.Key.Key_Plus, Qt.Key.Key_Equal):
            self._adjust_zoom(1.2)
        elif k == Qt.Key.Key_Minus:
            self._adjust_zoom(0.83)
        elif k == Qt.Key.Key_0:
            self._reset_fit()
        elif k == Qt.Key.Key_R:
            self._rotate()
        else:
            super().keyPressEvent(event)

    def wipe_memory(self) -> None:
        self._base_pixmap = None
        self.img_label.setPixmap(QPixmap())
        self.img_label.clear()
        self._siblings.clear()
        self.title_lbl.clear()
        self.counter_lbl.clear()

    def wipe_and_close(self) -> None:
        self.wipe_memory()
        self.reject()

    def done(self, r: int) -> None:
        self.wipe_memory()
        super().done(r)

    def closeEvent(self, event) -> None:
        self.wipe_memory()
        super().closeEvent(event)


# ==============================================================================
# 2. Zero-Temp-File In-App Video Player (QtMultimedia + Seekable RAM QIODevice)
# ==============================================================================
class VaultRamIODevice(QIODevice):
    """Random-access read-only QIODevice streaming decrypted XTS sectors directly to QMediaPlayer."""

    def __init__(self, reader: VaultFileReader, parent=None) -> None:
        super().__init__(parent)
        self._reader = reader
        self._pos = 0

    def isSequential(self) -> bool:
        return False

    def size(self) -> int:
        return self._reader.size_bytes

    def bytesAvailable(self) -> int:
        return max(0, self._reader.size_bytes - self._pos)

    def seek(self, pos: int) -> bool:
        if pos < 0 or pos > self._reader.size_bytes:
            return False
        self._pos = pos
        return super().seek(pos)

    def readData(self, maxlen: int) -> bytes:
        if maxlen <= 0 or self._pos >= self._reader.size_bytes:
            return b""
        chunk = self._reader.read_at(self._pos, maxlen)
        self._pos += len(chunk)
        return chunk

    def writeData(self, data: bytes) -> int:
        return -1

    def close(self) -> None:
        super().close()
        try:
            self._reader.close()
        except Exception:
            pass


class InAppVideoPlayerDialog(QDialog):
    """Desktop Video Player with zero temp files on disk, scrubbing, ±5s skip, mute, and fullscreen toggle."""

    def __init__(
        self,
        fs: VaultFileSystem,
        siblings: list[VaultFileEntry],
        initial_index: int,
        on_export: Callable[[VaultFileEntry], None],
        parent=None,
    ) -> None:
        super().__init__(parent)
        self._fs = fs
        self._siblings = siblings
        self._index = max(0, min(initial_index, len(siblings) - 1))
        self._on_export = on_export
        self._io_dev: VaultRamIODevice | None = None
        self._slider_pressed = False
        self._duration_ms = 0

        self.setWindowTitle("เครื่องเล่นวิดีโอใน RAM (Zero Temp File)")
        self.resize(1060, 680)

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        # Top header
        self.top_bar = QFrame()
        self.top_bar.setStyleSheet("background-color: #FFFFFF; border-bottom: 1px solid #DCE3EC;")
        top_lay = QHBoxLayout(self.top_bar)
        top_lay.setContentsMargins(12, 8, 12, 8)
        self.title_lbl = QLabel()
        self.title_lbl.setStyleSheet("font-weight: 700; font-size: 14px;")
        self.hint_lbl = QLabel("Space: เล่น/หยุด • ←/→: ±5 วิ • F: เต็มจอ • M: ปิดเสียง")
        self.hint_lbl.setStyleSheet("color: #059669; font-size: 11px;")
        export_btn = QPushButton("ส่งออก")
        export_btn.clicked.connect(lambda: self._on_export(self._siblings[self._index]))
        close_btn = QPushButton("ปิด")
        close_btn.clicked.connect(self.accept)
        top_lay.addWidget(self.title_lbl, 1)
        top_lay.addWidget(self.hint_lbl)
        top_lay.addWidget(export_btn)
        top_lay.addWidget(close_btn)
        root.addWidget(self.top_bar)

        # Video canvas
        self.video_widget = QVideoWidget()
        self.video_widget.setStyleSheet("background-color: #000000;")
        root.addWidget(self.video_widget, 1)

        # Bottom controls
        self.ctrl_bar = QFrame()
        self.ctrl_bar.setStyleSheet("background-color: #FFFFFF; border-top: 1px solid #DCE3EC;")
        ctrl_lay = QVBoxLayout(self.ctrl_bar)
        ctrl_lay.setContentsMargins(14, 8, 14, 10)
        ctrl_lay.setSpacing(6)

        self.seek_slider = QSlider(Qt.Orientation.Horizontal)
        self.seek_slider.setRange(0, 0)
        self.seek_slider.sliderPressed.connect(lambda: setattr(self, "_slider_pressed", True))
        self.seek_slider.sliderReleased.connect(self._on_slider_released)
        self.seek_slider.sliderMoved.connect(self._on_slider_moved)
        ctrl_lay.addWidget(self.seek_slider)

        row = QHBoxLayout()
        self.time_lbl = QLabel("00:00 / 00:00")
        self.time_lbl.setStyleSheet("color: #475569; font-family: Consolas, monospace;")
        row.addWidget(self.time_lbl)

        row.addStretch(1)
        self.prev_btn = QPushButton("⏮")
        self.prev_btn.setFixedWidth(38)
        self.prev_btn.clicked.connect(self._prev_video)
        self.rew_btn = QPushButton("-5 วิ")
        self.rew_btn.clicked.connect(lambda: self._skip(-5000))
        self.play_btn = QPushButton("⏸ หยุด")
        self.play_btn.setObjectName("PrimaryBtn")
        self.play_btn.clicked.connect(self._toggle_play)
        self.fwd_btn = QPushButton("+5 วิ")
        self.fwd_btn.clicked.connect(lambda: self._skip(5000))
        self.next_btn = QPushButton("⏭")
        self.next_btn.setFixedWidth(38)
        self.next_btn.clicked.connect(self._next_video)
        for b in (self.prev_btn, self.rew_btn, self.play_btn, self.fwd_btn, self.next_btn):
            row.addWidget(b)

        row.addStretch(1)
        self.mute_btn = QPushButton("🔊")
        self.mute_btn.setFixedWidth(38)
        self.mute_btn.clicked.connect(self._toggle_mute)
        self.vol_slider = QSlider(Qt.Orientation.Horizontal)
        self.vol_slider.setRange(0, 100)
        self.vol_slider.setValue(100)
        self.vol_slider.setFixedWidth(90)
        self.vol_slider.valueChanged.connect(self._on_volume_changed)
        self.fs_btn = QPushButton("⛶ เต็มจอ")
        self.fs_btn.clicked.connect(self._toggle_fullscreen)

        row.addWidget(self.mute_btn)
        row.addWidget(self.vol_slider)
        row.addWidget(self.fs_btn)
        ctrl_lay.addLayout(row)
        root.addWidget(self.ctrl_bar)

        # QtMultimedia setup
        self.audio_output = QAudioOutput(self)
        self.audio_output.setVolume(1.0)
        self.player = QMediaPlayer(self)
        self.player.setAudioOutput(self.audio_output)
        self.player.setVideoOutput(self.video_widget)
        self.player.positionChanged.connect(self._on_position_changed)
        self.player.durationChanged.connect(self._on_duration_changed)
        self.player.playbackStateChanged.connect(self._on_state_changed)
        self.player.errorOccurred.connect(self._on_player_error)

        self._open_current()

    def _open_current(self) -> None:
        self.player.stop()
        if self._io_dev is not None:
            self._io_dev.close()
            self._io_dev = None
        entry = self._siblings[self._index]
        self.title_lbl.setText(f"🎬 {entry.name} ({self._index + 1}/{len(self._siblings)})")
        self.prev_btn.setEnabled(self._index > 0)
        self.next_btn.setEnabled(self._index < len(self._siblings) - 1)
        try:
            reader = self._fs.open_file_reader(entry.path)
            dev = VaultRamIODevice(reader, self)
            dev.open(QIODevice.OpenModeFlag.ReadOnly)
            self._io_dev = dev
            self.player.setSourceDevice(dev, QUrl(f"verapocket:///{entry.name}"))
            self.player.play()
        except Exception as e:
            QMessageBox.warning(self, "เปิดวิดีโอไม่สำเร็จ", str(e))

    def _on_duration_changed(self, dur: int) -> None:
        self._duration_ms = max(0, dur)
        self.seek_slider.setRange(0, self._duration_ms)
        self.time_lbl.setText(f"{_format_ms(self.player.position())} / {_format_ms(self._duration_ms)}")

    def _on_position_changed(self, pos: int) -> None:
        if not self._slider_pressed:
            self.seek_slider.setValue(pos)
            self.time_lbl.setText(f"{_format_ms(pos)} / {_format_ms(self._duration_ms)}")

    def _on_slider_moved(self, val: int) -> None:
        self.time_lbl.setText(f"{_format_ms(val)} / {_format_ms(self._duration_ms)}")

    def _on_slider_released(self) -> None:
        self._slider_pressed = False
        self.player.setPosition(self.seek_slider.value())

    def _on_state_changed(self, state: QMediaPlayer.PlaybackState) -> None:
        if state == QMediaPlayer.PlaybackState.PlayingState:
            self.play_btn.setText("⏸ หยุด")
        else:
            self.play_btn.setText("▶ เล่น")

    def _on_player_error(self, _err, err_str: str) -> None:
        self.hint_lbl.setText(f"⚠️ {err_str or 'Codec ไม่รองรับ — ลองส่งออกเพื่อเปิดภายนอก'}")
        self.hint_lbl.setStyleSheet("color: #DC2626; font-size: 11px;")

    def _toggle_play(self) -> None:
        if self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
            self.player.pause()
        else:
            self.player.play()

    def _skip(self, delta_ms: int) -> None:
        target = max(0, min(self._duration_ms, self.player.position() + delta_ms))
        self.player.setPosition(target)

    def _toggle_mute(self) -> None:
        muted = not self.audio_output.isMuted()
        self.audio_output.setMuted(muted)
        self.mute_btn.setText("🔇" if muted else "🔊")

    def _on_volume_changed(self, val: int) -> None:
        self.audio_output.setVolume(val / 100.0)
        if val == 0:
            self.mute_btn.setText("🔇")
        elif not self.audio_output.isMuted():
            self.mute_btn.setText("🔊")

    def _toggle_fullscreen(self) -> None:
        if self.isFullScreen():
            self.showNormal()
            self.fs_btn.setText("⛶ เต็มจอ")
        else:
            self.showFullScreen()
            self.fs_btn.setText("🗗 ย่อจอ")

    def _prev_video(self) -> None:
        if self._index > 0:
            self._index -= 1
            self._open_current()

    def _next_video(self) -> None:
        if self._index < len(self._siblings) - 1:
            self._index += 1
            self._open_current()

    def keyPressEvent(self, event: QKeyEvent) -> None:
        k = event.key()
        if k == Qt.Key.Key_Space:
            self._toggle_play()
        elif k == Qt.Key.Key_Left:
            self._skip(-5000)
        elif k == Qt.Key.Key_Right:
            self._skip(5000)
        elif k == Qt.Key.Key_F:
            self._toggle_fullscreen()
        elif k == Qt.Key.Key_M:
            self._toggle_mute()
        elif k == Qt.Key.Key_Escape and self.isFullScreen():
            self._toggle_fullscreen()
        else:
            super().keyPressEvent(event)

    def wipe_memory(self) -> None:
        try:
            if self.isFullScreen():
                self.showNormal()
        except Exception:
            pass
        try:
            self.player.stop()
            self.player.setSource(QUrl())
        except Exception:
            pass
        if self._io_dev is not None:
            try:
                self._io_dev.close()
            except Exception:
                pass
            self._io_dev = None
        self._siblings.clear()
        self.title_lbl.clear()

    def wipe_and_close(self) -> None:
        self.wipe_memory()
        self.reject()

    def done(self, r: int) -> None:
        self.wipe_memory()
        super().done(r)

    def closeEvent(self, event) -> None:
        self.wipe_memory()
        super().closeEvent(event)


# ==============================================================================
# 3. Zero-Temp-File In-App PDF Viewer (pypdfium2 + Uniform Tall-Page Support + 1px Hairline)
# ==============================================================================
class InAppPdfViewerDialog(QDialog):
    """RAM-only PDF viewer using PDFium with zero distortion on tall pages and 1px hairline page dividers."""

    def __init__(
        self,
        fs: VaultFileSystem,
        entry: VaultFileEntry,
        on_export: Callable[[VaultFileEntry], None],
        parent=None,
    ) -> None:
        super().__init__(parent)
        self._fs = fs
        self._entry = entry
        self._on_export = on_export
        self._pdf_bytes: bytes = b""
        self._doc = None
        self._zoom = 1.0
        self._page_widgets: list[QWidget] = []

        self.setWindowTitle(f"อ่าน PDF ใน RAM: {entry.name}")
        self.resize(980, 780)

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        top = QFrame()
        top.setStyleSheet("background-color: #FFFFFF; border-bottom: 1px solid #DCE3EC;")
        top_lay = QHBoxLayout(top)
        top_lay.setContentsMargins(12, 8, 12, 8)

        self.title_lbl = QLabel(f"📄 {entry.name}")
        self.title_lbl.setStyleSheet("font-weight: 700; font-size: 14px;")
        top_lay.addWidget(self.title_lbl, 1)

        self.page_spin = QSpinBox()
        self.page_spin.setMinimum(1)
        self.page_spin.valueChanged.connect(self._jump_to_page)
        self.page_total_lbl = QLabel("/ 0")
        self.page_total_lbl.setStyleSheet("color: #059669; font-weight: 600;")

        zoom_out = QPushButton("−")
        zoom_out.setFixedWidth(34)
        zoom_out.clicked.connect(lambda: self._set_zoom(self._zoom * 0.85))
        self.zoom_lbl = QLabel("100%")
        self.zoom_lbl.setFixedWidth(48)
        self.zoom_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        zoom_in = QPushButton("+")
        zoom_in.setFixedWidth(34)
        zoom_in.clicked.connect(lambda: self._set_zoom(self._zoom * 1.18))
        export_btn = QPushButton("ส่งออก")
        export_btn.clicked.connect(lambda: self._on_export(self._entry))
        close_btn = QPushButton("ปิด")
        close_btn.clicked.connect(self.accept)

        top_lay.addWidget(QLabel("หน้า:"))
        top_lay.addWidget(self.page_spin)
        top_lay.addWidget(self.page_total_lbl)
        top_lay.addWidget(zoom_out)
        top_lay.addWidget(self.zoom_lbl)
        top_lay.addWidget(zoom_in)
        top_lay.addWidget(export_btn)
        top_lay.addWidget(close_btn)
        root.addWidget(top)

        self.scroll = QScrollArea()
        self.scroll.setWidgetResizable(True)
        self.scroll.setAlignment(Qt.AlignmentFlag.AlignHCenter)
        self.scroll.setStyleSheet("background-color: #E5EAF0; border: none;")

        self.pages_container = QWidget()
        self.pages_container.setStyleSheet("background-color: #E5EAF0;")
        self.pages_layout = QVBoxLayout(self.pages_container)
        self.pages_layout.setContentsMargins(0, 8, 0, 16)
        self.pages_layout.setSpacing(0)
        self.pages_layout.setAlignment(Qt.AlignmentFlag.AlignHCenter | Qt.AlignmentFlag.AlignTop)
        self.scroll.setWidget(self.pages_container)
        root.addWidget(self.scroll, 1)

        self._load_pdf()

    def _load_pdf(self) -> None:
        try:
            self._pdf_bytes = self._fs.read_file(self._entry.path)
            self._doc = pdfium.PdfDocument(self._pdf_bytes)
            n = len(self._doc)
            self.page_spin.setRange(1, max(1, n))
            self.page_total_lbl.setText(f"/ {n}")
            self._render_all_pages()
        except Exception as e:
            err = QLabel(f"❌ ไม่สามารถเปิดไฟล์ PDF ได้: {e}")
            err.setStyleSheet("color: #DC2626; padding: 24px;")
            self.pages_layout.addWidget(err)

    def _clear_pages(self) -> None:
        self._page_widgets.clear()
        while self.pages_layout.count():
            item = self.pages_layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()

    def _render_all_pages(self) -> None:
        if self._doc is None:
            return
        self._clear_pages()
        target_width = int(860 * self._zoom)
        total_pages = len(self._doc)

        for idx in range(total_pages):
            page = self._doc[idx]
            pw, ph = page.get_size()
            pw = max(1.0, float(pw))
            ph = max(1.0, float(ph))
            # Strict uniform scale (no non-uniform squishing on very tall or wide pages!)
            scale = target_width / pw
            # Split very tall pages seamlessly into vertical tiles (max 4096 px per QPixmap)
            if ph * scale > 4096:
                scale = min(scale, 16000.0 / ph)
            pil_img = page.render(scale=scale).to_pil()
            page.close()

            page_holder = QWidget()
            p_lay = QVBoxLayout(page_holder)
            p_lay.setContentsMargins(0, 0, 0, 0)
            p_lay.setSpacing(0)

            img_w, img_h = pil_img.size
            tile_h = 2048
            top_y = 0
            while top_y < img_h:
                bot_y = min(img_h, top_y + tile_h)
                crop = pil_img.crop((0, top_y, img_w, bot_y))
                lbl = QLabel()
                lbl.setPixmap(_pil_to_qpixmap(crop))
                lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
                lbl.setStyleSheet("background-color: #FFFFFF;")
                p_lay.addWidget(lbl)
                top_y = bot_y

            # Single crisp 1px hairline divider between consecutive pages
            if idx < total_pages - 1:
                sep = QFrame()
                sep.setFixedHeight(1)
                sep.setStyleSheet("background-color: #CBD5E1;")
                p_lay.addWidget(sep)

            self._page_widgets.append(page_holder)
            self.pages_layout.addWidget(page_holder)

    def _set_zoom(self, new_zoom: float) -> None:
        self._zoom = max(0.4, min(3.0, new_zoom))
        self.zoom_lbl.setText(f"{int(self._zoom * 100)}%")
        self._render_all_pages()

    def _jump_to_page(self, page_num: int) -> None:
        idx = page_num - 1
        if 0 <= idx < len(self._page_widgets):
            self.scroll.ensureWidgetVisible(self._page_widgets[idx], 0, 0)

    def wipe_memory(self) -> None:
        self._clear_pages()
        if self._doc is not None:
            try:
                self._doc.close()
            except Exception:
                pass
            self._doc = None
        self._pdf_bytes = b""
        self.title_lbl.clear()

    def wipe_and_close(self) -> None:
        self.wipe_memory()
        self.reject()

    def done(self, r: int) -> None:
        self.wipe_memory()
        super().done(r)

    def closeEvent(self, event) -> None:
        self.wipe_memory()
        super().closeEvent(event)


# ==============================================================================
# 4. Zero-Temp-File In-App Text / Code Viewer & Editor
# ==============================================================================
class InAppTextViewerDialog(QDialog):
    def __init__(
        self,
        fs: VaultFileSystem,
        entry: VaultFileEntry,
        can_modify: bool,
        on_saved: Callable[[], None],
        on_export: Callable[[VaultFileEntry], None],
        parent=None,
    ) -> None:
        super().__init__(parent)
        self._fs = fs
        self._entry = entry
        self._can_modify = can_modify
        self._on_saved = on_saved

        self.setWindowTitle(f"แก้ไข/ดูข้อความ: {entry.name}")
        self.resize(820, 620)

        lay = QVBoxLayout(self)
        top = QHBoxLayout()
        lbl = QLabel(f"📝 {entry.path}" + (" (Read-Only)" if not can_modify else ""))
        lbl.setStyleSheet("font-weight: 700; color: #059669;")
        top.addWidget(lbl, 1)

        export_btn = QPushButton("ส่งออก")
        export_btn.clicked.connect(lambda: on_export(entry))
        top.addWidget(export_btn)

        if can_modify:
            save_btn = QPushButton("💾 บันทึก (Ctrl+S)")
            save_btn.setObjectName("PrimaryBtn")
            save_btn.clicked.connect(self._save)
            top.addWidget(save_btn)

        close_btn = QPushButton("ปิด")
        close_btn.clicked.connect(self.accept)
        top.addWidget(close_btn)
        lay.addLayout(top)

        self.editor = QPlainTextEdit()
        self.editor.setFont(QFont("Consolas", 11))
        self.editor.setReadOnly(not can_modify)
        try:
            text = fs.read_file(entry.path).decode("utf-8", errors="replace")
        except Exception as e:
            text = f"ไม่สามารถอ่านไฟล์ได้: {e}"
        self.editor.setPlainText(text)
        lay.addWidget(self.editor, 1)

    def _save(self) -> None:
        if not self._can_modify:
            return
        try:
            data = self.editor.toPlainText().encode("utf-8")
            self._fs.write_file(self._entry.path, data, created_epoch_ms=self._entry.created_epoch_ms)
            self._on_saved()
            QMessageBox.information(self, "บันทึกสำเร็จ", f"บันทึก '{self._entry.name}' ลงโวลุ่มเรียบร้อยแล้ว")
        except Exception as e:
            QMessageBox.warning(self, "บันทึกไม่สำเร็จ", str(e))

    def keyPressEvent(self, event: QKeyEvent) -> None:
        if event.modifiers() & Qt.KeyboardModifier.ControlModifier and event.key() == Qt.Key.Key_S:
            self._save()
        else:
            super().keyPressEvent(event)

    def wipe_memory(self) -> None:
        try:
            self.editor.setPlainText("")
            self.editor.clear()
            doc = self.editor.document()
            if doc is not None:
                doc.clearUndoRedoStacks()
                doc.clear()
        except Exception:
            pass

    def wipe_and_close(self) -> None:
        self.wipe_memory()
        self.reject()

    def done(self, r: int) -> None:
        self.wipe_memory()
        super().done(r)

    def closeEvent(self, event) -> None:
        self.wipe_memory()
        super().closeEvent(event)

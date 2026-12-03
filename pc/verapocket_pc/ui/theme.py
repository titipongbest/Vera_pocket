from __future__ import annotations

from PySide6.QtCore import QPointF, Qt
from PySide6.QtGui import QBrush, QColor, QIcon, QPainter, QPainterPath, QPen, QPixmap

LIGHT_EMERALD_QSS = """
QMainWindow, QDialog, QWidget {
    background-color: #F3F6FA;
    color: #111827;
    font-family: "Segoe UI", "Leelawadee UI", "Noto Sans Thai", "Tahoma", sans-serif;
    font-size: 13px;
}

QFrame#Card, QGroupBox {
    background-color: #FFFFFF;
    border: 1px solid #DCE3EC;
    border-radius: 12px;
}

QGroupBox {
    margin-top: 12px;
    padding: 14px 12px 12px 12px;
    font-weight: 600;
    color: #374151;
}
QGroupBox::title {
    subcontrol-origin: margin;
    left: 12px;
    padding: 0 6px;
}

QPushButton {
    background-color: #FFFFFF;
    color: #1F2937;
    border: 1px solid #CBD5E1;
    border-radius: 8px;
    padding: 7px 14px;
    font-weight: 500;
}
QPushButton:hover {
    background-color: #F1F5F9;
    border-color: #94A3B8;
}
QPushButton:pressed {
    background-color: #E2E8F0;
}
QPushButton:checked {
    background-color: #D1FAE5;
    color: #065F46;
    border-color: #10B981;
    font-weight: 700;
}
QPushButton:disabled {
    background-color: #F1F5F9;
    color: #94A3B8;
    border-color: #E2E8F0;
}

QPushButton#PrimaryBtn {
    background-color: #059669;
    color: #FFFFFF;
    border: none;
    font-weight: 700;
    padding: 9px 18px;
}
QPushButton#PrimaryBtn:hover {
    background-color: #047857;
}
QPushButton#PrimaryBtn:pressed {
    background-color: #065F46;
}
QPushButton#PrimaryBtn:disabled {
    background-color: #A7F3D0;
    color: #ECFDF5;
}

QPushButton#DangerBtn {
    background-color: #FEF2F2;
    color: #DC2626;
    border: 1px solid #FCA5A5;
    font-weight: 600;
}
QPushButton#DangerBtn:hover {
    background-color: #FEE2E2;
    border-color: #EF4444;
}

QPushButton#ShieldReadOnly {
    background-color: #ECFDF5;
    color: #047857;
    border: 1px solid #10B981;
    border-radius: 14px;
    padding: 4px 12px;
    font-weight: 700;
    font-size: 12px;
}
QPushButton#ShieldReadOnly:hover {
    background-color: #D1FAE5;
}

QPushButton#ShieldSafeWrite {
    background-color: #FFFBEB;
    color: #B45309;
    border: 1px solid #F59E0B;
    border-radius: 14px;
    padding: 4px 12px;
    font-weight: 700;
    font-size: 12px;
}
QPushButton#ShieldSafeWrite:hover {
    background-color: #FEF3C7;
}

QLineEdit, QSpinBox, QDoubleSpinBox, QComboBox, QTextEdit, QPlainTextEdit {
    background-color: #FFFFFF;
    color: #111827;
    border: 1px solid #CBD5E1;
    border-radius: 7px;
    padding: 6px 10px;
    selection-background-color: #A7F3D0;
    selection-color: #064E3B;
}
QLineEdit:focus, QSpinBox:focus, QComboBox:focus, QPlainTextEdit:focus {
    border-color: #059669;
}

QComboBox::drop-down {
    border: none;
    width: 24px;
}
QComboBox QAbstractItemView {
    background-color: #FFFFFF;
    color: #111827;
    border: 1px solid #CBD5E1;
    selection-background-color: #D1FAE5;
    selection-color: #065F46;
}

QTreeWidget, QTableWidget, QListWidget {
    background-color: #FFFFFF;
    alternate-background-color: #F8FAFC;
    border: 1px solid #DCE3EC;
    border-radius: 8px;
    outline: none;
    gridline-color: #EEF2F6;
}
QTreeWidget::item, QTableWidget::item, QListWidget::item {
    padding: 5px 6px;
}
QTreeWidget::item:selected, QTableWidget::item:selected, QListWidget::item:selected {
    background-color: #D1FAE5;
    color: #064E3B;
}
QTreeWidget::item:hover, QTableWidget::item:hover, QListWidget::item:hover {
    background-color: #F1F5F9;
}

QHeaderView::section {
    background-color: #F8FAFC;
    color: #475569;
    border: none;
    border-bottom: 1px solid #DCE3EC;
    border-right: 1px solid #EEF2F6;
    padding: 6px 8px;
    font-weight: 600;
    font-size: 12px;
}

QProgressBar {
    background-color: #E2E8F0;
    border: none;
    border-radius: 5px;
    text-align: center;
    color: #0F172A;
    font-weight: 600;
    height: 14px;
}
QProgressBar::chunk {
    background-color: #10B981;
    border-radius: 5px;
}

QSlider::groove:horizontal {
    background: #CBD5E1;
    height: 5px;
    border-radius: 2px;
}
QSlider::sub-page:horizontal {
    background: #059669;
    border-radius: 2px;
}
QSlider::handle:horizontal {
    background: #059669;
    width: 14px;
    height: 14px;
    margin: -5px 0;
    border-radius: 7px;
}

QScrollBar:vertical {
    background: #F3F6FA;
    width: 10px;
    margin: 0;
}
QScrollBar::handle:vertical {
    background: #CBD5E1;
    border-radius: 5px;
    min-height: 24px;
}
QScrollBar::handle:vertical:hover {
    background: #94A3B8;
}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {
    height: 0px;
}

QMenu {
    background-color: #FFFFFF;
    color: #111827;
    border: 1px solid #CBD5E1;
    border-radius: 8px;
    padding: 4px;
}
QMenu::item {
    padding: 6px 18px;
    border-radius: 5px;
}
QMenu::item:selected {
    background-color: #D1FAE5;
    color: #065F46;
}
QMenu::separator {
    height: 1px;
    background: #E2E8F0;
    margin: 4px 8px;
}

QToolTip {
    background-color: #FFFFFF;
    color: #111827;
    border: 1px solid #10B981;
    padding: 4px 8px;
    border-radius: 5px;
}

QStatusBar {
    background-color: #FFFFFF;
    color: #475569;
    border-top: 1px solid #DCE3EC;
}

QCheckBox::indicator {
    width: 16px;
    height: 16px;
    border-radius: 4px;
    border: 1px solid #94A3B8;
    background: #FFFFFF;
}
QCheckBox::indicator:checked {
    background: #059669;
    border-color: #059669;
}
"""

# Backward-compatible alias
DARK_EMERALD_QSS = LIGHT_EMERALD_QSS


def build_shield_pixmap(size: int = 128) -> QPixmap:
    """Draws the crisp VeraPocket emerald shield + lock emblem programmatically."""
    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing, True)

    s = float(size)
    # Soft mint circular badge with emerald border
    p.setBrush(QBrush(QColor("#ECFDF5")))
    p.setPen(QPen(QColor("#10B981"), max(2.0, s * 0.04)))
    margin = s * 0.06
    p.drawEllipse(margin, margin, s - margin * 2, s - margin * 2)

    # Shield silhouette
    shield = QPainterPath()
    shield.moveTo(QPointF(s * 0.50, s * 0.16))
    shield.lineTo(QPointF(s * 0.78, s * 0.28))
    shield.lineTo(QPointF(s * 0.78, s * 0.52))
    shield.cubicTo(
        QPointF(s * 0.78, s * 0.70),
        QPointF(s * 0.65, s * 0.81),
        QPointF(s * 0.50, s * 0.87),
    )
    shield.cubicTo(
        QPointF(s * 0.35, s * 0.81),
        QPointF(s * 0.22, s * 0.70),
        QPointF(s * 0.22, s * 0.52),
    )
    shield.lineTo(QPointF(s * 0.22, s * 0.28))
    shield.closeSubpath()

    p.setBrush(QBrush(QColor("#059669")))
    p.setPen(Qt.PenStyle.NoPen)
    p.drawPath(shield)

    # Inner crisp white padlock body
    p.setBrush(QBrush(QColor("#FFFFFF")))
    body_w = s * 0.26
    body_h = s * 0.21
    body_x = (s - body_w) / 2.0
    body_y = s * 0.49
    p.drawRoundedRect(body_x, body_y, body_w, body_h, s * 0.03, s * 0.03)

    # Padlock shackle
    shackle_pen = QPen(QColor("#FFFFFF"), max(2.0, s * 0.055))
    shackle_pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    p.setPen(shackle_pen)
    p.setBrush(Qt.BrushStyle.NoBrush)
    arc_w = s * 0.16
    arc_h = s * 0.18
    p.drawArc(int((s - arc_w) / 2), int(body_y - arc_h * 0.58), int(arc_w), int(arc_h), 0, 180 * 16)

    # Keyhole dot
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QBrush(QColor("#059669")))
    dot_r = s * 0.035
    p.drawEllipse(QPointF(s * 0.50, body_y + body_h * 0.48), dot_r, dot_r)

    p.end()
    return pm


def build_app_icon() -> QIcon:
    icon = QIcon()
    for sz in (16, 24, 32, 48, 64, 128, 256):
        icon.addPixmap(build_shield_pixmap(sz))
    return icon

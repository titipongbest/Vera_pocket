from __future__ import annotations

from PySide6.QtCore import QPointF, Qt
from PySide6.QtGui import QBrush, QColor, QIcon, QPainter, QPainterPath, QPen, QPixmap

DARK_EMERALD_QSS = """
QMainWindow, QDialog, QWidget {
    background-color: #0D1117;
    color: #E6EDF3;
    font-family: "Segoe UI", "Leelawadee UI", "Noto Sans Thai", "Tahoma", sans-serif;
    font-size: 13px;
}

QFrame#Card, QGroupBox {
    background-color: #151B23;
    border: 1px solid #26303D;
    border-radius: 12px;
}

QGroupBox {
    margin-top: 12px;
    padding: 14px 12px 12px 12px;
    font-weight: 600;
    color: #9FB1C5;
}
QGroupBox::title {
    subcontrol-origin: margin;
    left: 12px;
    padding: 0 6px;
}

QPushButton {
    background-color: #1E2733;
    color: #E6EDF3;
    border: 1px solid #2F3B4A;
    border-radius: 8px;
    padding: 7px 14px;
    font-weight: 500;
}
QPushButton:hover {
    background-color: #273344;
    border-color: #3E5066;
}
QPushButton:pressed {
    background-color: #18202B;
}
QPushButton:disabled {
    background-color: #141920;
    color: #556373;
    border-color: #202833;
}

QPushButton#PrimaryBtn {
    background-color: #10B981;
    color: #062118;
    border: none;
    font-weight: 700;
    padding: 9px 18px;
}
QPushButton#PrimaryBtn:hover {
    background-color: #34D399;
}
QPushButton#PrimaryBtn:pressed {
    background-color: #059669;
}

QPushButton#DangerBtn {
    background-color: #3B161B;
    color: #FCA5A5;
    border: 1px solid #7F1D1D;
    font-weight: 600;
}
QPushButton#DangerBtn:hover {
    background-color: #5C1D24;
    border-color: #EF4444;
}

QPushButton#ShieldReadOnly {
    background-color: #0B3A2C;
    color: #34D399;
    border: 1px solid #10B981;
    border-radius: 14px;
    padding: 4px 12px;
    font-weight: 700;
    font-size: 12px;
}
QPushButton#ShieldReadOnly:hover {
    background-color: #0F4D3A;
}

QPushButton#ShieldSafeWrite {
    background-color: #3B2908;
    color: #FBBF24;
    border: 1px solid #D97706;
    border-radius: 14px;
    padding: 4px 12px;
    font-weight: 700;
    font-size: 12px;
}
QPushButton#ShieldSafeWrite:hover {
    background-color: #4D360B;
}

QLineEdit, QSpinBox, QDoubleSpinBox, QComboBox, QTextEdit, QPlainTextEdit {
    background-color: #11161D;
    color: #E6EDF3;
    border: 1px solid #2B3645;
    border-radius: 7px;
    padding: 6px 10px;
    selection-background-color: #10B981;
    selection-color: #041A13;
}
QLineEdit:focus, QSpinBox:focus, QComboBox:focus, QPlainTextEdit:focus {
    border-color: #34D399;
}

QComboBox::drop-down {
    border: none;
    width: 24px;
}
QComboBox QAbstractItemView {
    background-color: #151B23;
    color: #E6EDF3;
    border: 1px solid #2F3B4A;
    selection-background-color: #10B981;
    selection-color: #041A13;
}

QTreeWidget, QTableWidget, QListWidget {
    background-color: #11161D;
    alternate-background-color: #141B24;
    border: 1px solid #232D3B;
    border-radius: 8px;
    outline: none;
    gridline-color: #1E2733;
}
QTreeWidget::item, QTableWidget::item, QListWidget::item {
    padding: 5px 6px;
}
QTreeWidget::item:selected, QTableWidget::item:selected, QListWidget::item:selected {
    background-color: #134E3A;
    color: #ECFDF5;
}
QTreeWidget::item:hover, QTableWidget::item:hover, QListWidget::item:hover {
    background-color: #1B2532;
}

QHeaderView::section {
    background-color: #151B23;
    color: #8B9EB0;
    border: none;
    border-bottom: 1px solid #26303D;
    border-right: 1px solid #1E2733;
    padding: 6px 8px;
    font-weight: 600;
    font-size: 12px;
}

QProgressBar {
    background-color: #1B2430;
    border: none;
    border-radius: 5px;
    text-align: center;
    color: #E6EDF3;
    height: 12px;
}
QProgressBar::chunk {
    background-color: #10B981;
    border-radius: 5px;
}

QSlider::groove:horizontal {
    background: #283444;
    height: 5px;
    border-radius: 2px;
}
QSlider::sub-page:horizontal {
    background: #34D399;
    border-radius: 2px;
}
QSlider::handle:horizontal {
    background: #34D399;
    width: 14px;
    height: 14px;
    margin: -5px 0;
    border-radius: 7px;
}

QScrollBar:vertical {
    background: #0D1117;
    width: 10px;
    margin: 0;
}
QScrollBar::handle:vertical {
    background: #2C3847;
    border-radius: 5px;
    min-height: 24px;
}
QScrollBar::handle:vertical:hover {
    background: #3F5064;
}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {
    height: 0px;
}

QMenu {
    background-color: #151B23;
    color: #E6EDF3;
    border: 1px solid #2E3B4B;
    border-radius: 8px;
    padding: 4px;
}
QMenu::item {
    padding: 6px 18px;
    border-radius: 5px;
}
QMenu::item:selected {
    background-color: #134E3A;
    color: #ECFDF5;
}
QMenu::separator {
    height: 1px;
    background: #26303D;
    margin: 4px 8px;
}

QToolTip {
    background-color: #1C2430;
    color: #E6EDF3;
    border: 1px solid #34D399;
    padding: 4px 8px;
    border-radius: 5px;
}

QCheckBox::indicator {
    width: 16px;
    height: 16px;
    border-radius: 4px;
    border: 1px solid #3D4E63;
    background: #11161D;
}
QCheckBox::indicator:checked {
    background: #10B981;
    border-color: #34D399;
}
"""


def build_shield_pixmap(size: int = 128) -> QPixmap:
    """Draws the crisp VeraPocket emerald shield + lock emblem programmatically."""
    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing, True)

    s = float(size)
    # Dark circular badge
    p.setBrush(QBrush(QColor("#0F1D19")))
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

    p.setBrush(QBrush(QColor("#34D399")))
    p.setPen(Qt.PenStyle.NoPen)
    p.drawPath(shield)

    # Inner dark padlock body
    p.setBrush(QBrush(QColor("#0A1612")))
    body_w = s * 0.26
    body_h = s * 0.21
    body_x = (s - body_w) / 2.0
    body_y = s * 0.49
    p.drawRoundedRect(body_x, body_y, body_w, body_h, s * 0.03, s * 0.03)

    # Padlock shackle
    shackle_pen = QPen(QColor("#0A1612"), max(2.0, s * 0.055))
    shackle_pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    p.setPen(shackle_pen)
    p.setBrush(Qt.BrushStyle.NoBrush)
    arc_w = s * 0.16
    arc_h = s * 0.18
    p.drawArc(int((s - arc_w) / 2), int(body_y - arc_h * 0.58), int(arc_w), int(arc_h), 0, 180 * 16)

    # Keyhole dot
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QBrush(QColor("#34D399")))
    dot_r = s * 0.035
    p.drawEllipse(QPointF(s * 0.50, body_y + body_h * 0.48), dot_r, dot_r)

    p.end()
    return pm


def build_app_icon() -> QIcon:
    icon = QIcon()
    for sz in (16, 24, 32, 48, 64, 128, 256):
        icon.addPixmap(build_shield_pixmap(sz))
    return icon

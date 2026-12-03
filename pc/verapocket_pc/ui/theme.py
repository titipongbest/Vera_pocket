from __future__ import annotations

from PySide6.QtCore import QPointF, Qt
from PySide6.QtGui import QBrush, QColor, QIcon, QPainter, QPainterPath, QPen, QPixmap
from PySide6.QtWidgets import QGraphicsDropShadowEffect, QWidget

LIGHT_EMERALD_QSS = """
/* === Base surfaces (NEVER paint QWidget globally — prevents gray patches behind labels!) === */
QMainWindow, QDialog, QWidget#PageBg {
    background-color: #F4F6F9;
    color: #0F172A;
    font-family: "Segoe UI Variable", "Segoe UI", "Leelawadee UI", "Noto Sans Thai", "Tahoma", sans-serif;
    font-size: 13px;
}

QWidget {
    color: #0F172A;
    font-family: "Segoe UI Variable", "Segoe UI", "Leelawadee UI", "Noto Sans Thai", "Tahoma", sans-serif;
    font-size: 13px;
}

QLabel, QCheckBox, QRadioButton {
    background-color: transparent;
    border: none;
}

/* === Elevated Cards & Hero === */
QFrame#Card {
    background-color: #FFFFFF;
    border: 1px solid #E2E8F0;
    border-radius: 14px;
}

QFrame#HeroCard {
    background: qlineargradient(x1:0, y1:0, x2:1, y2:1, stop:0 #FFFFFF, stop:0.65 #F8FFFC, stop:1 #ECFDF5);
    border: 1px solid #CDEEE0;
    border-radius: 16px;
}

QFrame#TopBar {
    background-color: #FFFFFF;
    border: 1px solid #E2E8F0;
    border-radius: 12px;
}

QFrame#SidebarCard {
    background-color: #FFFFFF;
    border: 1px solid #E2E8F0;
    border-radius: 12px;
}

QFrame#BatchBar {
    background-color: #ECFDF5;
    border: 1px solid #A7F3D0;
    border-radius: 10px;
}

QGroupBox {
    background-color: #FFFFFF;
    border: 1px solid #E2E8F0;
    border-radius: 12px;
    margin-top: 16px;
    padding: 16px 14px 12px 14px;
    font-weight: 600;
    color: #334155;
}
QGroupBox::title {
    subcontrol-origin: margin;
    subcontrol-position: top left;
    left: 12px;
    top: 2px;
    padding: 0 6px;
    background-color: transparent;
    color: #475569;
}

/* === Buttons === */
QPushButton {
    background-color: #FFFFFF;
    color: #1E293B;
    border: 1px solid #D5DEE8;
    border-radius: 9px;
    padding: 7px 14px;
    font-weight: 500;
}
QPushButton:hover {
    background-color: #F8FAFC;
    border-color: #94A3B8;
}
QPushButton:pressed {
    background-color: #EEF2F6;
}
QPushButton:checked {
    background-color: #D1FAE5;
    color: #065F46;
    border-color: #10B981;
    font-weight: 700;
}
QPushButton:disabled {
    background-color: #F8FAFC;
    color: #94A3B8;
    border-color: #E2E8F0;
}

/* Sleek modern toolbar ghost button (transparent at rest, soft pill on hover) */
QPushButton#GhostBtn {
    background-color: transparent;
    color: #334155;
    border: 1px solid transparent;
    border-radius: 8px;
    padding: 6px 11px;
    font-weight: 500;
}
QPushButton#GhostBtn:hover {
    background-color: #F1F5F9;
    color: #0F172A;
    border-color: #E2E8F0;
}
QPushButton#GhostBtn:pressed {
    background-color: #E2E8F0;
}
QPushButton#GhostBtn:disabled {
    background-color: transparent;
    color: #94A3B8;
    border-color: transparent;
}

QPushButton#PrimaryBtn {
    background: qlineargradient(x1:0, y1:0, x2:0, y2:1, stop:0 #10B981, stop:1 #059669);
    color: #FFFFFF;
    border: 1px solid #059669;
    border-radius: 10px;
    font-weight: 700;
    padding: 9px 18px;
}
QPushButton#PrimaryBtn:hover {
    background: qlineargradient(x1:0, y1:0, x2:0, y2:1, stop:0 #059669, stop:1 #047857);
    border-color: #047857;
}
QPushButton#PrimaryBtn:pressed {
    background-color: #065F46;
}
QPushButton#PrimaryBtn:disabled {
    background-color: #A7F3D0;
    border-color: #A7F3D0;
    color: #ECFDF5;
}

QPushButton#DangerBtn {
    background-color: #FFF5F5;
    color: #DC2626;
    border: 1px solid #FECACA;
    border-radius: 9px;
    padding: 6px 13px;
    font-weight: 600;
}
QPushButton#DangerBtn:hover {
    background-color: #FEE2E2;
    border-color: #F87171;
}

QPushButton#ShieldReadOnly {
    background-color: #ECFDF5;
    color: #047857;
    border: 1px solid #6EE7B7;
    border-radius: 15px;
    padding: 5px 13px;
    font-weight: 700;
    font-size: 12px;
}
QPushButton#ShieldReadOnly:hover {
    background-color: #D1FAE5;
    border-color: #10B981;
}

QPushButton#ShieldSafeWrite {
    background-color: #FFFBEB;
    color: #B45309;
    border: 1px solid #FCD34D;
    border-radius: 15px;
    padding: 5px 13px;
    font-weight: 700;
    font-size: 12px;
}
QPushButton#ShieldSafeWrite:hover {
    background-color: #FEF3C7;
    border-color: #F59E0B;
}

/* === Inputs === */
QLineEdit, QSpinBox, QDoubleSpinBox, QComboBox, QTextEdit, QPlainTextEdit {
    background-color: #FFFFFF;
    color: #0F172A;
    border: 1px solid #CBD5E1;
    border-radius: 8px;
    padding: 6px 10px;
    selection-background-color: #A7F3D0;
    selection-color: #064E3B;
}
QLineEdit#SearchBox {
    background-color: #FFFFFF;
    border: 1px solid #D5DEE8;
    border-radius: 16px;
    padding: 5px 14px;
}
QLineEdit:focus, QLineEdit#SearchBox:focus, QSpinBox:focus, QComboBox:focus, QPlainTextEdit:focus {
    border: 1.5px solid #059669;
}

QComboBox::drop-down {
    border: none;
    width: 24px;
}
QComboBox QAbstractItemView {
    background-color: #FFFFFF;
    color: #0F172A;
    border: 1px solid #CBD5E1;
    border-radius: 8px;
    padding: 4px;
    selection-background-color: #D1FAE5;
    selection-color: #065F46;
}

/* === Tables, Trees & Lists === */
QTableWidget {
    background-color: #FFFFFF;
    alternate-background-color: #FAFBFD;
    border: 1px solid #E2E8F0;
    border-radius: 12px;
    outline: none;
    gridline-color: transparent;
}
QTableWidget::item {
    padding: 6px 10px;
    border-bottom: 1px solid #F1F5F9;
}
QTableWidget::item:selected {
    background-color: #D1FAE5;
    color: #064E3B;
}
QTableWidget::item:hover {
    background-color: #F4F7FA;
}

QTreeWidget, QListWidget {
    background-color: transparent;
    border: none;
    outline: none;
}
QListWidget#CardList {
    background-color: #FFFFFF;
    border: 1px solid #E2E8F0;
    border-radius: 10px;
    padding: 4px;
}
QTreeWidget::item, QListWidget::item {
    padding: 6px 8px;
    border-radius: 7px;
    margin: 1px 2px;
}
QTreeWidget::item:selected, QListWidget::item:selected {
    background-color: #D1FAE5;
    color: #065F46;
    font-weight: 600;
}
QTreeWidget::item:hover, QListWidget::item:hover {
    background-color: #F1F5F9;
}

QHeaderView::section {
    background-color: #F8FAFC;
    color: #64748B;
    border: none;
    border-bottom: 1px solid #E2E8F0;
    padding: 8px 10px;
    font-weight: 600;
    font-size: 12px;
}

QSplitter::handle {
    background-color: transparent;
    width: 8px;
}

/* === Progress & Sliders === */
QProgressBar {
    background-color: #E2E8F0;
    border: none;
    border-radius: 6px;
    text-align: center;
    color: #0F172A;
    font-weight: 600;
    font-size: 11px;
    height: 15px;
}
QProgressBar::chunk {
    background: qlineargradient(x1:0, y1:0, x2:1, y2:0, stop:0 #10B981, stop:1 #059669);
    border-radius: 6px;
}

QSlider::groove:horizontal {
    background: #CBD5E1;
    height: 5px;
    border-radius: 3px;
}
QSlider::sub-page:horizontal {
    background: #059669;
    border-radius: 3px;
}
QSlider::handle:horizontal {
    background: #059669;
    border: 2px solid #FFFFFF;
    width: 14px;
    height: 14px;
    margin: -6px 0;
    border-radius: 8px;
}

/* === Scrollbars === */
QScrollBar:vertical {
    background: transparent;
    width: 9px;
    margin: 2px;
}
QScrollBar::handle:vertical {
    background: #CBD5E1;
    border-radius: 4px;
    min-height: 28px;
}
QScrollBar::handle:vertical:hover {
    background: #94A3B8;
}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {
    height: 0px;
}

/* === Menus, Tooltips, StatusBar === */
QMenu {
    background-color: #FFFFFF;
    color: #0F172A;
    border: 1px solid #DCE3EC;
    border-radius: 10px;
    padding: 5px;
}
QMenu::item {
    padding: 7px 18px;
    border-radius: 6px;
}
QMenu::item:selected {
    background-color: #ECFDF5;
    color: #047857;
}
QMenu::separator {
    height: 1px;
    background: #E2E8F0;
    margin: 4px 10px;
}

QToolTip {
    background-color: #FFFFFF;
    color: #0F172A;
    border: 1px solid #10B981;
    padding: 5px 9px;
    border-radius: 6px;
}

QStatusBar {
    background-color: #FFFFFF;
    color: #64748B;
    border-top: 1px solid #E2E8F0;
    font-size: 12px;
}

QCheckBox {
    spacing: 8px;
}
QCheckBox::indicator {
    width: 17px;
    height: 17px;
    border-radius: 5px;
    border: 1.5px solid #94A3B8;
    background: #FFFFFF;
}
QCheckBox::indicator:hover {
    border-color: #059669;
}
QCheckBox::indicator:checked {
    background: #059669;
    border-color: #059669;
}
"""

DARK_EMERALD_QSS = LIGHT_EMERALD_QSS


def apply_soft_shadow(widget: QWidget, blur: int = 18, y_offset: int = 3, alpha: int = 18) -> None:
    """Adds a subtle modern elevation shadow to a white card."""
    eff = QGraphicsDropShadowEffect(widget)
    eff.setBlurRadius(blur)
    eff.setOffset(0, y_offset)
    eff.setColor(QColor(15, 23, 42, alpha))
    widget.setGraphicsEffect(eff)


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

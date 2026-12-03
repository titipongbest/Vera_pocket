from __future__ import annotations

import sys

from PySide6.QtWidgets import QApplication

from verapocket_pc import APP_NAME, APP_VERSION
from verapocket_pc.ui import LIGHT_EMERALD_QSS, VeraPocketMainWindow, build_app_icon


def main() -> int:
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    app.setApplicationVersion(APP_VERSION)
    app.setWindowIcon(build_app_icon())
    app.setStyleSheet(LIGHT_EMERALD_QSS)

    initial_container = sys.argv[1] if len(sys.argv) > 1 else None
    win = VeraPocketMainWindow(initial_container=initial_container)
    win.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())

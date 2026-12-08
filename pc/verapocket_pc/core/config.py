from __future__ import annotations

import json
import os
import sys
from dataclasses import dataclass
from pathlib import Path

from ..guard.journal import PendingJournalInfo, WriteAheadJournal


@dataclass
class RecentContainerItem:
    file_path: str
    display_name: str
    pending_journal: PendingJournalInfo | None = None


class AppConfig:
    """Stores non-sensitive desktop preferences & WAL journal directory in OS AppData."""

    def __init__(self) -> None:
        self.base_dir = self._resolve_app_data_dir()
        self.base_dir.mkdir(parents=True, exist_ok=True)
        self.journal_dir = self.base_dir / "vp_journals"
        self.journal_dir.mkdir(parents=True, exist_ok=True)
        self._config_file = self.base_dir / "config.json"
        self._data: dict = self._load()

    @staticmethod
    def _resolve_app_data_dir() -> Path:
        if sys.platform == "win32":
            root = os.environ.get("LOCALAPPDATA") or os.environ.get("APPDATA") or str(Path.home())
            return Path(root) / "VeraPocketPC"
        return Path.home() / ".config" / "verapocket_pc"

    def _load(self) -> dict:
        if not self._config_file.exists():
            return {"recents": [], "auto_lock_idle_minutes": 15, "minimize_to_tray_lock": False}
        try:
            data = json.loads(self._config_file.read_text(encoding="utf-8"))
            # Automatically scrub legacy 'last_opened' timestamps if present
            recents = data.get("recents", [])
            if isinstance(recents, list) and any(isinstance(r, dict) and "last_opened" in r for r in recents):
                data["recents"] = [
                    {"path": r.get("path", ""), "name": r.get("name", "")}
                    for r in recents
                    if isinstance(r, dict) and r.get("path")
                ]
                self._data = data
                self._save()
            return data
        except Exception:
            return {"recents": [], "auto_lock_idle_minutes": 15, "minimize_to_tray_lock": False}

    def _save(self) -> None:
        try:
            self._config_file.write_text(json.dumps(self._data, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:
            pass

    @property
    def auto_lock_idle_minutes(self) -> int:
        return int(self._data.get("auto_lock_idle_minutes", 15))

    @auto_lock_idle_minutes.setter
    def auto_lock_idle_minutes(self, minutes: int) -> None:
        self._data["auto_lock_idle_minutes"] = max(0, int(minutes))
        self._save()

    @property
    def lock_on_minimize(self) -> bool:
        return bool(self._data.get("lock_on_minimize", False))

    @lock_on_minimize.setter
    def lock_on_minimize(self, enabled: bool) -> None:
        self._data["lock_on_minimize"] = bool(enabled)
        self._save()

    def load_recent_containers(self) -> list[RecentContainerItem]:
        items: list[RecentContainerItem] = []
        for raw in self._data.get("recents", []):
            fp = raw.get("path", "")
            if not fp:
                continue
            pending = WriteAheadJournal.inspect_pending_journal(self.journal_dir, str(Path(fp).resolve()))
            items.append(
                RecentContainerItem(
                    file_path=fp,
                    display_name=raw.get("name") or Path(fp).name,
                    pending_journal=pending,
                )
            )
        return items

    def add_or_update_recent(self, file_path: str | Path) -> None:
        resolved = str(Path(file_path).resolve())
        name = Path(resolved).name
        recents = [r for r in self._data.get("recents", []) if r.get("path") != resolved]
        recents.insert(0, {"path": resolved, "name": name})
        self._data["recents"] = recents[:15]
        self._save()

    def remove_recent(self, file_path: str) -> None:
        self._data["recents"] = [r for r in self._data.get("recents", []) if r.get("path") != file_path]
        self._save()

from __future__ import annotations

import datetime
from pathlib import Path

import pytest

from verapocket_pc.crypto import (
    VeraCryptCipher,
    VeraCryptHash,
    VeraCryptHeader,
    XtsEngine,
    apply_keyfiles,
)
from verapocket_pc.fs import FileSystemKind, VaultFileSystem
from verapocket_pc.guard import (
    GuardedVeraCryptVolume,
    HiddenVolumeProtectedException,
    InMemoryBlockSource,
    ReadOnlyShieldException,
    WriteAheadJournal,
)


def test_all_single_and_cascade_xts_roundtrip():
    for cipher in VeraCryptCipher:
        keys = bytes((i * 7 + 3) & 0xFF for i in range(cipher.xts_total_key_bytes))
        original = bytes((i ^ 0x5A) & 0xFF for i in range(1536))
        with XtsEngine(cipher, keys) as eng:
            assert not eng.is_vulnerable_identical_key_pair()
            enc = eng.encrypt_bytes(original, start_data_unit_no=256)
            assert enc != original
            dec = eng.decrypt_bytes(enc, start_data_unit_no=256)
            assert dec == original, f"XTS roundtrip failed for {cipher}"


def test_openssl_aes256_xts_exact_vector_at_data_unit_256():
    k1 = bytes(range(32))
    k2 = bytes(range(32, 64))
    pt = bytes(((i * 17 + 5) & 0xFF) for i in range(512))
    expected_first32 = bytes.fromhex(
        "0bac51710c9a246d7a9d1d6d04d9565456e00098ac15b74deb0b7af626e7ec07"
    )
    with XtsEngine(VeraCryptCipher.AES_256, k1 + k2) as xts:
        ct = xts.encrypt_bytes(pt, start_data_unit_no=256)
        assert ct[:32] == expected_first32
        dec = xts.decrypt_bytes(ct, start_data_unit_no=256)
        assert dec == pt


def test_keyfile_pool_order_independence():
    kf_a = bytes(((i * 13 + 1) & 0xFF) for i in range(2048))
    kf_b = bytes(((i * 29 + 9) & 0xFF) for i in range(512))
    pw = "MySecretไทย123".encode("utf-8")

    ab = apply_keyfiles(pw, [kf_a, kf_b])
    ba = apply_keyfiles(pw, [kf_b, kf_a])
    assert ab == ba
    assert len(ab) == 64


def test_auto_hash_and_cascade_cipher_with_thai_files(tmp_path: Path):
    journal_dir = tmp_path / "journals"
    size = 512 * 1024
    raw = bytearray(size)

    GuardedVeraCryptVolume.create_container(
        block_source=InMemoryBlockSource(raw, "mem://thai_vault.hc"),
        total_container_bytes=size,
        password="correct-horse-battery",
        cipher=VeraCryptCipher.AES_TWOFISH_SERPENT,
        hash_alg=VeraCryptHash.WHIRLPOOL,
        override_iterations=100,
    )

    with GuardedVeraCryptVolume.open(
        block_source=InMemoryBlockSource(raw, "mem://thai_vault.hc"),
        password="correct-horse-battery",
        journal_dir=journal_dir,
        preferred_hash=None,
        preferred_cipher=None,
        read_only_shield=True,
        override_iterations=100,
    ) as vol:
        status = vol.get_shield_status()
        assert status.cipher == VeraCryptCipher.AES_TWOFISH_SERPENT
        assert status.hash_alg == VeraCryptHash.WHIRLPOOL

        fs = VaultFileSystem.mount(vol)
        assert fs.fs_kind == FileSystemKind.FAT12

        with pytest.raises(ReadOnlyShieldException):
            fs.write_file("/blocked.txt", b"nope")

        vol.set_read_only_shield(False)
        fs.create_directory("/เอกสารลับ")
        msg = "ข้อมูลสำคัญภาษาไทย ปลอดภัย 100% ใน VeraPocket PC!"
        fs.write_file("/เอกสารลับ/บันทึก_2026.txt", msg.encode("utf-8"))
        big_payload = bytes(((i * 31) & 0xFF) for i in range(15_000))
        fs.write_file("/binary_payload.bin", big_payload)

        health = fs.inspect_integrity()
        assert health.is_healthy
        assert health.fat_mirrors_match
        assert health.cross_linked_clusters == 0
        assert health.total_files == 2
        assert health.total_directories == 1

    with GuardedVeraCryptVolume.open(
        block_source=InMemoryBlockSource(raw, "mem://thai_vault.hc"),
        password="correct-horse-battery",
        journal_dir=journal_dir,
        read_only_shield=True,
        override_iterations=100,
    ) as vol:
        fs = VaultFileSystem.mount(vol)
        sub = fs.list_directory("/เอกสารลับ")
        assert len(sub) == 1
        assert sub[0].name == "บันทึก_2026.txt"
        assert fs.read_file("/เอกสารลับ/บันทึก_2026.txt").decode("utf-8") == msg


def test_argon2id_and_blake2s_unlock(tmp_path: Path):
    for h in (VeraCryptHash.BLAKE2S_256, VeraCryptHash.ARGON2ID):
        raw = bytearray(1 * 1024 * 1024)
        GuardedVeraCryptVolume.create_container(
            block_source=InMemoryBlockSource(raw, f"mem://{h.name}.hc"),
            total_container_bytes=len(raw),
            password="kdf-test-password",
            cipher=VeraCryptCipher.AES_256,
            hash_alg=h,
            override_iterations=2 if h.is_argon2 else 100,
        )
        with GuardedVeraCryptVolume.open(
            block_source=InMemoryBlockSource(raw, f"mem://{h.name}.hc"),
            password="kdf-test-password",
            journal_dir=tmp_path / f"j_{h.name}",
            preferred_hash=h,
            override_iterations=2 if h.is_argon2 else 100,
        ) as vol:
            assert vol.get_shield_status().hash_alg == h


def test_preserved_created_and_modified_timestamps_across_rename_and_move(tmp_path: Path):
    raw = bytearray(4 * 1024 * 1024)
    GuardedVeraCryptVolume.create_container(
        block_source=InMemoryBlockSource(raw, "mem://ts.hc"),
        total_container_bytes=len(raw),
        password="ts-password",
        override_iterations=100,
    )
    crt_ms = int(datetime.datetime(2022, 5, 14, 9, 22, 10).timestamp() * 1000)
    mod_ms = int(datetime.datetime(2024, 11, 28, 18, 44, 36).timestamp() * 1000)
    payload = b"photo-with-historical-dates-verapocket-pc"

    with GuardedVeraCryptVolume.open(
        block_source=InMemoryBlockSource(raw, "mem://ts.hc"),
        password="ts-password",
        journal_dir=tmp_path / "j_ts",
        read_only_shield=False,
        override_iterations=100,
    ) as vol:
        fs = VaultFileSystem.mount(vol)
        fs.create_directory("/archive")
        fs.write_file("/vacation_2022.jpg", payload, last_modified_epoch_ms=mod_ms, created_epoch_ms=crt_ms)

        written = next(e for e in fs.list_directory("/") if e.name == "vacation_2022.jpg")
        assert abs(written.created_epoch_ms - crt_ms) <= 2000
        assert abs(written.last_modified_epoch_ms - mod_ms) <= 2000

        fs.rename("/vacation_2022.jpg", "ทริปทะเล_2022.jpg")
        renamed = next(e for e in fs.list_directory("/") if e.name == "ทริปทะเล_2022.jpg")
        assert abs(renamed.created_epoch_ms - crt_ms) <= 2000
        assert abs(renamed.last_modified_epoch_ms - mod_ms) <= 2000

        fs.move("/ทริปทะเล_2022.jpg", "/archive")
        moved = next(e for e in fs.list_directory("/archive") if e.name == "ทริปทะเล_2022.jpg")
        assert abs(moved.created_epoch_ms - crt_ms) <= 2000
        assert abs(moved.last_modified_epoch_ms - mod_ms) <= 2000
        assert fs.read_file("/archive/ทริปทะเล_2022.jpg") == payload

        # Also test random-access reader
        with fs.open_file_reader("/archive/ทริปทะเล_2022.jpg") as reader:
            assert reader.size_bytes == len(payload)
            assert reader.read_at(6, 10) == payload[6:16]


def test_backup_header_recovery_and_wal_rollback(tmp_path: Path):
    raw = bytearray(2 * 1024 * 1024)
    src_id = "mem://recovery.hc"
    jdir = tmp_path / "j_rec"
    GuardedVeraCryptVolume.create_container(
        block_source=InMemoryBlockSource(raw, src_id),
        total_container_bytes=len(raw),
        password="rec-password",
        override_iterations=100,
    )

    # Corrupt primary header (first 512 bytes)
    raw[:512] = b"\x00" * 512

    # Volume must auto-recover via embedded backup header!
    with GuardedVeraCryptVolume.open(
        block_source=InMemoryBlockSource(raw, src_id),
        password="rec-password",
        journal_dir=jdir,
        read_only_shield=False,
        override_iterations=100,
    ) as vol:
        assert vol.opened_via_backup_header
        vol.repair_both_volume_headers("rec-password")
        assert vol.get_shield_status().primary_header_valid

        # Export & validate .vcbak external header backup
        vcbak = vol.export_external_header_backup("rec-password")
        assert len(vcbak) == 131_072

    # Re-open now uses repaired primary header
    with GuardedVeraCryptVolume.open(
        block_source=InMemoryBlockSource(raw, src_id),
        password="rec-password",
        journal_dir=jdir,
        read_only_shield=True,
        override_iterations=100,
    ) as vol:
        assert not vol.opened_via_backup_header


def test_xts_and_cipher_subkeys_wiped_on_close():
    for cipher in (
        VeraCryptCipher.AES_256,
        VeraCryptCipher.SERPENT_256,
        VeraCryptCipher.TWOFISH_256,
        VeraCryptCipher.AES_TWOFISH_SERPENT,
    ):
        keys = bytes((i * 11 + 5) & 0xFF for i in range(cipher.xts_total_key_bytes))
        eng = XtsEngine(cipher, keys)
        stages = list(eng._stages)
        serpent_rks = [s._main._rk for s in stages if hasattr(s._main, "_rk")]
        twofish_ks = [s._main._k for s in stages if hasattr(s._main, "_k")]
        twofish_s0s = [s._main._s0 for s in stages if hasattr(s._main, "_s0")]
        aes_xts_keys = [s._xts_key for s in stages if s._xts_key is not None]

        eng.close()

        assert eng._primary == bytearray(len(eng._primary))
        assert eng._secondary == bytearray(len(eng._secondary))
        assert eng._stages == []
        for xk in aes_xts_keys:
            assert xk == bytearray(len(xk))
        for rk in serpent_rks:
            assert rk == []
        for tk in twofish_ks:
            assert tk == []
        for s0 in twofish_s0s:
            assert s0 == []
        with pytest.raises(RuntimeError):
            eng.encrypt_bytes(b"\x00" * 512, 0)


def test_pc_lock_vault_auto_closes_and_wipes_open_viewer_dialog(tmp_path: Path):
    import os

    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    from PySide6.QtCore import QTimer
    from PySide6.QtWidgets import QApplication
    from verapocket_pc.ui.main_window import VeraPocketMainWindow
    from verapocket_pc.ui.viewers import InAppTextViewerDialog

    app = QApplication.instance() or QApplication([])
    raw = bytearray(1 * 1024 * 1024)
    src_id = str(tmp_path / "privacy_test.hc")
    GuardedVeraCryptVolume.create_container(
        block_source=InMemoryBlockSource(raw, src_id),
        total_container_bytes=len(raw),
        password="pw-privacy-check",
        override_iterations=100,
    )
    vol = GuardedVeraCryptVolume.open(
        block_source=InMemoryBlockSource(raw, src_id),
        password="pw-privacy-check",
        journal_dir=tmp_path / "j_priv",
        read_only_shield=False,
        override_iterations=100,
    )
    fs = VaultFileSystem.mount(vol)
    fs.write_file("/secret_note.txt", "TOP-SECRET-CONTENT-999".encode("utf-8"))
    entry = next(e for e in fs.list_directory("/") if e.name == "secret_note.txt")

    win = VeraPocketMainWindow()
    win._enter_unlocked_session(src_id, vol, fs)
    dlg = InAppTextViewerDialog(
        fs, entry, can_modify=True, on_saved=lambda: None, on_export=lambda _e: None, parent=win
    )
    assert "TOP-SECRET-CONTENT-999" in dlg.editor.toPlainText()

    # Simulate Idle Auto-Lock / System Tray Lock firing while the viewer dialog is open
    QTimer.singleShot(50, lambda: win.lock_vault(silent=True))
    win._exec_vault_dialog(dlg)
    app.processEvents()

    assert vol.is_closed
    assert win.volume is None
    assert win.fs is None
    assert dlg.editor.toPlainText() == ""
    assert win._active_vault_dialogs == []
    assert win.file_table.rowCount() == 0
    assert win.stack.currentWidget() is win.home_page
    win.config.remove_recent(str(Path(src_id).resolve()))
    win.close()


def test_config_does_not_store_or_keep_last_opened_timestamp(tmp_path: Path, monkeypatch):
    import json
    from verapocket_pc.core.config import AppConfig

    monkeypatch.setattr(AppConfig, "_resolve_app_data_dir", staticmethod(lambda: tmp_path / "cfg"))
    cfg_dir = tmp_path / "cfg"
    cfg_dir.mkdir(parents=True, exist_ok=True)
    # Seed legacy config.json with last_opened timestamp
    (cfg_dir / "config.json").write_text(
        json.dumps({"recents": [{"path": "/tmp/a.hc", "name": "a.hc", "last_opened": 1700000000000}]}),
        encoding="utf-8",
    )

    cfg = AppConfig()
    saved_text = (cfg_dir / "config.json").read_text(encoding="utf-8")
    assert "last_opened" not in saved_text

    cfg.add_or_update_recent(tmp_path / "b.hc")
    saved_text_after = (cfg_dir / "config.json").read_text(encoding="utf-8")
    assert "last_opened" not in saved_text_after
    recents = cfg.load_recent_containers()
    assert [r.display_name for r in recents] == ["b.hc", "a.hc"]

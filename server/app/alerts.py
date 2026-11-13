"""Alert creation and the device watchdog (offline detection, protection tamper detection, retention)."""
from __future__ import annotations

import json
import logging
import sqlite3
import uuid
from pathlib import Path

from .config import Settings
from .db import Database, now
from .notifier import enqueue_for_alert

log = logging.getLogger("safeframe.alerts")


def create_alert(
    conn: sqlite3.Connection,
    settings: Settings,
    *,
    device_id: str,
    parent_id: int,
    kind: str,
    category: str,
    severity: int,
    label: str,
    alert_id: str | None = None,
    matched_text: str | None = None,
    context: str | None = None,
    app_package: str | None = None,
    occurred_at: int | None = None,
    screenshot_path: str | None = None,
) -> bool:
    """Stores an alert and queues its notifications. Returns False if the id already exists."""
    alert_id = alert_id or str(uuid.uuid4())
    cur = conn.execute(
        """INSERT OR IGNORE INTO alerts
           (id, device_id, parent_id, kind, category, severity, label, matched_text, context,
            app_package, occurred_at, received_at, screenshot_path)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        (alert_id, device_id, parent_id, kind, category, severity, label, matched_text, context,
         app_package, occurred_at or now(), now(), screenshot_path),
    )
    if cur.rowcount == 0:
        return False
    enqueue_for_alert(conn, settings, alert_id)
    return True


# Heartbeat status flags that the parent must hear about when they turn off.
WATCHED_FLAGS = {
    "keyboard_enabled": "A SafeFrame billentyűzet ki lett kapcsolva",
    "keyboard_selected": "A gyermek másik billentyűzetre váltott",
    "accessibility_enabled": "A SafeFrame akadálymentesítési szolgáltatás ki lett kapcsolva",
    "protection_running": "A képernyővédelem leállt",
}


def tamper_alerts_for_status(
    conn: sqlite3.Connection, settings: Settings, device: sqlite3.Row, new_status: dict
) -> int:
    """Raises a tamper alert for every watched flag that went from true to false."""
    try:
        old = json.loads(device["last_status"]) if device["last_status"] else {}
    except json.JSONDecodeError:
        old = {}
    created = 0
    for flag, label in WATCHED_FLAGS.items():
        if old.get(flag) is True and new_status.get(flag) is False:
            created += create_alert(
                conn, settings, device_id=device["id"], parent_id=device["parent_id"],
                kind="tamper", category="TAMPER", severity=3 if flag.startswith("keyboard") else 2,
                label=label,
            )
    return created


def check_offline_devices(db: Database, settings: Settings) -> int:
    cutoff = now() - settings.offline_after_minutes * 60
    created = 0
    with db.transaction() as conn:
        rows = conn.execute(
            """SELECT * FROM devices WHERE revoked = 0 AND offline_notified = 0
               AND last_seen IS NOT NULL AND last_seen < ?""",
            (cutoff,),
        ).fetchall()
        for d in rows:
            created += create_alert(
                conn, settings, device_id=d["id"], parent_id=d["parent_id"], kind="offline",
                category="OFFLINE", severity=3,
                label=f"Az eszköz {settings.offline_after_minutes} perce nem jelentkezett "
                      "(kikapcsolták, nincs internet, vagy leállították a SafeFrame-et)",
            )
            conn.execute("UPDATE devices SET offline_notified = 1 WHERE id = ?", (d["id"],))
    return created


def purge_old_alerts(db: Database, settings: Settings) -> int:
    cutoff = now() - settings.retention_days * 86400
    with db.transaction() as conn:
        rows = conn.execute(
            "SELECT id, screenshot_path FROM alerts WHERE received_at < ?", (cutoff,)
        ).fetchall()
        conn.execute("DELETE FROM alerts WHERE received_at < ?", (cutoff,))
        conn.execute("DELETE FROM sessions WHERE expires_at < ?", (now(),))
        conn.execute("DELETE FROM pairing_codes WHERE expires_at < ?", (now() - 86400,))
    for r in rows:
        if r["screenshot_path"]:
            Path(settings.screenshot_dir, r["screenshot_path"]).unlink(missing_ok=True)
    return len(rows)

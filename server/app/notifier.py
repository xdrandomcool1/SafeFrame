"""Reliable parent notifications: every alert gets outbox rows, delivered with retries + backoff."""
from __future__ import annotations

import logging
import smtplib
import sqlite3
import ssl
from email.message import EmailMessage
from email.utils import formatdate, make_msgid
from pathlib import Path

import httpx

from .config import Settings
from .db import Database, now

log = logging.getLogger("safeframe.notifier")

CATEGORY_LABELS = {
    "SELF_HARM": "Önsértés",
    "BULLYING": "Zaklatás",
    "VIOLENCE": "Erőszak / fenyegetés",
    "SEXUAL": "Szexuális tartalom",
    "GROOMING": "Grooming / idegen veszély",
    "DRUGS": "Drog",
    "PROFANITY": "Trágárság",
    "VISUAL_NUDITY": "Meztelen kép a képernyőn",
    "TAMPER": "Védelem módosítva",
    "OFFLINE": "Eszköz nem jelentkezik",
    "TEST": "Teszt",
}

# Kinds that are about the protection itself: always delivered, regardless of min_severity.
ALWAYS_NOTIFY_KINDS = {"tamper", "offline", "test"}

MAX_ATTEMPTS = 40          # with capped backoff this is > 24h of retrying
MAX_BACKOFF_S = 30 * 60


def backoff_seconds(attempts: int) -> int:
    return min(MAX_BACKOFF_S, 15 * (2 ** max(0, attempts - 1)))


def category_label(category: str) -> str:
    return CATEGORY_LABELS.get(category, category)


def enqueue_for_alert(conn: sqlite3.Connection, settings: Settings, alert_id: str) -> int:
    """Creates outbox rows for a freshly stored alert. Returns the number of rows created."""
    row = conn.execute(
        """SELECT a.kind, a.severity, p.notify_email, p.ntfy_topic, p.min_severity
           FROM alerts a JOIN parents p ON p.id = a.parent_id WHERE a.id = ?""",
        (alert_id,),
    ).fetchone()
    if row is None:
        return 0
    if row["kind"] not in ALWAYS_NOTIFY_KINDS and row["severity"] < row["min_severity"]:
        return 0
    channels = []
    if row["ntfy_topic"]:
        channels.append("ntfy")
    if settings.email_enabled and row["notify_email"]:
        channels.append("email")
    t = now()
    for ch in channels:
        conn.execute(
            "INSERT INTO outbox (alert_id, channel, next_attempt_at) VALUES (?, ?, ?)", (alert_id, ch, t)
        )
    return len(channels)


class Notifier:
    def __init__(self, settings: Settings):
        self.settings = settings

    # --- message content -------------------------------------------------------------------
    def _title(self, a: sqlite3.Row) -> str:
        prefix = {3: "🚨", 2: "⚠️"}.get(a["severity"], "ℹ️")
        return f"{prefix} SafeFrame – {a['child_name']}: {category_label(a['category'])}"

    def _link(self, a: sqlite3.Row) -> str:
        return f"{self.settings.public_base_url}/#alert-{a['id']}"

    # --- channels --------------------------------------------------------------------------
    def send_ntfy(self, a: sqlite3.Row) -> None:
        # Only the category goes to ntfy (topics on ntfy.sh are public-by-name); the words and the
        # screenshot stay on our server behind the parent login.
        payload = {
            "topic": a["ntfy_topic"],
            "title": self._title(a),
            "message": f"{a['label']} ({a['device_name']}). Részletek a szülői felületen.",
            "priority": {3: 5, 2: 4}.get(a["severity"], 3),
            "tags": ["warning"] if a["severity"] >= 2 else ["information_source"],
            "click": self._link(a),
        }
        headers = {}
        if self.settings.ntfy_token:
            headers["Authorization"] = f"Bearer {self.settings.ntfy_token}"
        r = httpx.post(self.settings.ntfy_base_url, json=payload, headers=headers, timeout=15)
        r.raise_for_status()

    def send_email(self, a: sqlite3.Row) -> None:
        s = self.settings
        msg = EmailMessage()
        msg["Subject"] = self._title(a)
        msg["From"] = s.smtp_from
        msg["To"] = a["email"]
        msg["Date"] = formatdate(localtime=True)
        msg["Message-ID"] = make_msgid(domain="safeframe")
        lines = [
            f"Gyermek: {a['child_name']} ({a['device_name']})",
            f"Kategória: {category_label(a['category'])} – {a['label']}",
            f"Súlyosság: {a['severity']}/3",
        ]
        if a["matched_text"]:
            lines.append(f"Jelölt szöveg: „{a['matched_text']}”")
        if a["context"]:
            lines.append(f"Környezet: {a['context']}")
        if a["app_package"]:
            lines.append(f"Alkalmazás: {a['app_package']}")
        lines.append("")
        lines.append(f"Megnyitás a szülői felületen: {self._link(a)}")
        msg.set_content("\n".join(lines))
        if a["screenshot_path"]:
            p = Path(s.screenshot_dir, a["screenshot_path"])
            if p.is_file():
                subtype = "png" if p.suffix == ".png" else "jpeg"
                msg.add_attachment(p.read_bytes(), maintype="image", subtype=subtype, filename=f"kepernyo{p.suffix}")

        ctx = ssl.create_default_context()
        if s.smtp_ssl:
            with smtplib.SMTP_SSL(s.smtp_host, s.smtp_port, context=ctx, timeout=30) as smtp:
                self._login_and_send(smtp, msg)
        else:
            with smtplib.SMTP(s.smtp_host, s.smtp_port, timeout=30) as smtp:
                if s.smtp_starttls:
                    smtp.starttls(context=ctx)
                self._login_and_send(smtp, msg)

    def _login_and_send(self, smtp: smtplib.SMTP, msg: EmailMessage) -> None:
        if self.settings.smtp_user:
            smtp.login(self.settings.smtp_user, self.settings.smtp_password)
        smtp.send_message(msg)

    def send(self, channel: str, a: sqlite3.Row) -> None:
        if channel == "ntfy":
            self.send_ntfy(a)
        elif channel == "email":
            self.send_email(a)
        else:
            raise ValueError(f"unknown channel {channel}")


def process_outbox(db: Database, notifier: Notifier, batch: int = 50) -> int:
    """Delivers due outbox rows once. Returns how many were delivered successfully."""
    with db.connect() as conn:
        due = conn.execute(
            """SELECT o.id AS outbox_id, o.channel, o.attempts, a.*, p.email, p.ntfy_topic,
                      d.child_name, d.device_name
               FROM outbox o
               JOIN alerts a ON a.id = o.alert_id
               JOIN parents p ON p.id = a.parent_id
               JOIN devices d ON d.id = a.device_id
               WHERE o.state = 'pending' AND o.next_attempt_at <= ?
               ORDER BY o.next_attempt_at LIMIT ?""",
            (now(), batch),
        ).fetchall()
    delivered = 0
    for row in due:
        try:
            notifier.send(row["channel"], row)
        except Exception as exc:  # noqa: BLE001 - any delivery failure is retried
            attempts = row["attempts"] + 1
            state = "failed" if attempts >= MAX_ATTEMPTS else "pending"
            log.warning("delivery failed: outbox=%s channel=%s attempt=%s: %s",
                        row["outbox_id"], row["channel"], attempts, exc)
            with db.connect() as conn:
                conn.execute(
                    "UPDATE outbox SET attempts=?, next_attempt_at=?, last_error=?, state=? WHERE id=?",
                    (attempts, now() + backoff_seconds(attempts), str(exc)[:500], state, row["outbox_id"]),
                )
        else:
            delivered += 1
            with db.connect() as conn:
                conn.execute(
                    "UPDATE outbox SET attempts=attempts+1, state='sent', last_error=NULL WHERE id=?",
                    (row["outbox_id"],),
                )
    return delivered

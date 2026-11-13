"""Runtime configuration, read once from environment variables (see .env.example)."""
from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path


def _bool(name: str, default: bool) -> bool:
    raw = os.environ.get(name)
    if raw is None or raw == "":
        return default
    return raw.strip().lower() in {"1", "true", "yes", "on"}


def _int(name: str, default: int) -> int:
    raw = os.environ.get(name)
    return int(raw) if raw not in (None, "") else default


@dataclass(frozen=True)
class Settings:
    data_dir: Path = field(default_factory=lambda: Path(os.environ.get("SF_DATA_DIR", "./data")).resolve())
    public_base_url: str = field(default_factory=lambda: os.environ.get("SF_PUBLIC_BASE_URL", "http://localhost:8010").rstrip("/"))
    allow_registration: bool = field(default_factory=lambda: _bool("SF_ALLOW_REGISTRATION", True))
    cookie_secure: bool = field(default_factory=lambda: _bool("SF_COOKIE_SECURE", True))
    session_days: int = field(default_factory=lambda: _int("SF_SESSION_DAYS", 30))

    # Device watchdog: a device that has not called /heartbeat for this long is reported offline.
    offline_after_minutes: int = field(default_factory=lambda: _int("SF_OFFLINE_AFTER_MINUTES", 60))
    retention_days: int = field(default_factory=lambda: _int("SF_RETENTION_DAYS", 30))
    max_screenshot_bytes: int = field(default_factory=lambda: _int("SF_MAX_SCREENSHOT_BYTES", 5 * 1024 * 1024))
    device_alerts_per_hour: int = field(default_factory=lambda: _int("SF_DEVICE_ALERTS_PER_HOUR", 120))

    # Push via ntfy (https://ntfy.sh or self-hosted). Topics are per parent and random.
    ntfy_base_url: str = field(default_factory=lambda: os.environ.get("SF_NTFY_BASE_URL", "https://ntfy.sh").rstrip("/"))
    ntfy_token: str = field(default_factory=lambda: os.environ.get("SF_NTFY_TOKEN", ""))

    # E-mail via SMTP. Leave SF_SMTP_HOST empty to disable e-mail.
    smtp_host: str = field(default_factory=lambda: os.environ.get("SF_SMTP_HOST", ""))
    smtp_port: int = field(default_factory=lambda: _int("SF_SMTP_PORT", 587))
    smtp_user: str = field(default_factory=lambda: os.environ.get("SF_SMTP_USER", ""))
    smtp_password: str = field(default_factory=lambda: os.environ.get("SF_SMTP_PASSWORD", ""))
    smtp_from: str = field(default_factory=lambda: os.environ.get("SF_SMTP_FROM", ""))
    smtp_starttls: bool = field(default_factory=lambda: _bool("SF_SMTP_STARTTLS", True))
    smtp_ssl: bool = field(default_factory=lambda: _bool("SF_SMTP_SSL", False))

    # Background loop periods (seconds). Tests shorten or disable them.
    outbox_interval_s: float = field(default_factory=lambda: float(os.environ.get("SF_OUTBOX_INTERVAL_S", "5")))
    watchdog_interval_s: float = field(default_factory=lambda: float(os.environ.get("SF_WATCHDOG_INTERVAL_S", "60")))
    run_background_tasks: bool = field(default_factory=lambda: _bool("SF_RUN_BACKGROUND_TASKS", True))

    @property
    def email_enabled(self) -> bool:
        return bool(self.smtp_host and self.smtp_from)

    @property
    def db_path(self) -> Path:
        return self.data_dir / "safeframe.sqlite3"

    @property
    def screenshot_dir(self) -> Path:
        return self.data_dir / "screenshots"

"""SafeFrame parent server: receives alerts from child devices and notifies parents."""

import asyncio
import json
import logging
import re
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, File, Form, HTTPException, Request, Response, UploadFile
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, ValidationError, field_validator

from . import security
from .alerts import check_offline_devices, create_alert, purge_old_alerts, tamper_alerts_for_status
from .config import Settings
from .db import Database, now
from .notifier import CATEGORY_LABELS, Notifier, process_outbox

log = logging.getLogger("safeframe")

SESSION_COOKIE = "sf_session"
PAIRING_CODE_TTL_S = 15 * 60
STATIC_DIR = Path(__file__).parent / "static"

DEVICE_CATEGORIES = {"SELF_HARM", "BULLYING", "VIOLENCE", "SEXUAL", "GROOMING", "DRUGS", "PROFANITY",
                     "VISUAL_NUDITY", "TAMPER", "TEST"}
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


# ---------------------------------------------------------------------------------------------
# Request models
# ---------------------------------------------------------------------------------------------
class Credentials(BaseModel):
    email: str = Field(max_length=254)
    password: str = Field(min_length=8, max_length=256)

    @field_validator("email")
    @classmethod
    def _email(cls, v: str) -> str:
        v = v.strip().lower()
        if not EMAIL_RE.match(v):
            raise ValueError("Érvénytelen e-mail cím")
        return v


class SettingsUpdate(BaseModel):
    notify_email: bool | None = None
    min_severity: int | None = Field(default=None, ge=1, le=3)
    regenerate_ntfy_topic: bool = False


class PairingCodeRequest(BaseModel):
    child_name: str = Field(min_length=1, max_length=60)


class PairRequest(BaseModel):
    code: str = Field(min_length=8, max_length=12)
    device_name: str = Field(min_length=1, max_length=80)
    platform: Literal["android", "ios"]
    app_version: str = Field(default="", max_length=40)


class DeviceAlert(BaseModel):
    id: uuid.UUID
    kind: Literal["text", "visual", "tamper", "test"]
    category: str
    severity: int = Field(ge=1, le=3)
    label: str = Field(min_length=1, max_length=200)
    matched_text: str | None = Field(default=None, max_length=500)
    context: str | None = Field(default=None, max_length=1000)
    app_package: str | None = Field(default=None, max_length=200)
    occurred_at: int = Field(gt=0, description="Unix seconds, device clock")

    @field_validator("category")
    @classmethod
    def _category(cls, v: str) -> str:
        if v not in DEVICE_CATEGORIES:
            raise ValueError(f"unknown category {v}")
        return v


class Heartbeat(BaseModel):
    app_version: str = Field(default="", max_length=40)
    keyboard_enabled: bool | None = None
    keyboard_selected: bool | None = None
    accessibility_enabled: bool | None = None
    protection_running: bool | None = None
    pending_alerts: int = Field(default=0, ge=0)


# ---------------------------------------------------------------------------------------------
# App factory
# ---------------------------------------------------------------------------------------------
def create_app(settings: Settings | None = None, notifier: Notifier | None = None) -> FastAPI:
    settings = settings or Settings()
    settings.screenshot_dir.mkdir(parents=True, exist_ok=True)
    db = Database(settings.db_path)
    notifier = notifier or Notifier(settings)
    login_limiter = security.RateLimiter(limit=10, window_s=15 * 60)
    pair_limiter = security.RateLimiter(limit=20, window_s=15 * 60)
    upload_limiter = security.RateLimiter(limit=settings.device_alerts_per_hour, window_s=3600)

    async def outbox_loop() -> None:
        while True:
            try:
                await asyncio.to_thread(process_outbox, db, notifier)
            except Exception:  # noqa: BLE001
                log.exception("outbox loop error")
            await asyncio.sleep(settings.outbox_interval_s)

    async def watchdog_loop() -> None:
        last_purge = 0
        while True:
            try:
                await asyncio.to_thread(check_offline_devices, db, settings)
                if now() - last_purge > 3600:
                    await asyncio.to_thread(purge_old_alerts, db, settings)
                    last_purge = now()
            except Exception:  # noqa: BLE001
                log.exception("watchdog loop error")
            await asyncio.sleep(settings.watchdog_interval_s)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        tasks = []
        if settings.run_background_tasks:
            tasks = [asyncio.create_task(outbox_loop()), asyncio.create_task(watchdog_loop())]
        yield
        for t in tasks:
            t.cancel()

    app = FastAPI(title="SafeFrame Parent Server", version="1.0.0", lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)
    app.state.settings = settings
    app.state.db = db
    app.state.notifier = notifier

    @app.middleware("http")
    async def security_headers(request: Request, call_next):
        response = await call_next(request)
        response.headers.setdefault("X-Content-Type-Options", "nosniff")
        response.headers.setdefault("Referrer-Policy", "no-referrer")
        response.headers.setdefault("X-Frame-Options", "DENY")
        if request.url.path.startswith("/api/"):
            response.headers.setdefault("Cache-Control", "no-store")
        return response

    def client_ip(request: Request) -> str:
        # Behind Cloudflare Tunnel the real client is in CF-Connecting-IP.
        return request.headers.get("cf-connecting-ip") or (request.client.host if request.client else "?")

    # --- auth dependencies -------------------------------------------------------------------
    def current_parent(request: Request):
        token = request.cookies.get(SESSION_COOKIE)
        if not token:
            raise HTTPException(401, "Nincs bejelentkezve")
        with db.connect() as conn:
            row = conn.execute(
                """SELECT p.* FROM sessions s JOIN parents p ON p.id = s.parent_id
                   WHERE s.token_hash = ? AND s.expires_at > ?""",
                (security.token_hash(token), now()),
            ).fetchone()
        if row is None:
            raise HTTPException(401, "A munkamenet lejárt")
        return row

    def current_device(request: Request):
        auth = request.headers.get("authorization", "")
        if not auth.lower().startswith("bearer "):
            raise HTTPException(401, "Missing device token")
        with db.connect() as conn:
            row = conn.execute(
                "SELECT * FROM devices WHERE token_hash = ? AND revoked = 0",
                (security.token_hash(auth[7:].strip()),),
            ).fetchone()
        if row is None:
            raise HTTPException(401, "Unknown or revoked device")
        return row

    Parent = Annotated[object, Depends(current_parent)]
    Device = Annotated[object, Depends(current_device)]

    def start_session(response: Response, parent_id: int) -> None:
        token = security.new_token()
        with db.connect() as conn:
            conn.execute(
                "INSERT INTO sessions (token_hash, parent_id, created_at, expires_at) VALUES (?, ?, ?, ?)",
                (security.token_hash(token), parent_id, now(), now() + settings.session_days * 86400),
            )
        response.set_cookie(
            SESSION_COOKIE, token, max_age=settings.session_days * 86400, httponly=True,
            secure=settings.cookie_secure, samesite="strict", path="/",
        )

    def parent_json(p) -> dict:
        return {
            "email": p["email"],
            "notify_email": bool(p["notify_email"]),
            "email_available": settings.email_enabled,
            "ntfy_topic": p["ntfy_topic"],
            "ntfy_url": f"{settings.ntfy_base_url}/{p['ntfy_topic']}",
            "ntfy_server": settings.ntfy_base_url,
            "min_severity": p["min_severity"],
            "server_url": settings.public_base_url,
        }

    # --- health ------------------------------------------------------------------------------
    @app.get("/api/v1/health")
    def health():
        with db.connect() as conn:
            pending = conn.execute("SELECT COUNT(*) FROM outbox WHERE state='pending'").fetchone()[0]
            failed = conn.execute("SELECT COUNT(*) FROM outbox WHERE state='failed'").fetchone()[0]
        return {"status": "ok", "outbox_pending": pending, "outbox_failed": failed}

    # --- parent auth -------------------------------------------------------------------------
    @app.post("/api/v1/auth/register", status_code=201)
    def register(body: Credentials, request: Request, response: Response):
        if not settings.allow_registration:
            raise HTTPException(403, "A regisztráció ki van kapcsolva")
        if not login_limiter.allow("reg:" + client_ip(request)):
            raise HTTPException(429, "Túl sok próbálkozás, próbáld később")
        try:
            with db.connect() as conn:
                cur = conn.execute(
                    "INSERT INTO parents (email, password_hash, created_at, ntfy_topic) VALUES (?, ?, ?, ?)",
                    (body.email, security.hash_password(body.password), now(), security.new_ntfy_topic()),
                )
                parent_id = cur.lastrowid
        except Exception as exc:
            if "UNIQUE" in str(exc):
                raise HTTPException(409, "Ezzel az e-mail címmel már van fiók") from exc
            raise
        start_session(response, parent_id)
        return {"ok": True}

    @app.post("/api/v1/auth/login")
    def login(body: Credentials, request: Request, response: Response):
        if not login_limiter.allow(f"login:{client_ip(request)}:{body.email}"):
            raise HTTPException(429, "Túl sok próbálkozás, próbáld 15 perc múlva")
        with db.connect() as conn:
            p = conn.execute("SELECT * FROM parents WHERE email = ?", (body.email,)).fetchone()
        if p is None or not security.verify_password(body.password, p["password_hash"]):
            raise HTTPException(401, "Hibás e-mail cím vagy jelszó")
        start_session(response, p["id"])
        return {"ok": True}

    @app.post("/api/v1/auth/logout")
    def logout(request: Request, response: Response):
        token = request.cookies.get(SESSION_COOKIE)
        if token:
            with db.connect() as conn:
                conn.execute("DELETE FROM sessions WHERE token_hash = ?", (security.token_hash(token),))
        response.delete_cookie(SESSION_COOKIE, path="/")
        return {"ok": True}

    # --- parent: settings ----------------------------------------------------------------------
    @app.get("/api/v1/me")
    def me(parent: Parent):
        return parent_json(parent)

    @app.put("/api/v1/me/settings")
    def update_settings(body: SettingsUpdate, parent: Parent):
        with db.connect() as conn:
            if body.notify_email is not None:
                conn.execute("UPDATE parents SET notify_email=? WHERE id=?", (int(body.notify_email), parent["id"]))
            if body.min_severity is not None:
                conn.execute("UPDATE parents SET min_severity=? WHERE id=?", (body.min_severity, parent["id"]))
            if body.regenerate_ntfy_topic:
                conn.execute("UPDATE parents SET ntfy_topic=? WHERE id=?", (security.new_ntfy_topic(), parent["id"]))
            p = conn.execute("SELECT * FROM parents WHERE id=?", (parent["id"],)).fetchone()
        return parent_json(p)

    @app.post("/api/v1/me/test-notification")
    def test_notification(parent: Parent):
        with db.transaction() as conn:
            d = conn.execute(
                "SELECT * FROM devices WHERE parent_id=? AND revoked=0 ORDER BY created_at LIMIT 1",
                (parent["id"],),
            ).fetchone()
            if d is None:
                raise HTTPException(409, "Előbb párosíts egy eszközt")
            create_alert(conn, settings, device_id=d["id"], parent_id=parent["id"], kind="test",
                         category="TEST", severity=1, label="Teszt értesítés a szülői felületről")
        return {"ok": True}

    # --- parent: devices & pairing -------------------------------------------------------------
    @app.post("/api/v1/pairing-codes", status_code=201)
    def new_pairing_code(body: PairingCodeRequest, parent: Parent):
        code = security.new_pairing_code()
        expires = now() + PAIRING_CODE_TTL_S
        with db.connect() as conn:
            conn.execute(
                "INSERT INTO pairing_codes (code, parent_id, child_name, expires_at) VALUES (?, ?, ?, ?)",
                (code, parent["id"], body.child_name.strip(), expires),
            )
        return {"code": f"{code[:4]}-{code[4:]}", "expires_at": expires, "server_url": settings.public_base_url}

    @app.get("/api/v1/devices")
    def list_devices(parent: Parent):
        with db.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM devices WHERE parent_id=? AND revoked=0 ORDER BY created_at", (parent["id"],)
            ).fetchall()
        cutoff = now() - settings.offline_after_minutes * 60
        return [
            {
                "id": r["id"], "child_name": r["child_name"], "device_name": r["device_name"],
                "platform": r["platform"], "app_version": r["app_version"], "last_seen": r["last_seen"],
                "online": bool(r["last_seen"] and r["last_seen"] >= cutoff),
                "status": json.loads(r["last_status"]) if r["last_status"] else {},
            }
            for r in rows
        ]

    @app.delete("/api/v1/devices/{device_id}")
    def revoke_device(device_id: str, parent: Parent):
        with db.connect() as conn:
            cur = conn.execute(
                "UPDATE devices SET revoked=1 WHERE id=? AND parent_id=?", (device_id, parent["id"])
            )
        if cur.rowcount == 0:
            raise HTTPException(404, "Nincs ilyen eszköz")
        return {"ok": True}

    # --- parent: alerts ------------------------------------------------------------------------
    @app.get("/api/v1/alerts")
    def list_alerts(parent: Parent, limit: int = 50, before: int | None = None, unacknowledged: bool = False):
        limit = max(1, min(limit, 200))
        q = """SELECT a.*, d.child_name, d.device_name FROM alerts a JOIN devices d ON d.id = a.device_id
               WHERE a.parent_id = ?"""
        args: list = [parent["id"]]
        if before is not None:
            q += " AND a.occurred_at < ?"
            args.append(before)
        if unacknowledged:
            q += " AND a.acknowledged = 0"
        q += " ORDER BY a.occurred_at DESC LIMIT ?"
        args.append(limit)
        with db.connect() as conn:
            rows = conn.execute(q, args).fetchall()
            unread = conn.execute(
                "SELECT COUNT(*) FROM alerts WHERE parent_id=? AND acknowledged=0", (parent["id"],)
            ).fetchone()[0]
        return {
            "unacknowledged": unread,
            "alerts": [
                {
                    "id": r["id"], "kind": r["kind"], "category": r["category"],
                    "category_label": CATEGORY_LABELS.get(r["category"], r["category"]),
                    "severity": r["severity"], "label": r["label"], "matched_text": r["matched_text"],
                    "context": r["context"], "app_package": r["app_package"],
                    "occurred_at": r["occurred_at"], "received_at": r["received_at"],
                    "has_screenshot": bool(r["screenshot_path"]), "acknowledged": bool(r["acknowledged"]),
                    "child_name": r["child_name"], "device_name": r["device_name"],
                }
                for r in rows
            ],
        }

    def _owned_alert(alert_id: str, parent) -> dict:
        with db.connect() as conn:
            row = conn.execute(
                "SELECT * FROM alerts WHERE id=? AND parent_id=?", (alert_id, parent["id"])
            ).fetchone()
        if row is None:
            raise HTTPException(404, "Nincs ilyen riasztás")
        return row

    @app.get("/api/v1/alerts/{alert_id}/screenshot")
    def alert_screenshot(alert_id: str, parent: Parent):
        row = _owned_alert(alert_id, parent)
        if not row["screenshot_path"]:
            raise HTTPException(404, "Nincs képernyőkép")
        path = settings.screenshot_dir / row["screenshot_path"]
        if not path.is_file():
            raise HTTPException(404, "A képernyőkép már törlődött")
        media = "image/png" if path.suffix == ".png" else "image/jpeg"
        return FileResponse(path, media_type=media, headers={"Cache-Control": "private, max-age=3600"})

    @app.post("/api/v1/alerts/{alert_id}/ack")
    def ack_alert(alert_id: str, parent: Parent):
        _owned_alert(alert_id, parent)
        with db.connect() as conn:
            conn.execute("UPDATE alerts SET acknowledged=1 WHERE id=?", (alert_id,))
        return {"ok": True}

    @app.post("/api/v1/alerts/ack-all")
    def ack_all(parent: Parent):
        with db.connect() as conn:
            conn.execute("UPDATE alerts SET acknowledged=1 WHERE parent_id=?", (parent["id"],))
        return {"ok": True}

    # --- device API ----------------------------------------------------------------------------
    @app.post("/api/v1/devices/pair", status_code=201)
    def pair_device(body: PairRequest, request: Request):
        if not pair_limiter.allow("pair:" + client_ip(request)):
            raise HTTPException(429, "Too many pairing attempts")
        code = re.sub(r"\D", "", body.code)
        token = security.new_token()
        device_id = str(uuid.uuid4())
        with db.transaction() as conn:
            pc = conn.execute(
                "SELECT * FROM pairing_codes WHERE code=? AND used=0 AND expires_at > ?", (code, now())
            ).fetchone()
            if pc is None:
                raise HTTPException(404, "Érvénytelen vagy lejárt párosító kód")
            conn.execute("UPDATE pairing_codes SET used=1 WHERE code=?", (code,))
            conn.execute(
                """INSERT INTO devices (id, parent_id, child_name, device_name, platform, app_version,
                                        token_hash, created_at, last_seen)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (device_id, pc["parent_id"], pc["child_name"], body.device_name.strip(), body.platform,
                 body.app_version, security.token_hash(token), now(), now()),
            )
        return {"device_id": device_id, "device_token": token, "child_name": pc["child_name"]}

    @app.post("/api/v1/device/heartbeat")
    def heartbeat(body: Heartbeat, device: Device):
        status = body.model_dump()
        with db.transaction() as conn:
            fresh = conn.execute("SELECT * FROM devices WHERE id=?", (device["id"],)).fetchone()
            tamper_alerts_for_status(conn, settings, fresh, status)
            conn.execute(
                """UPDATE devices SET last_seen=?, last_status=?, app_version=?, offline_notified=0
                   WHERE id=?""",
                (now(), json.dumps(status), body.app_version or fresh["app_version"], device["id"]),
            )
        return {"ok": True, "server_time": now()}

    @app.post("/api/v1/device/alerts")
    async def upload_alert(
        device: Device,
        alert: Annotated[str, Form(max_length=4000)],
        screenshot: Annotated[UploadFile | None, File()] = None,
    ):
        try:
            data = DeviceAlert.model_validate_json(alert)
        except ValidationError as exc:
            return JSONResponse(status_code=422, content={"detail": json.loads(exc.json())})

        with db.connect() as conn:
            exists = conn.execute("SELECT 1 FROM alerts WHERE id=?", (str(data.id),)).fetchone()
        if exists:
            return JSONResponse(status_code=200, content={"ok": True, "duplicate": True})
        if not upload_limiter.allow(device["id"]):
            raise HTTPException(429, "Too many alerts, retry later")

        shot_name = None
        if screenshot is not None:
            blob = await screenshot.read(settings.max_screenshot_bytes + 1)
            if len(blob) > settings.max_screenshot_bytes:
                raise HTTPException(413, "Screenshot too large")
            if blob.startswith(b"\xff\xd8\xff"):
                ext = ".jpg"
            elif blob.startswith(b"\x89PNG\r\n\x1a\n"):
                ext = ".png"
            else:
                raise HTTPException(415, "Screenshot must be JPEG or PNG")
            shot_name = f"{data.id}{ext}"
            tmp = settings.screenshot_dir / (shot_name + ".tmp")
            tmp.write_bytes(blob)
            tmp.replace(settings.screenshot_dir / shot_name)

        # Clamp absurd device clocks to the receive time so ordering stays sane.
        occurred = data.occurred_at if abs(data.occurred_at - now()) < 7 * 86400 else now()
        with db.transaction() as conn:
            created = create_alert(
                conn, settings, alert_id=str(data.id), device_id=device["id"], parent_id=device["parent_id"],
                kind=data.kind, category=data.category, severity=data.severity, label=data.label,
                matched_text=data.matched_text, context=data.context, app_package=data.app_package,
                occurred_at=occurred, screenshot_path=shot_name,
            )
            conn.execute("UPDATE devices SET last_seen=?, offline_notified=0 WHERE id=?", (now(), device["id"]))
        return JSONResponse(status_code=201 if created else 200, content={"ok": True, "duplicate": not created})

    # --- parent web app (PWA) ----------------------------------------------------------------
    app.mount("/", StaticFiles(directory=STATIC_DIR, html=True), name="static")
    return app


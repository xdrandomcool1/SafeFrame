import json
import uuid

import pytest
from fastapi.testclient import TestClient

from app.alerts import check_offline_devices, purge_old_alerts
from app.config import Settings
from app.db import now
from app.main import create_app
from app.notifier import Notifier, backoff_seconds, process_outbox

JPEG = b"\xff\xd8\xff\xe0" + b"\x00" * 64
PNG = b"\x89PNG\r\n\x1a\n" + b"\x00" * 64


class FakeNotifier(Notifier):
    def __init__(self, settings):
        super().__init__(settings)
        self.sent = []
        self.fail = False

    def send(self, channel, a):
        if self.fail:
            raise RuntimeError("network down")
        self.sent.append((channel, a["kind"], a["category"], a["label"]))


@pytest.fixture
def env(tmp_path):
    settings = Settings(
        data_dir=tmp_path, cookie_secure=False, run_background_tasks=False,
        public_base_url="https://szulo.example", smtp_host="smtp.example", smtp_from="sf@example.com",
        offline_after_minutes=60,
    )
    notifier = FakeNotifier(settings)
    app = create_app(settings, notifier)
    with TestClient(app) as client:
        yield client, app, notifier


def register(client, email="szulo@example.com", password="nagyontitkos1"):
    r = client.post("/api/v1/auth/register", json={"email": email, "password": password})
    assert r.status_code == 201, r.text


def pair(client, child="Bence"):
    r = client.post("/api/v1/pairing-codes", json={"child_name": child})
    assert r.status_code == 201
    code = r.json()["code"]
    assert len(code) == 9 and code[4] == "-"
    r = client.post("/api/v1/devices/pair", json={
        "code": code, "device_name": "Samsung A33", "platform": "android", "app_version": "0.2.0"})
    assert r.status_code == 201, r.text
    body = r.json()
    assert body["child_name"] == child
    return {"Authorization": f"Bearer {body['device_token']}"}, code


def alert_payload(**over):
    a = {
        "id": str(uuid.uuid4()), "kind": "text", "category": "SELF_HARM", "severity": 3,
        "label": "Halálvágy kifejezése", "matched_text": "meg akarok halni",
        "context": "nem bírom már, meg akarok halni", "app_package": "com.whatsapp", "occurred_at": now(),
    }
    a.update(over)
    return a


def upload(client, headers, payload, screenshot=None):
    files = {"screenshot": ("s.jpg", screenshot, "image/jpeg")} if screenshot is not None else None
    return client.post("/api/v1/device/alerts", headers=headers,
                       data={"alert": json.dumps(payload)}, files=files)


def test_full_flow_alert_with_screenshot_is_delivered_on_all_channels(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)

    payload = alert_payload()
    r = upload(client, headers, payload, JPEG)
    assert r.status_code == 201, r.text

    # Idempotent: the device retries after a lost response -> no duplicate alert / notification.
    r = upload(client, headers, payload, JPEG)
    assert r.status_code == 200 and r.json()["duplicate"] is True

    assert process_outbox(app.state.db, notifier) == 2
    assert sorted(c for c, *_ in notifier.sent) == ["email", "ntfy"]

    alerts = client.get("/api/v1/alerts").json()
    assert alerts["unacknowledged"] == 1
    a = alerts["alerts"][0]
    assert a["matched_text"] == "meg akarok halni" and a["has_screenshot"] and a["child_name"] == "Bence"
    shot = client.get(f"/api/v1/alerts/{a['id']}/screenshot")
    assert shot.status_code == 200 and shot.content == JPEG

    assert client.post(f"/api/v1/alerts/{a['id']}/ack").status_code == 200
    assert client.get("/api/v1/alerts").json()["unacknowledged"] == 0


def test_failed_delivery_is_retried_with_backoff(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)
    upload(client, headers, alert_payload())

    notifier.fail = True
    assert process_outbox(app.state.db, notifier) == 0
    with app.state.db.connect() as conn:
        rows = conn.execute("SELECT * FROM outbox").fetchall()
        assert all(r["state"] == "pending" and r["attempts"] == 1 for r in rows)
        assert all(r["next_attempt_at"] > now() for r in rows)
        conn.execute("UPDATE outbox SET next_attempt_at = 0")

    notifier.fail = False
    assert process_outbox(app.state.db, notifier) == 2
    assert backoff_seconds(1) == 15 and backoff_seconds(30) == 1800


def test_min_severity_filters_notifications_but_keeps_alert(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)
    upload(client, headers, alert_payload(category="PROFANITY", severity=1, label="Trágár beszéd"))
    assert process_outbox(app.state.db, notifier) == 0
    assert len(client.get("/api/v1/alerts").json()["alerts"]) == 1

    client.put("/api/v1/me/settings", json={"min_severity": 1, "notify_email": False})
    upload(client, headers, alert_payload(category="PROFANITY", severity=1, label="Trágár beszéd"))
    process_outbox(app.state.db, notifier)
    assert [c for c, *_ in notifier.sent] == ["ntfy"]


def test_heartbeat_raises_tamper_alert_when_keyboard_switched(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)
    ok = {"app_version": "0.2.0", "keyboard_enabled": True, "keyboard_selected": True,
          "accessibility_enabled": True, "protection_running": True}
    assert client.post("/api/v1/device/heartbeat", headers=headers, json=ok).status_code == 200
    assert client.get("/api/v1/alerts").json()["alerts"] == []

    switched = dict(ok, keyboard_selected=False)
    client.post("/api/v1/device/heartbeat", headers=headers, json=switched)
    client.post("/api/v1/device/heartbeat", headers=headers, json=switched)  # no repeat alert
    alerts = client.get("/api/v1/alerts").json()["alerts"]
    assert [(a["kind"], a["category"]) for a in alerts] == [("tamper", "TAMPER")]
    # Tamper alerts ignore min_severity.
    client.put("/api/v1/me/settings", json={"min_severity": 3})
    assert process_outbox(app.state.db, notifier) == 2

    dev = client.get("/api/v1/devices").json()[0]
    assert dev["online"] and dev["status"]["keyboard_selected"] is False


def test_offline_watchdog_alerts_once(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)
    with app.state.db.connect() as conn:
        conn.execute("UPDATE devices SET last_seen = ?", (now() - 2 * 3600,))
    s = app.state.settings
    assert check_offline_devices(app.state.db, s) == 1
    assert check_offline_devices(app.state.db, s) == 0
    assert client.get("/api/v1/alerts").json()["alerts"][0]["category"] == "OFFLINE"
    # A heartbeat re-arms the watchdog.
    client.post("/api/v1/device/heartbeat", headers=headers, json={})
    with app.state.db.connect() as conn:
        conn.execute("UPDATE devices SET last_seen = ?", (now() - 2 * 3600,))
    assert check_offline_devices(app.state.db, s) == 1


def test_pairing_code_is_single_use_and_revocation_blocks_device(env):
    client, app, notifier = env
    register(client)
    headers, code = pair(client)
    r = client.post("/api/v1/devices/pair", json={"code": code, "device_name": "x", "platform": "ios"})
    assert r.status_code == 404

    dev_id = client.get("/api/v1/devices").json()[0]["id"]
    assert client.delete(f"/api/v1/devices/{dev_id}").status_code == 200
    assert upload(client, headers, alert_payload()).status_code == 401


def test_parent_isolation_and_auth(env):
    client, app, notifier = env
    register(client, "a@example.com")
    headers, _ = pair(client)
    upload(client, headers, alert_payload(), PNG)
    alert_id = client.get("/api/v1/alerts").json()["alerts"][0]["id"]
    client.post("/api/v1/auth/logout")
    assert client.get("/api/v1/alerts").status_code == 401

    register(client, "b@example.com")
    assert client.get("/api/v1/alerts").json()["alerts"] == []
    assert client.get(f"/api/v1/alerts/{alert_id}/screenshot").status_code == 404

    client.post("/api/v1/auth/logout")
    assert client.post("/api/v1/auth/login", json={"email": "a@example.com", "password": "rossz-jelszo"}).status_code == 401
    assert client.post("/api/v1/auth/login", json={"email": "A@example.com", "password": "nagyontitkos1"}).status_code == 200
    assert len(client.get("/api/v1/alerts").json()["alerts"]) == 1


def test_upload_validation(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)
    assert upload(client, headers, alert_payload(category="NOPE")).status_code == 422
    assert upload(client, headers, alert_payload(severity=7)).status_code == 422
    assert upload(client, headers, alert_payload(), b"GIF89a....").status_code == 415
    assert upload(client, {"Authorization": "Bearer nope"}, alert_payload()).status_code == 401


def test_retention_purges_alert_and_screenshot(env):
    client, app, notifier = env
    register(client)
    headers, _ = pair(client)
    upload(client, headers, alert_payload(), JPEG)
    shots = list(app.state.settings.screenshot_dir.iterdir())
    assert len(shots) == 1
    with app.state.db.connect() as conn:
        conn.execute("UPDATE alerts SET received_at = 0")
    assert purge_old_alerts(app.state.db, app.state.settings) == 1
    assert list(app.state.settings.screenshot_dir.iterdir()) == []


def test_static_dashboard_and_health(env):
    client, app, notifier = env
    r = client.get("/")
    assert r.status_code == 200 and "SafeFrame" in r.text
    assert client.get("/api/v1/health").json()["status"] == "ok"

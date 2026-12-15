"""Kid Tracker: location + battery from the Kid Tracker app, plus remote lock / ringer / volume."""

from __future__ import annotations

import asyncio
from datetime import timedelta
import json
import logging
import time

from aiohttp import web
import voluptuous as vol

from homeassistant.components import persistent_notification, webhook
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, ServiceCall, callback
from homeassistant.exceptions import ServiceValidationError
import homeassistant.helpers.config_validation as cv
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.event import async_track_time_interval
from homeassistant.helpers.network import NoURLAvailableError, get_url
from homeassistant.helpers.storage import Store
from homeassistant.util.location import distance

from .const import (
    CONF_CLOUDHOOK_URL,
    CONF_WEBHOOK_ID,
    DOMAIN,
    LATEST_FILE,
    PLATFORMS,
    RINGER_MODES,
    EVENT_TYPES,
    SIGNAL_EVENT,
    SIGNAL_LATEST,
    SIGNAL_NEW_DEVICE,
    SIGNAL_UPDATE,
    STORAGE_KEY,
    STORAGE_VERSION,
)

_LOGGER = logging.getLogger(__name__)

GOOD_FIX_M = 30          # a fix this accurate (metres) counts as a real GPS fix (indoor GPS is ~7-20 m)
GOOD_FIX_HOLD_S = 900    # rough fixes can't override a good fix younger than this
JUMP_M = 75              # a fix this much farther than both accuracies needs a second fix to agree

# Fields where a change on a background check-in is worth writing a new state.
_WATCHED = (
    "batt", "charging", "ringer", "vol", "lock_ok", "sound_ok",
    "locked", "overlay_ok", "install_ok", "app_version",
)

COMMAND_SCHEMA = vol.Schema(
    {
        vol.Required("kid"): cv.string,
        vol.Required("command"): vol.In(["lock", "unlock", "ringer", "volume", "update", "locate", "live"]),
        vol.Optional("seconds"): vol.All(vol.Coerce(int), vol.Range(min=0, max=900)),
        vol.Optional("mode"): vol.In(RINGER_MODES),
        vol.Optional("level"): vol.All(vol.Coerce(int), vol.Range(min=0, max=100)),
    }
)


def _clean(data: dict) -> dict | None:
    """Validate and normalise an incoming payload. Returns None if invalid."""
    try:
        dev_id = str(data["id"]).strip()[:64]
        name = str(data.get("name") or dev_id).strip()[:40]
    except (KeyError, TypeError, ValueError):
        return None
    if not dev_id:
        return None
    out = {"id": dev_id, "name": name}
    for key in ("lat", "lon", "acc", "speed", "alt", "ts"):
        if data.get(key) is not None:
            try:
                out[key] = float(data[key])
            except (TypeError, ValueError):
                pass
    if "lat" in out and not -90 <= out["lat"] <= 90:
        return None
    if "lon" in out and not -180 <= out["lon"] <= 180:
        return None
    for key in ("batt", "vol"):
        if data.get(key) is not None:
            try:
                out[key] = max(0, min(100, int(data[key])))
            except (TypeError, ValueError):
                pass
    for key in ("charging", "lock_ok", "sound_ok", "locked", "overlay_ok", "install_ok"):
        if data.get(key) is not None:
            out[key] = bool(data[key])
    if data.get("ringer") in RINGER_MODES:
        out["ringer"] = data["ringer"]
    try:
        if data.get("app_version") is not None:
            out["app_version"] = int(data["app_version"])
    except (TypeError, ValueError):
        pass
    if data.get("app_version_name") is not None:
        out["app_version_name"] = str(data["app_version_name"])[:20]
    diag = data.get("diag")
    if isinstance(diag, dict):
        out["diag"] = {
            "service": bool(diag.get("service")),
            "push": bool(diag.get("push")),
            "battery_exempt": bool(diag.get("battery_exempt")),
            "status": str(diag.get("status") or "")[:120],
            "error": str(diag.get("error") or "")[:150],
        }
    push = data.get("push")
    if isinstance(push, str) and push.startswith(("https://", "http://")) and len(push) < 200:
        out["push"] = push
    return out


async def _ping(hass: HomeAssistant, url: str) -> None:
    """Nudge the phone to check in now (the ping carries no command)."""
    try:
        session = async_get_clientsession(hass)
        async with asyncio.timeout(10):
            await session.post(url, data="check-in", headers={"Title": "Kid Tracker"})
    except Exception:  # noqa: BLE001 - phone still picks it up on its next minute check-in
        _LOGGER.debug("Push ping to %s failed", url, exc_info=True)


def build_update_command(hass: HomeAssistant, latest: dict) -> dict | None:
    """Command telling a phone to download and install the newest app from /local."""
    if not latest:
        return None
    try:
        base = get_url(hass, allow_internal=False, prefer_external=True, allow_cloud=True)
    except NoURLAvailableError:
        try:
            base = get_url(hass)
        except NoURLAvailableError:
            return None
    return {
        "cmd": "update",
        "url": f"{base}/local/kid_tracker/{latest['file']}",
        "sha256": latest.get("sha256", ""),
        "version": latest["version"],
        "version_name": latest.get("version_name", str(latest["version"])),
    }


def _read_latest(path: str) -> dict:
    try:
        with open(path, encoding="utf-8") as f:
            d = json.load(f)
        if int(d.get("version", 0)) > 0 and d.get("file"):
            return d
    except (OSError, ValueError, TypeError):
        pass
    return {}


@callback
def async_queue_command(hass: HomeAssistant, entry_id: str, dev_id: str, cmd: dict) -> None:
    """Queue a command for a phone; it's handed over on the phone's next check-in."""
    runtime = hass.data[DOMAIN][entry_id]
    dev = runtime["devices"][dev_id]
    same = {"lock", "unlock"} if cmd["cmd"] in ("lock", "unlock") else {cmd["cmd"]}
    pending = [c for c in dev.get("pending", []) if c["cmd"] not in same]
    pending.append(cmd)
    dev["pending"] = pending
    runtime["store"].async_delay_save(lambda: runtime["devices"], 2)
    async_dispatcher_send(hass, SIGNAL_UPDATE.format(entry_id, dev_id))
    if dev.get("push"):
        hass.async_create_background_task(_ping(hass, dev["push"]), "kid_tracker_ping")


def _in_home_zone(hass: HomeAssistant, lat: float, lon: float, acc: float) -> bool:
    from homeassistant.components.zone import async_active_zone

    z = async_active_zone(hass, lat, lon, acc or 0)
    return z is not None and z.entity_id == "zone.home"


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    """Set up Kid Tracker from a config entry."""
    store = Store(hass, STORAGE_VERSION, STORAGE_KEY)
    devices: dict = (await store.async_load()) or {}

    runtime = {"devices": devices, "store": store, "latest": {}}
    hass.data.setdefault(DOMAIN, {})[entry.entry_id] = runtime

    latest_path = hass.config.path(LATEST_FILE)

    async def refresh_latest(_now=None) -> None:
        latest = await hass.async_add_executor_job(_read_latest, latest_path)
        if latest != runtime["latest"]:
            runtime["latest"] = latest
            async_dispatcher_send(hass, SIGNAL_LATEST.format(entry.entry_id))

    await refresh_latest()
    entry.async_on_unload(async_track_time_interval(hass, refresh_latest, timedelta(minutes=5)))

    async def handle_check_update(call: ServiceCall) -> None:
        await refresh_latest()

    hass.services.async_register(DOMAIN, "check_app_update", handle_check_update)

    webhook_id = entry.data[CONF_WEBHOOK_ID]

    async def handle_webhook(hass: HomeAssistant, wh_id: str, request: web.Request):
        try:
            data = await request.json()
        except ValueError:
            return web.Response(status=400, text="bad json")
        if not isinstance(data, dict):
            return web.Response(status=400, text="bad payload")
        payload = _clean(data)
        if payload is None:
            return web.Response(status=400, text="bad payload")
        is_poll = data.get("action") == "poll"

        dev_id = payload["id"]
        is_new = dev_id not in devices
        prev = devices.get(dev_id, {})

        # Indoors a phone sometimes reports a rough Wi-Fi/cell location (60-100 m+ off) between
        # good GPS fixes. Don't let one of those override a good fix from the last 15 minutes,
        # or the phone "leaves" and "comes back" while it's lying on a bed.
        now_ts = time.time()
        if "lat" in payload:
            acc = payload.get("acc") or 0
            if acc <= GOOD_FIX_M:
                payload["good_fix_at"] = now_ts
            elif (
                prev.get("lat") is not None
                and (prev.get("acc") or 0) <= GOOD_FIX_M
                and now_ts - prev.get("good_fix_at", 0) < GOOD_FIX_HOLD_S
            ):
                for k in ("lat", "lon", "acc", "speed", "alt", "ts"):
                    payload.pop(k, None)
                payload["rough_fixes_ignored"] = prev.get("rough_fixes_ignored", 0) + 1

        # A single fix that suddenly lands far from the last position is held back until the
        # next fix agrees with it. Phones occasionally report a bogus spot (even claiming good
        # accuracy) between real fixes; a real trip produces fixes that agree with each other.
        if "lat" in payload and prev.get("lat") is not None:
            acc = payload.get("acc") or 0
            jump = distance(prev["lat"], prev["lon"], payload["lat"], payload["lon"]) or 0
            if jump > JUMP_M + acc + (prev.get("acc") or 0):
                pend = prev.get("pending_fix")
                agrees = (
                    pend is not None
                    and now_ts - pend["t"] < 300
                    and (distance(pend["lat"], pend["lon"], payload["lat"], payload["lon"]) or 0)
                    <= JUMP_M + acc + pend["acc"]
                )
                if agrees:
                    payload["pending_fix"] = None
                else:
                    payload["pending_fix"] = {
                        "lat": payload["lat"], "lon": payload["lon"], "acc": acc, "t": now_ts,
                    }
                    for k in ("lat", "lon", "acc", "speed", "alt", "ts", "good_fix_at"):
                        payload.pop(k, None)
                    payload["jumps_ignored"] = prev.get("jumps_ignored", 0) + 1
            else:
                payload["pending_fix"] = None
        merged = {**prev, **payload}  # battery-only updates keep the last location
        merged["received"] = time.time()

        # Ring-when-home: switch the ringer back on when the phone arrives home.
        if "lat" in payload and "lon" in payload:
            at_home = _in_home_zone(hass, payload["lat"], payload["lon"], payload.get("acc", 0))
            if (
                at_home
                and prev.get("at_home") is False
                and merged.get("ring_at_home", True)
                and merged.get("ringer") != "normal"
            ):
                merged["pending"] = [c for c in merged.get("pending", []) if c["cmd"] != "ringer"]
                merged["pending"].append({"cmd": "ringer", "mode": "normal"})
                _LOGGER.info("%s arrived home: turning ringer back on", merged.get("name"))
            merged["at_home"] = at_home

        ev = data.get("event")
        if ev in EVENT_TYPES:
            detail = str(data.get("detail") or "")[:100]
            hass.bus.async_fire(
                f"{DOMAIN}_event",
                {"kid": merged.get("name"), "kid_id": dev_id, "type": ev, "detail": detail},
            )
            async_dispatcher_send(hass, SIGNAL_EVENT.format(entry.entry_id, dev_id), ev, detail)

        commands = merged.pop("pending", [])
        devices[dev_id] = merged
        store.async_delay_save(lambda: devices, 5)

        changed = any(prev.get(k) != merged.get(k) for k in _WATCHED)
        if is_new:
            persistent_notification.async_dismiss(hass, "kid_tracker_setup")
            async_dispatcher_send(hass, SIGNAL_NEW_DEVICE.format(entry.entry_id), dev_id)
        elif not is_poll or changed or commands:
            async_dispatcher_send(hass, SIGNAL_UPDATE.format(entry.entry_id, dev_id))
        return web.json_response({"ok": True, "commands": commands})

    webhook.async_register(
        hass, DOMAIN, "Kid Tracker", webhook_id, handle_webhook, allowed_methods=["POST"]
    )

    async def handle_command(call: ServiceCall) -> None:
        kid = call.data["kid"].strip().lower()
        dev_id = next(
            (d for d, v in devices.items() if d.lower() == kid or str(v.get("name", "")).lower() == kid),
            None,
        )
        if dev_id is None:
            raise ServiceValidationError(f"No Kid Tracker phone called '{call.data['kid']}'")
        c = call.data["command"]
        if c in ("lock", "unlock", "locate"):
            cmd = {"cmd": c}
        elif c == "live":
            cmd = {"cmd": "live", "seconds": call.data.get("seconds", 300)}
        elif c == "update":
            cmd = build_update_command(hass, runtime["latest"])
            if cmd is None:
                raise ServiceValidationError("No app update has been published to Home Assistant")
        elif c == "ringer":
            if "mode" not in call.data:
                raise ServiceValidationError("ringer needs a mode: normal, vibrate or silent")
            cmd = {"cmd": "ringer", "mode": call.data["mode"]}
            if "level" in call.data:
                cmd["level"] = call.data["level"]
        else:
            if "level" not in call.data:
                raise ServiceValidationError("volume needs a level (0-100)")
            cmd = {"cmd": "volume", "level": call.data["level"]}
        async_queue_command(hass, entry.entry_id, dev_id, cmd)

    hass.services.async_register(DOMAIN, "command", handle_command, schema=COMMAND_SCHEMA)

    # Nabu Casa: create a cloud webhook so phones can reach HA away from home.
    cloud_url = entry.data.get(CONF_CLOUDHOOK_URL)
    if cloud_url is None:
        try:
            from homeassistant.components import cloud

            if cloud.async_active_subscription(hass):
                cloud_url = await cloud.async_get_or_create_cloudhook(hass, webhook_id)
                hass.config_entries.async_update_entry(
                    entry, data={**entry.data, CONF_CLOUDHOOK_URL: cloud_url}
                )
        except Exception:  # noqa: BLE001 - cloud is optional
            _LOGGER.debug("Nabu Casa cloudhook not available", exc_info=True)

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)

    if not devices:
        _show_setup_notification(hass, webhook_id, cloud_url)
    return True


def _show_setup_notification(hass: HomeAssistant, webhook_id: str, cloud_url: str | None) -> None:
    lines = ["Enter one of these in the **Kid Tracker** app on each child's phone.\n"]
    if cloud_url:
        lines.append(f"**Works anywhere (Nabu Casa):**\n`{cloud_url}`\n")
    try:
        ext = get_url(hass, allow_internal=False, prefer_external=True)
        lines.append(f"**External URL:**\n`{ext}/api/webhook/{webhook_id}`\n")
    except NoURLAvailableError:
        pass
    try:
        local = get_url(hass, allow_external=False)
        lines.append(f"**Home Wi-Fi only:**\n`{local}/api/webhook/{webhook_id}`\n")
    except NoURLAvailableError:
        lines.append(f"**Webhook ID:** `{webhook_id}`\n")
    lines.append("\nThis note goes away for good once the first phone checks in.")
    persistent_notification.async_create(
        hass, "\n".join(lines), title="Kid Tracker webhook", notification_id="kid_tracker_setup"
    )


async def async_unload_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    """Unload a config entry."""
    webhook.async_unregister(hass, entry.data[CONF_WEBHOOK_ID])
    hass.services.async_remove(DOMAIN, "command")
    hass.services.async_remove(DOMAIN, "check_app_update")
    runtime = hass.data[DOMAIN].get(entry.entry_id)
    if runtime:
        await runtime["store"].async_save(runtime["devices"])
    ok = await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
    if ok:
        hass.data[DOMAIN].pop(entry.entry_id, None)
    return ok


async def async_remove_entry(hass: HomeAssistant, entry: ConfigEntry) -> None:
    """Clean up stored devices and the cloudhook when the integration is deleted."""
    await Store(hass, STORAGE_VERSION, STORAGE_KEY).async_remove()
    if entry.data.get(CONF_CLOUDHOOK_URL):
        try:
            from homeassistant.components import cloud

            await cloud.async_delete_cloudhook(hass, entry.data[CONF_WEBHOOK_ID])
        except Exception:  # noqa: BLE001
            pass

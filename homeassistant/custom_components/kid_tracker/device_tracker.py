"""GPS device tracker for each child's phone."""

from __future__ import annotations

from datetime import datetime, timezone

from homeassistant.components.device_tracker import SourceType, TrackerEntity

from .const import DOMAIN
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(
        hass, entry, async_add_entities, lambda e, devs, d: [KidTracker(e, devs, d)]
    )


class KidTracker(KidTrackerEntity, TrackerEntity):
    """Location of one phone."""

    _attr_name = None  # use the device name, e.g. device_tracker.gavin
    _attr_icon = "mdi:account-child-circle"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_location"

    @property
    def source_type(self) -> SourceType:
        return SourceType.GPS

    @property
    def latitude(self) -> float | None:
        return self._data.get("lat")

    @property
    def longitude(self) -> float | None:
        return self._data.get("lon")

    @property
    def location_accuracy(self) -> float:
        return self._data.get("acc") or 0

    @property
    def extra_state_attributes(self) -> dict:
        d = self._data
        attrs = {"kid_tracker": True, "kid_tracker_id": self._dev_id}
        if "batt" in d:
            attrs["battery"] = d["batt"]
        if "charging" in d:
            attrs["charging"] = d["charging"]
        if "ringer" in d:
            attrs["ringer"] = d["ringer"]
        if "vol" in d:
            attrs["ring_volume"] = d["vol"]
        attrs["can_lock"] = d.get("lock_ok", False)
        attrs["can_set_sound"] = d.get("sound_ok", False)
        attrs["commands_waiting"] = len(d.get("pending", []))
        attrs["locked"] = d.get("locked", False)
        diag = d.get("diag") or {}
        if diag:
            attrs["service_running"] = diag.get("service")
            attrs["push_connected"] = diag.get("push")
            attrs["battery_unrestricted"] = diag.get("battery_exempt")
            attrs["phone_status"] = diag.get("status")
            if diag.get("error"):
                attrs["service_error"] = diag.get("error")
        attrs["can_full_lock"] = bool(d.get("overlay_ok")) and bool(d.get("lock_ok"))
        if "app_version_name" in d:
            attrs["app_version"] = d["app_version_name"]
        latest = self.hass.data[DOMAIN][self._entry_id].get("latest", {}) if self.hass else {}
        attrs["update_available"] = bool(latest) and int(latest.get("version", 0)) > int(d.get("app_version", 0) or 0)
        if d.get("jumps_ignored"):
            attrs["jumps_ignored"] = d["jumps_ignored"]
        if d.get("rough_fixes_ignored"):
            attrs["rough_fixes_ignored"] = d["rough_fixes_ignored"]
        if "speed" in d:
            attrs["speed_mps"] = round(d["speed"], 1)
        if "ts" in d:
            attrs["fix_time"] = datetime.fromtimestamp(d["ts"] / 1000, timezone.utc).isoformat()
        if "received" in d:
            attrs["last_seen"] = datetime.fromtimestamp(d["received"], timezone.utc).isoformat()
        return attrs

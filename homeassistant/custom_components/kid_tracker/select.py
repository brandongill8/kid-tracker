"""Ringer mode (Ring / Vibrate / Silent) for each child's phone."""

from __future__ import annotations

from homeassistant.components.select import SelectEntity

from . import async_queue_command
from .const import RINGER_MODES
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(hass, entry, async_add_entities, lambda e, devs, d: [Ringer(e, devs, d)])


class Ringer(KidTrackerEntity, SelectEntity):
    _attr_name = "Ringer"
    _attr_options = RINGER_MODES

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_ringer"

    @property
    def icon(self):
        return {"normal": "mdi:bell-ring", "vibrate": "mdi:vibrate", "silent": "mdi:bell-off"}.get(
            self.current_option, "mdi:bell"
        )

    @property
    def current_option(self):
        # Show what's queued until the phone confirms it.
        for c in self._data.get("pending", []):
            if c["cmd"] == "ringer":
                return c["mode"]
        return self._data.get("ringer")

    async def async_select_option(self, option: str) -> None:
        async_queue_command(self.hass, self._entry_id, self._dev_id, {"cmd": "ringer", "mode": option})

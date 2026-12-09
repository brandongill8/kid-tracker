"""Lock-screen button for each child's phone."""

from __future__ import annotations

from homeassistant.components.button import ButtonEntity

from . import async_queue_command
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(hass, entry, async_add_entities, lambda e, devs, d: [LockButton(e, devs, d)])


class LockButton(KidTrackerEntity, ButtonEntity):
    _attr_name = "Lock screen"
    _attr_icon = "mdi:cellphone-lock"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_lock"

    async def async_press(self) -> None:
        async_queue_command(self.hass, self._entry_id, self._dev_id, {"cmd": "lock"})

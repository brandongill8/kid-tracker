"""Ring volume (0-100 %) for each child's phone."""

from __future__ import annotations

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.const import PERCENTAGE

from . import async_queue_command
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(hass, entry, async_add_entities, lambda e, devs, d: [RingVolume(e, devs, d)])


class RingVolume(KidTrackerEntity, NumberEntity):
    _attr_name = "Ring volume"
    _attr_icon = "mdi:volume-high"
    _attr_native_min_value = 0
    _attr_native_max_value = 100
    _attr_native_step = 10
    _attr_native_unit_of_measurement = PERCENTAGE
    _attr_mode = NumberMode.SLIDER

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_ring_volume"

    @property
    def native_value(self):
        for c in self._data.get("pending", []):
            if c["cmd"] == "volume":
                return c["level"]
        return self._data.get("vol")

    async def async_set_native_value(self, value: float) -> None:
        async_queue_command(self.hass, self._entry_id, self._dev_id, {"cmd": "volume", "level": int(value)})

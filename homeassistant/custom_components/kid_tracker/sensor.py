"""Battery and last-seen sensors for each child's phone."""

from __future__ import annotations

from datetime import datetime, timezone

from homeassistant.components.sensor import (
    SensorDeviceClass,
    SensorEntity,
    SensorStateClass,
)
from homeassistant.const import PERCENTAGE

from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(
        hass,
        entry,
        async_add_entities,
        lambda e, devs, d: [Battery(e, devs, d), LastSeen(e, devs, d)],
    )


class Battery(KidTrackerEntity, SensorEntity):
    _attr_device_class = SensorDeviceClass.BATTERY
    _attr_native_unit_of_measurement = PERCENTAGE
    _attr_state_class = SensorStateClass.MEASUREMENT
    _attr_name = "Battery"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_battery"

    @property
    def native_value(self):
        return self._data.get("batt")

    @property
    def extra_state_attributes(self):
        return {"charging": self._data.get("charging")}


class LastSeen(KidTrackerEntity, SensorEntity):
    _attr_device_class = SensorDeviceClass.TIMESTAMP
    _attr_name = "Last seen"
    _attr_icon = "mdi:clock-check-outline"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_last_seen"

    @property
    def native_value(self):
        r = self._data.get("received")
        return datetime.fromtimestamp(r, timezone.utc) if r else None

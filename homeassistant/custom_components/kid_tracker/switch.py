"""'Ring when home' switch: turn the ringer back on when the phone gets home."""

from __future__ import annotations

from homeassistant.components.switch import SwitchEntity

from . import async_queue_command
from .const import DOMAIN
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(
        hass,
        entry,
        async_add_entities,
        lambda e, devs, d: [DeviceLock(e, devs, d), RingAtHome(e, devs, d)],
    )


class DeviceLock(KidTrackerEntity, SwitchEntity):
    """On = the whole phone is covered by the parent lock screen until turned off."""

    _attr_name = "Phone lock"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_device_lock"

    @property
    def icon(self):
        return "mdi:cellphone-lock" if self.is_on else "mdi:cellphone"

    @property
    def is_on(self) -> bool:
        for c in self._data.get("pending", []):
            if c["cmd"] in ("lock", "unlock"):
                return c["cmd"] == "lock"
        return bool(self._data.get("locked", False))

    @property
    def extra_state_attributes(self):
        return {
            "can_full_lock": bool(self._data.get("overlay_ok")) and bool(self._data.get("lock_ok")),
            "waiting_for_phone": any(c["cmd"] in ("lock", "unlock") for c in self._data.get("pending", [])),
        }

    async def async_turn_on(self, **kwargs) -> None:
        async_queue_command(self.hass, self._entry_id, self._dev_id, {"cmd": "lock"})

    async def async_turn_off(self, **kwargs) -> None:
        async_queue_command(self.hass, self._entry_id, self._dev_id, {"cmd": "unlock"})


class RingAtHome(KidTrackerEntity, SwitchEntity):
    _attr_name = "Ring when home"
    _attr_icon = "mdi:home-sound-in"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_ring_at_home"

    @property
    def is_on(self) -> bool:
        return self._data.get("ring_at_home", True)

    async def _set(self, on: bool) -> None:
        self._devices[self._dev_id]["ring_at_home"] = on
        runtime = self.hass.data[DOMAIN][self._entry_id]
        runtime["store"].async_delay_save(lambda: runtime["devices"], 2)
        self.async_write_ha_state()

    async def async_turn_on(self, **kwargs) -> None:
        await self._set(True)

    async def async_turn_off(self, **kwargs) -> None:
        await self._set(False)

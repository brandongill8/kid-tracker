"""Phone alerts: wrong PIN, power off / restart, airplane mode, calls from the lock screen."""

from __future__ import annotations

from homeassistant.components.event import EventEntity
from homeassistant.core import callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect

from .const import EVENT_TYPES, SIGNAL_EVENT
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(hass, entry, async_add_entities, lambda e, devs, d: [PhoneAlert(e, devs, d)])


class PhoneAlert(KidTrackerEntity, EventEntity):
    _attr_name = "Phone alert"
    _attr_icon = "mdi:cellphone-message"
    _attr_event_types = EVENT_TYPES

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_alert"

    async def async_added_to_hass(self) -> None:
        # Not super(): this entity only changes when an alert arrives.
        self.async_on_remove(
            async_dispatcher_connect(
                self.hass, SIGNAL_EVENT.format(self._entry_id, self._dev_id), self._alert
            )
        )

    @callback
    def _alert(self, event_type: str, detail: str) -> None:
        self._trigger_event(event_type, {"detail": detail})
        self.async_write_ha_state()

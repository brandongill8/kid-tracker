"""Shared base for Kid Tracker entities."""

from __future__ import annotations

from homeassistant.core import callback
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity import Entity

from .const import DOMAIN, SIGNAL_UPDATE


class KidTrackerEntity(Entity):
    """Base entity bound to one phone."""

    _attr_has_entity_name = True
    _attr_should_poll = False

    def __init__(self, entry_id: str, devices: dict, dev_id: str) -> None:
        self._entry_id = entry_id
        self._devices = devices
        self._dev_id = dev_id
        name = devices[dev_id].get("name", dev_id)
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, dev_id)},
            name=name,
            manufacturer="Kid Tracker",
            model="Android phone",
        )

    @property
    def _data(self) -> dict:
        return self._devices.get(self._dev_id, {})

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(
            async_dispatcher_connect(
                self.hass, SIGNAL_UPDATE.format(self._entry_id, self._dev_id), self._update
            )
        )

    @callback
    def _update(self) -> None:
        self.async_write_ha_state()


def setup_platform_listener(hass, entry, async_add_entities, factory):
    """factory(entry_id, devices, dev_id) -> list of entities.

    Add entities for known phones now, and for new phones when they first report."""
    from .const import SIGNAL_NEW_DEVICE

    runtime = hass.data[DOMAIN][entry.entry_id]
    devices = runtime["devices"]
    async_add_entities([e for d in list(devices) for e in factory(entry.entry_id, devices, d)])

    @callback
    def _new(dev_id: str) -> None:
        async_add_entities(factory(entry.entry_id, devices, dev_id))

    entry.async_on_unload(
        async_dispatcher_connect(hass, SIGNAL_NEW_DEVICE.format(entry.entry_id), _new)
    )

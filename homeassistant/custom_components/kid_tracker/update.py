"""App update for each child's phone: install a new Kid Tracker version remotely."""

from __future__ import annotations

from homeassistant.components.update import UpdateEntity, UpdateEntityFeature
from homeassistant.core import callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.dispatcher import async_dispatcher_connect

from . import async_queue_command, build_update_command
from .const import DOMAIN, SIGNAL_LATEST
from .entity import KidTrackerEntity, setup_platform_listener


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_listener(hass, entry, async_add_entities, lambda e, devs, d: [AppUpdate(e, devs, d)])


class AppUpdate(KidTrackerEntity, UpdateEntity):
    _attr_name = "Kid Tracker app"
    _attr_supported_features = UpdateEntityFeature.INSTALL
    _attr_title = "Kid Tracker"

    def __init__(self, entry_id, devices, dev_id):
        super().__init__(entry_id, devices, dev_id)
        self._attr_unique_id = f"{dev_id}_app_update"

    @property
    def _latest(self) -> dict:
        return self.hass.data[DOMAIN][self._entry_id].get("latest", {})

    @property
    def installed_version(self):
        return self._data.get("app_version_name")

    @property
    def latest_version(self):
        latest = self._latest
        installed = self.installed_version
        if not latest or installed is None:
            return installed
        if int(latest["version"]) > int(self._data.get("app_version", 0) or 0):
            return latest.get("version_name", str(latest["version"]))
        return installed

    @property
    def in_progress(self) -> bool:
        return any(c["cmd"] == "update" for c in self._data.get("pending", []))

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(
            async_dispatcher_connect(self.hass, SIGNAL_LATEST.format(self._entry_id), self._update)
        )

    async def async_install(self, version, backup, **kwargs) -> None:
        cmd = build_update_command(self.hass, self._latest)
        if cmd is None:
            raise HomeAssistantError("No Kid Tracker update has been published to Home Assistant")
        if not self._data.get("install_ok"):
            raise HomeAssistantError(
                "This phone hasn't allowed app updates yet (Kid Tracker > Set up remote control)"
            )
        async_queue_command(self.hass, self._entry_id, self._dev_id, cmd)

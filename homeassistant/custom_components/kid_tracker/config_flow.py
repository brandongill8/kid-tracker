"""Config flow for Kid Tracker."""

from __future__ import annotations

from homeassistant.components import webhook
from homeassistant.config_entries import ConfigFlow

from .const import CONF_WEBHOOK_ID, DOMAIN


class KidTrackerConfigFlow(ConfigFlow, domain=DOMAIN):
    """One click setup: generate a secret webhook ID."""

    VERSION = 1

    async def async_step_user(self, user_input=None):
        if self._async_current_entries():
            return self.async_abort(reason="single_instance_allowed")
        if user_input is None:
            return self.async_show_form(step_id="user")
        return self.async_create_entry(
            title="Kid Tracker", data={CONF_WEBHOOK_ID: webhook.async_generate_id()}
        )

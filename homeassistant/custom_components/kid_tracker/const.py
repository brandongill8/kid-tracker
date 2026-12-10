"""Constants for Kid Tracker."""

DOMAIN = "kid_tracker"
CONF_WEBHOOK_ID = "webhook_id"
CONF_CLOUDHOOK_URL = "cloudhook_url"

STORAGE_VERSION = 1
STORAGE_KEY = "kid_tracker.devices"

SIGNAL_NEW_DEVICE = "kid_tracker_new_device_{}"
SIGNAL_UPDATE = "kid_tracker_update_{}_{}"

PLATFORMS = ["device_tracker", "sensor", "select", "number", "switch", "update", "event"]

RINGER_MODES = ["normal", "vibrate", "silent"]

SIGNAL_LATEST = "kid_tracker_latest_{}"
LATEST_FILE = "www/kid_tracker/sender.json"
SIGNAL_EVENT = "kid_tracker_event_{}_{}"
EVENT_TYPES = [
    "wrong_pin",
    "pin_unlock",
    "phone_shutdown",
    "phone_restarted",
    "airplane_on",
    "airplane_off",
    "called_parent",
    "emergency_pressed",
]

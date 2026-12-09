"""Constants for Kid Tracker."""

DOMAIN = "kid_tracker"
CONF_WEBHOOK_ID = "webhook_id"
CONF_CLOUDHOOK_URL = "cloudhook_url"

STORAGE_VERSION = 1
STORAGE_KEY = "kid_tracker.devices"

SIGNAL_NEW_DEVICE = "kid_tracker_new_device_{}"
SIGNAL_UPDATE = "kid_tracker_update_{}_{}"

PLATFORMS = ["device_tracker", "sensor", "select", "number", "switch", "update"]

RINGER_MODES = ["normal", "vibrate", "silent"]

SIGNAL_LATEST = "kid_tracker_latest_{}"
LATEST_FILE = "www/kid_tracker/sender.json"

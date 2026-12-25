#!/usr/bin/env python3
"""Small repository-level validation that does not need the Android SDK."""
from __future__ import annotations

import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "kiosk-satellite-plugin.json"
SOURCE = ROOT / "src/me/jxl/kiosk/plugins/clockweather/ClockWeatherPlugin.java"


def fail(message: str) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)


def main() -> None:
    try:
        manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        fail(f"Could not read manifest: {exc}")

    required = {
        "schemaVersion", "apiVersion", "id", "name", "version", "minAndroidSdk",
        "minAppVersion", "entryClass", "description", "author", "license", "capabilities",
    }
    missing = required.difference(manifest)
    if missing:
        fail(f"Manifest is missing fields: {', '.join(sorted(missing))}")
    if manifest["schemaVersion"] != 1 or manifest["apiVersion"] != 1:
        fail("Unsupported manifest schema/API version")
    if manifest["id"] != "clock-weather-overlay":
        fail("The stable plugin id must remain clock-weather-overlay")
    if not {"overlay", "host.read"}.issubset(set(manifest["capabilities"])):
        fail("Manifest must request overlay and host.read capabilities")
    if manifest["entryClass"] != "me.jxl.kiosk.plugins.clockweather.ClockWeatherPlugin":
        fail("entryClass does not match the Java source package/class")

    if not SOURCE.is_file():
        fail(f"Java source not found: {SOURCE.relative_to(ROOT)}")
    source = SOURCE.read_text(encoding="utf-8")
    for token in (
        "implements KioskPlugin", "isScreensaverActive", "getHaEntityState",
        "host.subscribe(\"ha.entity.\" + weatherEntity)", "touchable(false)",
        "OverlaySpec.BOTTOM_LEFT", "onTop(true)",
        "nowPlaying = Boolean.TRUE.equals(appearance.get(\"nowPlaying\"))", "&& !nowPlaying",
    ):
        if token not in source:
            fail(f"Expected implementation marker missing: {token}")
    if re.search(r"(long_lived_access_token|Bearer\s+[A-Za-z0-9_-]+)", source, re.I):
        fail("Unexpected credential-like text found in Java source")

    print("Project metadata and implementation markers look good.")


if __name__ == "__main__":
    main()

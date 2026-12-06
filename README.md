# Clock & Weather Overlay for Kiosk Satellite

A Google Home-inspired clock and live Home Assistant weather card, drawn as a transparent native overlay over Kiosk Satellite's existing photo screensavers.

Designed to work alongside Shared Album Screensaver and Screensaver Agenda. It does not replace either plugin.

## Features

- Combined horizontal clock and weather card in the bottom-left corner.
- Local tablet time, using Android's 12/24-hour preference.
- Optional local date.
- Current temperature and weather condition from a selectable Home Assistant `weather.*` entity.
- Locally drawn monochrome weather symbols; no remote image or icon requests.
- Semi-transparent dark rounded card, subtle border and white typography.
- Adjustable clock size, background opacity and edge spacing.
- Visual-only overlay: touches pass through to the slideshow below.
- Uses Kiosk Satellite's existing Home Assistant connection. No URL, access token or password is stored by the plugin.

## Requirements

- Kiosk Satellite 2026.12.2 or newer.
- Android 7.0 or newer (API 24).
- Home Assistant configured in Kiosk Satellite.
- A Home Assistant weather entity, for example `weather.home`.

## Install from Kiosk Satellite

1. Open **Settings → Plugin Manager**.
2. Make sure **Enable Plugins** is on.
3. Choose **Add plugin** and enter this repository URL:
   `https://github.com/Dosidozi/clock-weather-overlay`
4. Choose **Preview**, review the manifest and README, then choose **Trust and install**.
5. Enable **Clock & Weather Overlay** in its plugin row.
6. Open the plugin's settings and select your Home Assistant weather entity.

The repository must have a published stable GitHub release before Kiosk Satellite can install it. Releases are built by the included GitHub Actions workflow.

## Settings

- **Weather entity** — select the Home Assistant weather entity.
- **Show date** — show or hide the date under the clock.
- **Clock text size** — adjust the time text.
- **Background opacity** — adjust the translucent dark card.
- **Edge spacing** — adjust the distance from the screen edges.

The clock follows the tablet's Android time format and time zone.

## Development

The full project source is currently included in [clock-weather-overlay-source-v1.0.0.zip](clock-weather-overlay-source-v1.0.0.zip). Extract it to work with the Java source and project files.

For a local build, install Python 3, JDK 17 or newer, and an Android SDK with platform 35 and build-tools 35.0.0. Then:

```bash
git clone --depth 1 https://github.com/jxlarrea/kiosk-satellite-plugins.git .ks-sdk-template
python3 .ks-sdk-template/tools/test.py
python3 .ks-sdk-template/tools/build.py ./clock-weather-overlay --android-platform 35 --version 1.0.0
```

The installable ZIP is written to `clock-weather-overlay/dist/`.

## Privacy

The plugin reads only the selected weather entity state and the attributes needed for temperature and condition. It does not retain or log the full attributes map, and does not receive or store Home Assistant credentials.

## Licence

MIT. See [LICENSE](LICENSE).

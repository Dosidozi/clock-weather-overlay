# Clock & Weather Overlay for Kiosk Satellite

A compact, Google Home-inspired clock and live Home Assistant weather card, drawn as a transparent native overlay over Kiosk Satellite's existing screensavers. It automatically hides while the Black screensaver is active and whenever the Now Playing player is on screen.

Designed to work alongside Shared Album Screensaver, Screensaver Agenda and other screensaver providers. It does not replace or control those plugins.

## Features

- Compact, content-sized horizontal card in the bottom-left corner.
- Local tablet time, using Android's 12/24-hour preference and device locale.
- Optional date beneath the clock.
- Current temperature and weather condition from a selectable Home Assistant `weather.*` entity.
- Locally drawn monochrome weather symbols; no remote image or icon requests.
- Independent appearance controls for the card, clock, date, weather, separator and layout.
- Kiosk Satellite Rubik typeface available as the default, plus built-in Android font families.
- Visual-only overlay: touches pass through to the screensaver below.
- Automatically hides during the Black screensaver and whenever Now Playing is on screen, then returns when the player closes and another screensaver view is visible.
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

The repository must have a published stable GitHub release. The included GitHub Actions workflow tests and builds the installable package and attaches the generated ZIP, manifest and checksum to a release.

## Appearance settings

All appearance settings are independent. Changing one does not automatically alter another.

### Card

- Background colour and opacity.
- Corner radius.
- Optional border, with independent colour, opacity and thickness.

### Clock and date

- Clock size, colour and font weight.
- Show or hide the date.
- Date size, colour and font weight.
- Font family: Kiosk Satellite (Rubik), Sans-serif, Sans-serif Condensed, Serif or Monospace.

### Weather

- Weather icon size and colour.
- Temperature size, colour and font weight.
- Condition description size, colour and font weight.

### Separator

- Subtle line, rounded accent bar or no separator.
- Colour, opacity, thickness and height.

### Layout

- Screen-edge spacing.
- Horizontal and vertical card padding.
- Spacing between the clock and weather.
- Spacing between the weather icon and its text.

The card remains content-sized: it does not stretch to a fixed width when the text is shorter. The clock and weather remain side-by-side.

## Development

The plugin source is maintained directly in this repository:

- `src/me/jxl/kiosk/plugins/clockweather/ClockWeatherPlugin.java`
- `kiosk-satellite-plugin.json`
- `.github/workflows/build.yml`

For local development, install Python 3, JDK 17 or newer, and an Android SDK with platform 35 and build-tools 35.0.0. Check out the official Kiosk Satellite plugin SDK alongside this repository, then run:

```bash
python3 .ks-sdk-template/tools/test.py
python3 .ks-sdk-template/tools/build.py . --android-platform 35 --version 1.1.0
```

The installable ZIP and checksum are written to `dist/`.

The GitHub Actions workflow runs the SDK tests and Android build on pushes and when a release is published. A release tag such as `v1.1.0` determines the package version.

## Privacy

The plugin reads only the selected weather entity state and the attributes needed for temperature and condition. It does not retain or log the full attributes map, and does not receive or store Home Assistant credentials.

## Licence

MIT. See [LICENSE](LICENSE).

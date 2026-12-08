# Screensaver Agenda: hide on Black screensaver

This is a one-line compatibility patch for the upstream [Screensaver Agenda](https://github.com/jtscott/ks-screensaver-agenda) plugin.

## Behaviour

The Agenda plugin already subscribes to Kiosk Satellite's `screensaver.appearance` event. This patch adds the Black screensaver view to its existing `cleared` condition, causing the card to hide when the view is `black` and return when a photo or another screensaver view becomes active.

## Recommended installation approach

Keep the upstream plugin installed as a fallback, and give the fork a distinct plugin ID so Kiosk Satellite can install both copies side by side.

1. Fork `jtscott/ks-screensaver-agenda` to your GitHub account.
2. Apply `AgendaPlugin.java.patch` from this folder to `src/agenda/ks/AgendaPlugin.java` (or make the one-line change directly).
3. In the fork's `kiosk-satellite-plugin.json`, change the plugin ID from `screensaver-agenda` to a unique ID such as `screensaver-agenda-friz`. Change the displayed name to something recognisable, such as `Screensaver Agenda (Black-aware)`, and increment its version (for example, `2.7.5`).
4. Publish a stable GitHub release from the fork using its existing Actions workflow. Kiosk Satellite can then install it from the fork's repository URL.
5. Install and configure the patched copy. Once it is working, disable the original Screensaver Agenda plugin.

Using a distinct ID avoids Kiosk Satellite's same-ID repository replacement restriction. It also means the original plugin and its saved settings remain installed as a rollback. The fork is treated as a separate plugin, so configure its calendars and appearance settings separately; the original configuration remains untouched.

This is a small compatibility fork of the existing plugin, not a replacement implementation. Retain the upstream author's licence and attribution when distributing it.

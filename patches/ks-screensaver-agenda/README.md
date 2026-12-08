# Screensaver Agenda: hide on Black screensaver

This is a one-line compatibility patch for the upstream [Screensaver Agenda](https://github.com/jtscott/ks-screensaver-agenda) plugin.

## Behaviour

The Agenda plugin already subscribes to Kiosk Satellite's `screensaver.appearance` event. This patch adds the Black screensaver view to its existing `cleared` condition, causing the card to hide when the view is `black` and return when a photo or another screensaver view becomes active.

## Apply to a fork

1. Fork `jtscott/ks-screensaver-agenda` to your GitHub account.
2. From the root of your fork, apply `AgendaPlugin.java.patch` with `git apply AgendaPlugin.java.patch` (or make the one-line change shown in the patch directly).
3. Keep the upstream plugin ID `screensaver-agenda` and increase its manifest version for your private release.
4. Publish the fork's own stable GitHub release using its existing Actions workflow. Install it from that fork in Kiosk Satellite after uninstalling the repository-installed upstream copy.

Kiosk Satellite does not let a different repository replace an installed plugin with the same ID. Uninstalling the upstream copy removes its saved settings, so record those settings first and recreate them after installing the fork.

This is a patch to the existing plugin, not a replacement implementation. Keep the upstream author's licence and attribution when distributing a fork.

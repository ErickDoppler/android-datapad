Second preview. Everything since v0.1.0: a radio, an ADS-B map, a media and
file toolkit, a code editor with a BASIC runner, security, instruments, and
ready-made desktops. Still early work; see [docs/VISION.md](https://github.com/ErickDoppler/android-datapad/blob/v0.2.0/docs/VISION.md).

## New in this release

**Ready-made desktops.** In any area's menu, **DESKTOPS** replaces the desktop
(after a confirmation; **SAVE ALL** first keeps yours) with one of fourteen
layouts: dictaphone, player, radio, coding, hacker tools, analysis, gyro,
hiking, aviation, tech radio, marine, levels, camera, GPS map. **BLANK LAYOUTS...** adds five
empty ones: three columns, one whole area, two rows, a 3 by 2 grid and a 4 by 2
grid. Each is drawn from screen fractions, so it fits both orientations.

**Radio** (an RTL-SDR over an rtl_tcp server, or the built-in simulation):
- **RADIO PANEL**: after an aircraft COM set. A lit LCD with ACT and SBY
  frequencies, an underlined digit, round keys for digit and value, a swap key,
  volume and squelch keys, an RX signal bar; mode, channel width, presets and
  gain in the menu.
- SDR RADIO, SDR FFT, SDR WATERFALL, SDR FREQUENCY and SDR SETTINGS areas,
  with demodulators for WFM, NFM, AM, USB and LSB.

**ADS-B MAP**: aircraft on an OpenStreetMap map, from a simulation, an rtl_tcp
dongle decoded here, or dump1090's feeds. **GPS MAP** is the same map with this
device on it.

**Generators**: **TONE GENERATOR** (20 Hz to 20 kHz, four wave shapes) and
**FREQUENCY GENERATOR** (log or linear sweeps), each an icon that opens a panel.
They start at 25% and play on the alarm stream.

**Instruments**: HORIZON, SPEEDOMETER, ALTIMETER, VERTICAL SPEED, DRIFT, HEEL
AND TRIM, TURN RATE, TRIP and DISTANCE (a range finder on the depth camera).
Text now scales to the area and always fits; needles are a shade apart from
text and borders. **ROTATE 90** turns any area.

**Tools and apps**: media player with playlists, tracker modules and video;
dictaphone; a two-pane **FILE BROWSER** with network shares, viewer and editor;
a **CODE EDITOR** with six dialects and a sandboxed **BASIC RUNNER** (with
Zork I); **SSH**, **CAMERA**, **DRAWING** and **SMS**; **ADD COOLNESS**.

**Level and compass**: **LEVEL** has four views, one per area: a ROUND bubble
vial and HORIZONTAL, VERTICAL and 45 DEGREES tube vials with a fine scale that
narrows to ±1° as you near level. **COMPASS** has three views: the card, a solid
3D **GLOBE** lettered with the 16 points, and a see-through **HUD** sphere with a
level horizon disc and a red and white needle. The LEVELS desktop uses them all.

**Help**: a HELP panel in the menu, and a HELP button on a blank desktop, with
what the app is, the controls, tools and desktops, and a STYLE AND SECURITY
section.

**Units**: one speed unit (KT, KM/H, MPH, M/S) and one distance unit (KM/M, NM/FT, MI/FT, heights included) for every tool, changed from the menu of any tool that shows them.

**Security**: PIN or password lock, shadow mode, and ZZZ (erases a chosen
folder on a keyboard sequence).

## Installing

Download `Datapad-v0.2.0.apk` and sideload it. Android 9 or newer, about 16 MB.
This is a debug-signed build, so Android will warn about an unknown source.

## Known limits

- Tried on a Samsung Galaxy Note 3 (Android 11) and an Android emulator only.
  The desktops were checked on the emulator.
- The radio and ADS-B were exercised with the simulation. The ADS-B decoder is
  tested on synthetic signals and published example frames, **not yet on a real
  antenna**, and no real rtl_tcp server has been connected. rtl_tcp serves one
  client, so the radio and ADS-B cannot share one dongle.
- Nobody has listened to the generators: the emulator's audio was off.
- The frequency steps down to 1 kHz; there is no 100 Hz digit.
- The 25%-of-height radio area on the Tech Radio desktop is small, so it shows
  five keys and moves volume, squelch and swap to its menu.
- A map needs network access for tiles; it says MAP OFFLINE when it has none.

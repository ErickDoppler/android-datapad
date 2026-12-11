Third preview. A launchpad of square icons, a flashlight, a USB OTG tool, an
edge swipe to switch desktops, more camera sources, and a lot less battery
spent on redrawing. Still early work; see [docs/VISION.md](https://github.com/ErickDoppler/android-datapad/blob/v0.3.0/docs/VISION.md).

## New in this release

**Launchpad desktop.** The first desktop: every tool as a square icon, grouped by
use (workspace; SSH, serial, SMS, keypad and drawing; sound and radio; the world
around you; media), and down the right edge the few that stay live: battery,
clock, level, compass and Zooda. Nothing here listens to a sensor but those. A
**?** icon opens the help.

**Switch desktops from the edge.** Start at the left edge and swipe across the
whole screen: the list of desktops opens, then the usual confirmation.

**Flashlight.** The phone's LED as an icon. A tap lights it or darkens it even
as an icon; two taps start SOS. The menu sets the mode (plain, irritating blink,
strobe with its own pulse and pause, SOS, camera buster, 50 Hz, 60 Hz). The LED
is switched through the camera service, which is slow on some phones (about 3
switches a second on the Note 3), so the fast modes run as fast as the LED goes
and the area shows the rate it reached. Flashing light can trigger seizures.

**USB OTG.** Flash drives and SD cards with the space left (tap one to open it in
the file browser) and other USB devices; a drive being mounted shows the tool
over the desktop. A raw USB camera shows as NO DRIVER.

**Camera sources.** The camera uses only the device's front and back cameras
until you ask. In the camera list, **SCAN CAMERAS** finds extra modules (USB and
depth cameras the system offers) and **CONNECT TO CAMERA** takes the address,
user and password of a Hikvision network camera, in a form kept above the
keyboard. A depth camera shows distance as colour.

**Smaller things.** Level and compass draw their picture in a small area; text
that did not fit now shrinks to fit (sensors, battery, compass, ADS-B header);
the spectrum's dB labels thin out when crowded; panels put the tools behind them
to sleep; the screensaver waits for busy tools.

**Energy.** Redraws are capped (10 fps on the desktop, 30 in a panel), sensors
report at 20 Hz on screen, the spectrum's FFT is half the size, and the paths it
draws are cheaper. On the Note 3 the heavy desktops went from roughly 2000 to
3800 core-ticks per 30 s down to 900 to 2400.

## Install

Download **Datapad-v0.3.0.apk** and install it (Android 9 or newer). Not tested
on a real antenna, a real USB camera or a thermal camera.

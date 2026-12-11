# Android Datapad

A full-screen cyberpunk desktop for any Android 9+ phone or tablet: split the
black screen into up to 32 free-form areas, drop a tool into each — gauges,
spectrum analyzers, a media player, a BASIC interpreter — and wire them together.

Early work in progress. See [docs/VISION.md](docs/VISION.md) for the plan.

## Screenshots

Taken on a Samsung Galaxy Note 3 (Android 11):

| | |
|---|---|
| ![Launchpad](docs/screenshots/launchpad.jpg) | ![Desktops list](docs/screenshots/desktops-list.jpg) |
| **Launchpad**: square icons by use; battery, clock, level, compass and Zooda live on the right | **Swipe from the left edge**: the list of desktops |
| ![Help](docs/screenshots/help.jpg) | ![USB OTG](docs/screenshots/otg.jpg) |
| **Help**: the guide, opened from the ? icon | **USB OTG**: the drive plugged into the tablet, tap to open it |
| ![Time tools](docs/screenshots/timetools.jpg) | ![Save / load desktop](docs/screenshots/saves-panel.jpg) |
| **Time tools**: the TIME TOOLS desktop, a world clock, a stopwatch with laps and a timer, each with its own neon look | **Save / Load Desktop**: named copies of the desktop; load, add to the menu, rename, delete, restore |
| ![Video panel](docs/screenshots/video-panel.jpg) | |
| **Video panel**: full screen, the controls fade after three seconds and come back on a tap (a test pattern here) | |

Older ready-made desktops from **DESKTOPS** in any area's menu, drawn on an Android
emulator. The radio, the ADS-B aircraft and their **SIMULATED** captions are the
built-in simulation (there is no antenna on an emulator), and gauges that need
motion read zero because the emulator is not moving.

| | |
|---|---|
| ![Tech Radio](docs/screenshots/techradio.jpg) | ![Radio](docs/screenshots/radio.jpg) |
| **Tech Radio**: COM radio, horizon, compass, vertical speed, ADS-B map | **Radio**: the radio panel with ACT and SBY, FFT, waterfall |
| ![Analysis](docs/screenshots/analysis.jpg) | ![Aviation](docs/screenshots/aviation.jpg) |
| **Analysis**: sound, radio waterfall and frequency, telemetry | **Aviation**: tiled flight instruments |
| ![Gyro](docs/screenshots/gyro.jpg) | ![Hiking](docs/screenshots/hiking.jpg) |
| **Gyro**: horizon, turn rate, gyroscope graphs | **Hiking**: map, compass, Zooda, weather, forecast |
| ![GPS map](docs/screenshots/gpsmap.jpg) | ![Hacker tools](docs/screenshots/hacker.jpg) |
| **GPS map**: this device on the map, forecast, battery | **Hacker tools**: files, SSH, Zooda, tone and sweep icons |
| ![Tone generator](docs/screenshots/hacker-tone-panel.jpg) | |
| **Tone generator**: the panel a tap on its icon opens | |

## Build

```
./download-tools.sh     # once: finds or downloads JDK 17 + Android SDK 35
./build.sh              # -> out/datapad-debug.apk
./deploy.sh             # build, install and launch on the attached device
```

On Windows without a POSIX shell: `download-tools.cmd`, then `build.cmd`.

## Libraries

- [androidx.core](https://developer.android.com/jetpack/androidx) (Apache-2.0)
- [smbj](https://github.com/hierynomus/smbj) (Apache-2.0), for Windows and Samba
  shares, with what it brings: SLF4J (MIT), Bouncy Castle (MIT-style),
  mbassador (MIT) and asn-one (Apache-2.0). It adds about 12 MB to the APK.

## Contributing

Anyone may clone, fork and download under the [MIT licence](LICENSE). Pull
requests are welcome; merging into `main` needs the owner's approval.

## Status

Phase 1, all eight steps: the shell, the desktop, the tool runtime, the gauges,
the microphone analysers, media playback and ADD COOLNESS; ahead of the plan,
Zooda, the file browser, the code editor, the BASIC runner and the lock.

- **Time tools** — a world clock (digital times for any zones you add, from a letter strip and list), a stopwatch with laps and a countdown timer that beeps and vibrates; each is an area and an icon, and the TIME TOOLS desktop shows them in neon.
- **Per-area looks** — ADD COOLNESS from an area's menu changes that area alone: colours, backdrop, frame style and scan lines.
- **Flashlight** — the LED as a torch, an icon on the Launchpad. A tap lights or darkens it, two taps are SOS. The
  menu sets the mode: plain, an irritating blink, strobe (pulse 0.1 s and pause 2 s to begin with, both
  adjustable), SOS, a camera buster that slides its pulse rate across the range of camera shutters, 50 Hz and 60 Hz.
  The phone's LED is switched through the camera service, which is slow on some phones (about 3 switches a second on
  the Note 3), so the fast modes run as fast as the LED goes and the area shows the rate it reached. Flashing light can
  trigger seizures.
- **USB OTG** — the drives and devices plugged into the USB port: flash drives and SD cards with the space left (tap
  one to open it in the file browser) and other devices. A camera the system offers opens in the camera tool after
  SCAN CAMERAS; a raw USB camera shows as NO DRIVER.

- A **launch screen** lists every gesture and button; tap anywhere to start.
  **SHOW AT LAUNCH** turns it off, **HELP** in the menu brings it back.
- **Hold 2 s** anywhere, then **swipe out of the ring** to open the menu (lift
  inside the ring to cancel).
- **Draw Split** carves a new area of any shape out of the one you held: tap or
  drag over cells (crossing a drawn cell clears it), pinch to change the brush,
  hold 2 s to apply, Back to cancel. Up to 50 areas.
- The red **✕** beside the menu deletes the area (tap twice).
- **Double Volume Up** rotates the screen a quarter turn; landscape by default.
- The layout is saved after every change; **Save / Load Desktop** keeps named copies (Launchpad-11-12-26) you can load, add to the desktops menu, rename or delete.
- A foreground service keeps the datapad running until you choose **Quit** in
  its notification.
- **Select Tool** puts a tool in an area:
  - **CLOCK** — five faces, chosen with **FACE**: DIGITAL (as large as the
    area allows, with the date), ANALOG, BINARY (a column of bits per digit),
    WORDS ("IT IS TWENTY FIVE PAST TEN") and UTC (local and UTC, day of year,
    ISO week, zone). **12H / 24H** and **SECONDS** in the menu.
  - **BATTERY** — level, charging, temperature, voltage.
  - **BAROMETER** — hPa, the three-hour trend (rising / steady / falling),
    altitude in the standard atmosphere.
  - **HUMIDITY** — relative humidity, and with a thermometer the temperature
    and dew point.
  - **LIGHT** — illuminance in lux, what it means (dark ... direct sun) and
    the exposure value at ISO 100; the graph is logarithmic.
  - **FORECAST** — a forecast for the next half day from the barometer alone
    (the Zambretti rules: sea-level pressure and its three-hour trend). Waits
    30 minutes for a trend; set **ALTITUDE** for anywhere above sea level.
  - **WEATHER** — weather from the Internet, separate from FORECAST: now
    (temperature, feels-like, humidity, pressure, wind and gusts) and the next
    days. **WEATHER SETTINGS** chooses the source — **OPEN-METEO** (default),
    **MET NORWAY** or **WTTR.IN**, all free with no key — the place (typed and
    looked up, or the device's last known location; WTTR.IN can also locate
    by network address), metric or imperial, and how often to refresh. The
    position is sent rounded to two decimals (about 1 km). The last answer is
    kept, so it still shows offline, with its age.
  - **MAGNET** — magnetic field strength in µT and what it means (Earth
    field, iron nearby, magnet nearby).
  - **SYSTEM** — memory in use, CPU clock and load (load where Android still
    lets an app read it), what the datapad itself costs in CPU, uptime.
  - **SENSORS** — every sensor the device declares, with maker, power and
    rate, and live readings from the main one of each type. **SENSORS
    SETTINGS** in its menu: how often to update (0.2 to 5 s), whether to show
    the details line and the alternate sensors, and for each sensor OFF,
    NUMBERS, BARS or GRAPH. A sensor set to OFF is not listened to at all.
    In the panel (opened from an icon) a double tap on a sensor's line steps it NUMBERS, BARS,
    GRAPH and round again; the panel keeps its own choices, apart from the area's.
  - **WI-FI** — the networks around: signal, channel, band, security, and the
    one you are on. Android shows scans only with location allowed and on:
    **ALLOW LOCATION** in its menu. **SORT** by signal, name or channel.
  - **BLUETOOTH** — Bluetooth LE devices advertising nearby: name, maker,
    address, signal, when last heard. Asks for nearby-devices (Android 12+)
    or location permission from its menu; never switches the radio on itself.
  - **GPS** — position, altitude, accuracy, satellites, speed. A fourth view,
    **NMEA**, shows the receiver's raw sentences with GPS week and time of week. Asks for the
    location permission only when you choose ALLOW LOCATION in its menu.
  - **G-FORCE** — accelerometer, peak, a ball that rolls downhill. **SET MOUNT**
    captures how the device sits in a vehicle — lying flat (the top edge is
    forward) or standing upright (the camera is forward) — and from then on
    reads lateral, longitudinal and vertical load with gravity taken out, on a
    g-g plot. Pressing it again clears the mount.
  - **COMPASS** — magnetic heading with a turning card; flat it reads where
    the top of the screen points, upright where the camera looks. Says when
    the sensor wants a figure-8 calibration. **SET MOUNT** fixes the forward
    axis the same way as G-FORCE, so a mounted device reads the vehicle's heading.
  - **LEVEL** — a bubble level lying flat, an inclinometer stood on an edge;
    **ZERO HERE** takes the current position as level.
  - **SPECTRUM** — the microphone from 20 Hz to 22 kHz on a log axis, in dBFS,
    with a peak-hold line and the strongest frequency named; **RANGE** sets
    the bottom of the scale.
  - **WATERFALL** — the same over time, newest on top, loudness as colour;
    **SPEED** chooses about 11 s, 44 s or 3 min of history. Any number of
    spectrum and waterfall areas share one microphone, which is open only
    while one of them runs. Both ask for the microphone only when you choose
    ALLOW MIC in their menu.
  - **SDR RADIO** and its four partners — a receiver (WFM, NFM, AM, USB, LSB)
    whose I/Q comes from an RTL-SDR served by rtl_tcp, on this phone (an app
    such as "RTL-SDR driver" with the dongle on the OTG port) or on the
    network, or from a **simulated** band so it can be tried with no dongle.
    The simulated band is captioned SIMULATED wherever it shows. **SDR RADIO**
    is the on/off switch and the receiver itself; **SDR FFT**, **SDR WATERFALL**,
    **SDR FREQUENCY** (ten digits, SQL, volume) and **SDR SETTINGS** (AMP, PPM
    shift, bandwidth, SQL cutoff, filter) attach to it with no wiring. Their
    menus hold the display options: colours, peaks, fill, average, range,
    speed, zoom. With no other radio area on the desktop, a tap on SDR RADIO
    opens the whole radio in one panel instead. It starts OFF, and no network
    or sound is used until you turn it on.
  - **ZOODA** — a loud tone generator, drawn as an icon. Its menu holds
    **ZOODA SETTINGS** (pattern, volume, time limit, trigger), **CALIBRATION**
    and **FIRE**. Patterns: single, double and triple tone, tone switch,
    Shepard tone, chirp, cricket, frequency sweep and LRAD warble, each with
    its own sliders. **CALIBRATION** sweeps 300 Hz – 4 kHz and listens with
    the microphone for the speaker's loudest frequency; **APPLY** tunes every
    pattern to it. The trigger is MANUAL or **G-HIT** (a shock above a set g
    while the area runs). **Quadruple tap** the area (HALT) to stop it firing;
    STOP in its menu or the time limit does too. It plays on the alarm
    stream, and by default no automatic hold trigger puts it to sleep.
  - **NOTEPAD** — plain text, saved in the datapad's DOCS folder. Tap to
    type with the on-screen keyboard or a USB / Bluetooth one; the tap puts the
    cursor there. Drag scrolls. **CLEAR PAGE** asks twice.
  - **DTMF KEYPAD** — the sixteen phone tones (0-9, *, #, A-D) from the
    speaker, with their frequencies. **DIAL** hands the number to the phone's
    dialer, which asks before calling; **REPLAY** plays it again.
  - **SERIAL** — a terminal on a USB-to-TTL adapter over OTG (CH340, CP210x,
    FTDI, PL2303 or any CDC-ACM device such as an Arduino or ESP32).
    **SERIAL SETTINGS** picks the port and speed (300 – 921600, 8N1), what
    Enter sends (CR, LF, CR+LF), local echo and a hex view. Tap to type; keys
    go out as pressed, Ctrl+letter as control codes. Android asks once per
    adapter before the datapad may use it.
  - **SSH** — a terminal on a Raspberry Pi, a router or any SSH server. Type
    HOST, PORT, USER and the password, **CONNECT**. A real terminal (colours,
    cursor addressing, the alternate screen), so nano, vi, top and htop work;
    the bar under it has ESC, TAB, CTRL (for the next key), ^C and the arrows
    a soft keyboard lacks, and drag scrolls back. The client is the app's own
    (no library) and speaks what routers still speak: ECDH or group 14 key
    exchange, ECDSA or RSA host keys, AES in CTR or CBC, HMAC-SHA2 or SHA1.
    The password is never saved. A new server's host key is remembered
    (SHA-256 fingerprint); a changed one is refused until **FORGET HOST KEY**.
    Password login only for now (also the keyboard-interactive form of it);
    servers that offer only keys, or only an Ed25519 host key, are refused
    with a message saying so. The session ends when the tool stops, so run
    long jobs in tmux or screen.
  - **DRAWING** — a sketch pad: draw with a finger, eight colours, three pen
    sizes, an eraser and undo. The picture keeps itself between runs (a moment
    after each stroke); **SAVE PNG** in the menu writes a copy to the
    `Drawings` folder, and **NEW: BLACK / WHITE PAPER** starts again.
  - **CAMERA** — a viewfinder and a round shutter. BACK or FRONT lens, turned
    upright for the screen as it is held; photos are full-size JPEGs in the
    `Camera` folder. The camera is open only while the tool runs, so it stops
    with the screen. The permission is asked from the menu (**ALLOW CAMERA**).
    **CAMERA SETTINGS** (menu) lists only what the chosen camera really offers:
    4:3 or 16:9, the view size, the photo size, JPEG quality, focus, flash,
    exposure, white balance, zoom, a thirds grid, a 3 or 10 second timer and
    front-camera mirroring. It was tried in a quarter-screen area.
  - **Aviation and marine instruments** — **HORIZON** (classic round or
    modern full-area), **SPEEDOMETER** (GPS: KT, KM/H, MPH, M/S, with top
    speed), **ALTIMETER** (barometer against a QNH you set, or set from GPS
    height; beside the GPS height), **VERTICAL SPEED** (climb and descent from
    the barometer, GPS without one), **DRIFT** (heading against GPS track:
    leeway or crab angle), **HEEL AND TRIM** (with the worst of each),
    **TURN RATE** (gyro about the vertical, with the slip ball; 3 degrees a
    second is a standard turn) and **TRIP** (distance, moving time, average
    and top speed). **SET MOUNT** in each menu captures whether the device is
    lying flat (top edge forward) or upright (camera forward), so heel, trim
    and heading are the vehicle's, not the screen's. A missing sensor is said
    ("NO GYROSCOPE", "NO PERMISSION"), never replaced by a number. The
    horizon reads gravity, so in a turn it leans with the push.
  - **DISTANCE** — the depth (time-of-flight) camera some phones carry beside
    the main lens, which Camera2 hides from ordinary apps: found the way
    android-depth-cam finds it (listed cameras, physical cameras behind a
    logical one, hidden ids). The view is coloured near to far; a crosshair
    reads the distance (median of a small window; tap or drag to move it) in
    metres or feet, with the nearest and farthest in view. On a phone without
    one it says so. Written against the Note 10, not yet run on one.
  - **Needles** — the pointer of every gauge (the instruments above, the
    barometer, compass and clock hands) is drawn in the theme colour pulled
    toward amber, so it reads apart from the dial's text and borders.
  - **RADIO PANEL** — the radio as an aircraft COM set: a lit LCD with two
    frequencies, **ACT** (listened to) and **SBY** (standby, one digit
    underlined), then volume, squelch, mode and width and the **RX** bar
    (signal strength). Round buttons: power (top left); ◄ ► pick the digit of
    the standby frequency and ▲ ▼ change it; the last one swaps ACT and SBY
    (a tap on the ACT frequency does the same, a tap on a standby digit picks
    it, and on the picked digit changes it); under the screen, volume ▲ ▼
    and squelch ▲ ▼ (squelch ▲ turns it on, ▼ past the bottom turns it off).
    The menu changes the mode (NFM, AM, WFM, USB, LSB), the channel width, a
    preset and the gain. The LCD is dark glass while the radio is off. It
    attaches to the one SDR RADIO area, like the other radio areas.
  - **ADS-B MAP** — aircraft on an online map (OpenStreetMap tiles, cached on
    the device, drawn dark or plain). Sources, from the menu: a simulation
    (default, captioned SIMULATED), the dongle's samples from an rtl_tcp server
    at 1090 MHz demodulated and decoded here (preamble search, checksum, even
    and odd position frames, ident, altitude, speed, climb), or dump1090's raw
    or BaseStation feed on another machine. Drag pans, **+** / **-** zoom,
    **@** follows this device, a tap on an aircraft shows its details. rtl_tcp
    serves one client, so the radio and ADS-B cannot share one dongle.
  - **GPS MAP** — the same map without aircraft: this device on the tiles,
    following it by default (drag to stop following, **@** to follow again).
  - **TONE GENERATOR** and **FREQUENCY GENERATOR** — icons that open a panel,
    like the file browser. The tone generator sounds one frequency (20 Hz to
    20 kHz) as a sine, square, triangle or saw wave; the frequency generator
    sweeps between two frequencies, up, down or both ways, on a log or linear
    scale. Both start at a quiet level and play on the alarm stream.
  - **CAMERA LIST** — the camera uses only the device's own front and back
    cameras, and lists nothing else, until you ask. The round button at the left
    opens the list with two buttons: **SCAN CAMERAS** looks for modules attached
    to the phone (USB cameras Android exposes, depth cameras; USB video devices it
    does not expose are listed as NO DRIVER) and **CONNECT TO CAMERA** opens a small
    form (address, user, password) above the keyboard for a Hikvision network camera.
    The password is kept in the keystore, wiped by ZZZ. It polls the camera's snapshot
    (`/ISAPI/Streaming/channels/101/picture`, Digest or Basic sign-in) over plain HTTP on
    a raw socket, so the app needs no cleartext allowance; the channel (a thermal lens
    is usually 2) is under CAMERA SETTINGS > PAGE: NETWORK. PHOTO saves the last
    picture, VIDEO is for the device's own cameras. A depth camera shows distance as
    colour.
  - **SWITCH DESKTOPS FAST** — swipe from the left edge across the whole screen
    (keeping level) and the list of desktops opens; tap one and confirm.
  - **HELP ICON** — a tool that is only a button: tap it and the help opens.
    The launchpad has one.
  - **DESKTOPS** — in any area's menu: fifteen ready-made layouts (launchpad, dictaphone,
    player, radio, coding, hacker tools, analysis, gyro, hiking, aviation,
    tech radio, marine, GPS map, levels, camera) and five blank ones (three columns, one
    whole area, two rows, a 3 by 2 grid, a 4 by 2 grid), each with the battery
    in a 10% strip down the right edge. Asks first, because it replaces the desktop;
    SAVE / LOAD DESKTOP keeps the one you have. The ones with a battery put it small in
    the top right corner.
  - **ROTATE 90** — in every area's menu: the tool is shown turned a quarter,
    clockwise each time, touches included. Saved with the desktop.
  - **SMS** — the phone's text conversations, a thread to read and a line to
    answer on, and **NEW** for a new number. Needs a device with a telephone
    and the SMS permissions (**ALLOW SMS** in the menu). Only the SEND button
    sends, and only what you typed: other areas and BASIC can read what
    arrived (`from`, `text`) but cannot send. Android lets only the default
    messaging app write to the message store, so what the datapad sends is
    kept in its own outbox and shown with the rest.
  - **MEDIA PLAYER** and **PLAYLIST** — music, video and voice notes in two areas. The
    playlist has three tabs, **MY TRACKS**, **MOD ARCHIVE** and **RECORDINGS**.
    MOD ARCHIVE lists the newest tracker modules (MOD, S3M, XM, IT) on
    modarchive.org; tap one and it is saved into the Music folder
    (`Mod Archive/`, so MY TRACKS lists it too) and plays. Nothing is fetched
    until you open that tab; the list is kept for an hour. MY TRACKS shows
    the datapad's own Music folder (`Android/data/com.example.datapad/files/Music`
    over USB) and, once you choose **ALLOW MUSIC LIBRARY** in a media tool's
    menu, the device's music. Tap a track and it plays in the player; tap it
    again to pause. The player has previous, play / pause, next and a bar to
    seek on, with **REPEAT** and **SHUFFLE** in its menu. Music goes on with the
    screen off; unplugging headphones pauses it, and a headset's buttons play,
    pause and skip. Video (MP4, M4V, MKV, WebM) shows in the player's area, in
    the formats Android plays itself. Tracker modules (**MOD, S3M, XM, IT**)
    are played by the datapad's own player; the resonant filters some IT files
    use are not played.

    The dictaphone is built into both: the red dot on the player, or **RECORD**
    on the RECORDINGS tab, records until you press it again (playing also stops
    it). Notes are mono M4A (AAC) files named by date and time in
    `Android/data/com.example.datapad/files/Recordings`, listed newest first.
    Recording goes on when you leave the datapad; stopping, halting or removing
    the area that started it ends it. **EDIT** beside a note renames or deletes
    it.
  - **FILE BROWSER** (shown as **FILES**) — tap the two-pane icon for a
    commander over most of the screen, in the manner of Norton Commander and
    Far, with **VIEW, EDIT, COPY, MOVE, MKDIR, RENAME, DELETE** and **EXIT**
    along the bottom. Each pane shows names and sizes under its path and the **NAME /
    EXT / SIZE** sort buttons; the line below tells the full size and date of
    what you tapped. Long press (or right click) selects several; drag across
    to copy. Every action asks first, a folder that is not empty asks twice,
    and long jobs show a progress bar with **STOP**. **Long press DELETE** for
    a secure delete (contents overwritten first; flash storage may still keep
    old copies). Long press the path to type one, including a Windows or Samba
    share, `\server\share`; it asks for a sign-in when the server wants one
    and remembers it, encrypted, until ZZZ. A server name alone lists its
    shares. Android shows only the datapad's own folder until you
    choose **ALLOW ACCESS TO ALL FILES** under the top of a pane.

    Double tap opens: pictures, video and sound are shown or played (sound
    goes to a **MEDIA PLAYER** area if there is one), `.bas`, `.prg`, `.tap`,
    `.ino`, `.pde` and `.java` files open in the **CODE EDITOR**, and everything else in the
    viewer.

    **VIEW** and **EDIT** also work inside the panel, with **SAVE, HEX / TEXT,
    EDIT / VIEW, FIND, encoding** and **EXIT** along the bottom. Files are not
    loaded whole, so a 120 MB log opens like a short note; drag the bar at the
    side to jump through it. Editing a large text works on one part (64 KB) at
    a time, with **PREVIOUS / NEXT PART**. HEX editing overwrites bytes, or with **INS** puts new ones in;
    **DEL** takes one out. The
    **encoding** button steps through UTF-8, DOS 866, Windows 1251, KOI8-R,
    KOI8-U, ISO 8859-5 and Mac Cyrillic (hold it for the list); it is guessed
    when a file opens, and saving changes only what you changed.

    **FIND** takes wildcards: `*` any text on one line, `?` any one
    character, `\n` a line end, `\t` a tab, `\*` `\?` `\` themselves. In the
    replacement `*` and `?` put back what they caught: `*company?12\n` →
    `*firm?34\n`. **FIND NEXT**, **REPLACE + NEXT** and **REPLACE ALL** (which
    says how many first, up to 300,000 at a time); at the end of the file it
    offers to start from the top. In HEX, **HEX BYTES** searches for
    `0D 0A ??`.
  - **CODE EDITOR** (shown as **CODE**) — tap the icon for a small editor with
    syntax colouring for **C64 BASIC, MS BASIC, TB BASIC** (Turbo Basic), **ZX
    BASIC, ARDUINO C** and **MICRO JAVA**. It only edits: nothing is run,
    compiled or uploaded. Tabs along the top hold several files; **+** opens a
    new space and asks which language. Along the bottom: **SAVE, UNDO, REDO,
    FIND, TAB**, the dialect and **EXIT**. **Hold the text or a tab for one
    second** for the menu: NEW, OPEN, SAVE, SAVE AS, CLOSE, CLEAR, DIALECT,
    FIND, SELECT ALL, COPY, CUT, PASTE. Leaving keeps every tab as you left
    it, unsaved changes included, but **a file is only overwritten by SAVE**
    (tabs with changes are marked `*`), and it asks first if something else
    changed the file meanwhile. BASIC numbers the next line for you while you
    write at the end; C and Java keep the indent. Files are plain text of any
    size, though a very large one takes a while to open (about 10 seconds a
    megabyte on a Note 3). Commodore 64 programs (`.prg`) and ZX Spectrum tapes (`.tap`) open as
    listings and are turned back into their machine's bytes by SAVE; keys a
    keyboard lacks are written `{CLR}` or `{$C1}`. A tape's other blocks are
    kept, and a `.prg` with machine code after the BASIC is not overwritten.
    GW-BASIC's binary save and C64 raw tapes do not open.
  - **BASIC RUNNER** (shown as **RUNNER**) — tap an empty one and pick a
    program in any of the six languages above; the area becomes its screen
    (640 × 480, 256 colours, text and graphics). The menu has **OPEN AND RUN,
    RUN, PAUSE, STOP, EDIT, KEYBOARD, BROWSE DRIVE, DUMP RAM, CLEAR RAM** and
    **FONT** (UTF-8, DOS 866, WIN 1251). Up to 10 programs run at once, each
    sandboxed with 16 MB and its own RAM drive, and they keep running with the
    screen off. Programs can read sensors, make sound and exchange messages with
    other areas. Manuals and examples (demos, games, instruments) are in
    **DATAPAD FILES / Code**; the manuals' source is in
    `app/src/main/assets/runner/Docs`. Among the games is **Zork I** (`ZorkI.java`):
    the original story file, released by Microsoft under the MIT licence at
    `historicalsource/zork1`, with an engine written for this runner.
    The licence text is at the top of the file; it does not cover the Zork name.
- With a real keyboard attached (USB or Bluetooth) the on-screen one stays
  away. When it is up, dialogs and tool settings it covers can be scrolled.
- Gauges have three views — **VIEW: TEXT / GRAPH / ICON** in the menu — and
  the graph a **SPAN** of 15 minutes to 24 hours. A device without the sensor
  shows NO SENSOR; one that has it but never answers shows NO READING.
- **Double tap** an area to recalibrate it (gauges, compass and level: the zero,
  the gyro bias, a captured mount, HELD back to AUTO), **triple tap** to stop or
  start its tool, **quadruple tap** to halt or wake it; the menu has the same as
  STOP/GO and HALT/WAKE.
- **ADD COOLNESS** in the menu: colour tones, text and background colours, CRT
  scan lines, area frames (line, double, glow, dashed, corners, none) and a
  backdrop (grid, hexagons, circuit, stars or a picture of yours). **RESET**
  puts it all back.
- **SETTINGS** in any area's menu sets the desktop's main colour,
  background, frame colour and frame brightness, with quick picks and
  hue / saturation / brightness sliders; every other colour follows from
  these. **DEFAULTS** puts them back. That is its COLOURS tab; the
  **SCREENSAVER** tab picks MATRIX (code rain), BLACK WALL (an endless wall of
  glowing pixels running off to the horizon) or BLACK HOLE (a turning disk,
  its far side bent over the shadow by light traced through curved space),
  after 1 to 30 minutes without a touch or a key, with or without a drifting
  clock. **KEEP SCREEN ON** holds the screen on while the datapad is in front
  (always, or while charging), since the system would otherwise switch it off
  first. **PREVIEW** shows it now. Any touch or key closes it, and does
  nothing else; the tools keep running underneath.
  The **SECURITY** tab sets a **PIN** (4 to 12 digits, on a keypad) or a
  **password** (the keyboard), typed twice. With one set, the datapad locks
  at start, when the screen goes off or you leave it (**LOCK WHEN LEAVING**),
  after 1 to 30 idle minutes if you choose, and with **LOCK NOW** in the menu.
  Five wrong tries in a row make it wait 30 s, doubling up to an hour. The
  secret is kept only as a salted PBKDF2 hash. The tools keep running while
  locked. Changing or removing it asks for the current one first.
  **SHADOW** (here and in the menu) puts the datapad out of sight, as a black
  screen or as a device that fails to boot; tap the corners clockwise from the
  top left to come back, through the lock if one is set. It can also lock, or
  shadow, on its own: laid **face down**, knocked or **dropped**, on a **double
  clap**, or on **leaving or entering a place** taken from the GPS. These are
  watched only while the datapad is on screen.
  **ZZZ** wipes everything the datapad keeps (layout, documents, settings, the
  lock): each file is overwritten, then deleted, and the app starts again as
  new. It is OFF by default. Once on, pick its triggers, which work on the
  desktop and on the lock screen alike: **VOLUME UP+DOWN** 3, 5 or 7 times,
  **2-SECOND PRESSES** 3 or 5 times, or **KEYBOARD**: keys typed in order with
  Ctrl+Alt (or Ctrl+Shift, or Alt+Shift) held on a USB or Bluetooth keyboard —
  ZZZ, ZZZNOW or 3 to 12 letters and digits of your own. Each step shows what
  is left, and more than 3 s between steps
  starts again. A trigger only opens a red screen that asks for a 3-second
  hold; any other touch or key, or 10 s, cancels. **RUN ZZZ NOW** goes straight
  to that screen. Flash storage moves blocks around, so the overwrite is a
  best effort; the triggers need the datapad in front. **ERASE FOLDER** adds
  one folder of your choosing, picked with Android's folder picker: ZZZ erases
  every file inside it too (the empty folder stays). Android does not let the
  top of the storage or Download itself be picked; make a folder. With the
  file browser's access to all files allowed, new programs and voice notes are
  saved in that folder's **DOCS**.
- **Hold when...** picks what puts a tool to sleep on its own: face down and
  still, battery under 25 %, screen off; and whether a power cut stops it.
  Tools run in the service, so they keep going with the desktop closed.

## Units

Speed (KT, KM/H, MPH, M/S) and distance (KM and M, NM and FT, MI and FT) are
one setting each for the whole app, kept apart from the desktop. Change either
from the menu of SPEED, TRIP, ALTITUDE, VERTICAL SPEED, DISTANCE, GPS, FORECAST,
ADS-B MAP or the WIND choice in WEATHER settings, and every tool follows.
Heights, ranges and GPS accuracy use the short unit; trips use the long one;
vertical speed is M/S for metric and FT/MIN otherwise.

**HELD** (AUTO, FLAT, UPRIGHT) is the same kind of global switch for how the
device is held: flat, the top edge is forward; upright, the back is. It is in
the menu of COMPASS and every gauge that uses the mount, and a captured mount
still wins over it. Rate of turn and the compass are damped over a time window
(1 s and 0.5 s), as in the F16 HUD.

A **double tap** on a gauge, the compass or the level resets its calibration and
detects again how the device is held (the zero, the gyro bias, a captured mount,
HELD back to AUTO). On any other tool it does nothing.
TURN RATE also learns the gyro's rest reading by itself whenever the device is still.

**Screensavers** have a look of their own, set per saver in SETTINGS > SCREENSAVER:
COLOUR, SPEED, DENSITY and QUALITY, and how opaque the plate behind the clock is
(CLEAR to SOLID). They are drawn on black in their own colour and never follow the
desktop's colours.
With a PIN or password set, a screensaver that starts by itself locks the desktop
(**LOCK ON START** in the same tab; a PREVIEW does not lock).

## Help

**HELP** in any area's menu opens a full-screen panel with five sections: WHAT IS
THIS? (the app in a few lines), HOW TO CONTROL IT (every gesture and key), WHAT CAN
I DO? (making areas, adding tools, saving, ready-made desktops), TOOLS (every tool;
tap one to see what it is for) and DESKTOPS (every ready-made desktop and what is in
it). A desktop with no tool in any area shows a **HELP** button in its middle. The
launch screen stays, and shows the gestures at a glance.

The GPS MAP desktop follows the layout arranged on the Note 3 (map on four fifths,
then battery, forecast, clock and compass down the right), and maps now zoom from
level 2 to 19 (they stopped at 13 before).

**COMPASS** has two more views (VIEW in its menu): **GLOBE**, a solid 3D sphere lettered with the 16 points
of the compass, and **HUD**, a see-through sphere with a level horizon disc and a red and white needle.
Both turn as the device tilts.
**LEVEL** has four VIEWS, one per area: ROUND bubble, and HORIZONTAL, VERTICAL and 45 DEGREES tube vials with a fine scale.
Two more ready-made desktops use them: **LEVELS** (a level in every direction and the
globe compass) and **CAMERA** (the camera with battery, light meter, level and compass).
HELP has a STYLE AND SECURITY section on ADD COOLNESS, the screensavers, locking,
SHADOW and ZZZ.

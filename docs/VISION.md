# Android Datapad — Vision

Recorded 2026-12-05. This is the idea backlog as the author stated it, kept so we
can implement it one piece at a time. Nothing here is built yet. "Open questions"
and "Feasibility notes" are mine; everything else is the author's design.

## The problem

Android phones and tablets are not suited to being a proper cyberpunk,
programmable datapad.

## The answer

**Android Datapad**: a universal desktop environment for any Android device
(Android 9 / API 28 and up). It provides a toolset, a UI, an interpreted
programming language and interfaces, so a cool datapad can be built out of any
device. Full screen, multi-threaded, energy efficient.

The app runs as a service and resists being closed by Android without the
user's consent.

## The desktop

- By default the screen is blank black. That is the working area.
- **Opening the menu is accident-proof** (decided 2026-12-05, replaces the
  original 5-second press): hold **2 seconds**, then a ring appears around the
  press point; the user must **swipe the finger out of the ring** to open the
  menu. Lifting inside the ring cancels.
- A separate **delete icon** (not in the context menu) removes an area / merges
  it back.
- The context menu:
  - Zoom +
  - Zoom −
  - Draw Split (shown only when a split is possible here)
  - Select tool
  - Add coolness
  - Settings
  - Save All
  - Load All
  - …plus tool-specific items for the tool in that area
    (e.g. "Set Zooda trigger", "Show as icon / text").

### Draw Split

- A grid appears. Squares are 1 character cell by default, so the user literally
  draws a figure on the screen by touching squares.
- Passing over an already-drawn square reverts it.
- A two-finger pinch zooms the **drawing brush** grid in and out. Bigger drawn
  squares swallow the undrawn area beneath them. This zoom only affects drawing;
  the minimum stays 1 character, so the base grid is always shown.
- A **2-second long press** applies the configuration: the area is now two
  working areas (the drawn shape and the rest).
- Repeatable inside any area, splitting in two each time, up to **32 working
  areas**.

### Working areas

- A working area hosts one tool, chosen with Select tool.
- The same tool can be placed as many times as wanted (e.g. 32 battery gauges).
- Each area can be zoomed.
- Areas can send messages to each other.

The result: a user-configurable UI for a multi-process environment.

## Tool power classes

Every tool is one of:

| Class      | Behaviour                                                    | Examples                                   |
|------------|--------------------------------------------------------------|--------------------------------------------|
| Sleepy     | Idle until the user acts or a program runs in it             | Notepad, BASIC editor, BASIC runner        |
| Timer      | Wakes, reads, publishes, sleeps                              | Battery gauge                              |
| Realtime   | Runs continuously; the most power-hungry                     | Media player, SDR, mic spectrum analyzer   |

Realtime tools need a control that halts them into **deep sleep** on command or
on a situational trigger.

## Tool backlog

Base set:

- File browser
- Media player
- Media player playlist
- Terminal / SSH client
- Notepad
- Battery gauge — text / graph / icon
- Pressure meter gauge — text / graph / icon
- GPS NMEA dump
- GPS coordinates
- Dictaphone controls
- Dictaphone playlist
- BASIC interpreter working area (editor)
- BASIC interpreter run output
- Camera
- Drawing tool
- SMS messenger
- Phone keypad / DTMF generator
- Mic spectrum analyzer
- Mic FFT waterfall
- SDR frequency
- SDR settings + volume
- SDR FFT
- SDR waterfall
- Distance camera (existing code: `android-depth-cam`)
- Compass
- Humidity sensor
- Weather
- Weather prediction from the pressure sensor
- Telemetry: CPU / RAM / GPU
- Telemetry: sensors
- G-force display
- Magnetoscope
- Level / angle meter
- Aviation and marine tools as in `android-f16-hud-v7`,
  `android-navy-dashboard-V3`, `android-yacht-compass`
- iPixel display controller (cf. `android-iPixelClock`)
- Bluetooth monitoring terminal
- Wi-Fi monitoring terminal
- **Zooda** — a loud sound generator fired by an event, e.g. a hit that
  overflows the G sensor. For avalanche burial, or as a situational decoy.

Context tools (pop-ups):

- Flash drive / SD card / web camera attached over OTG
- Volume control
- Power control

Screensavers:

- The matrix clock from `MatrixClockApp`, without voice recognition and TTS
- An idea from `Screensaver-TheBlackWall` (desktop)
- An idea from `Screensaver-TheBlackHole` (desktop)

## Security (configured in Settings)

- Password / PIN and auto screen lock.
- **Shadow mode**: hides the desktop, or pretends the device is bricked.
- **ZZZ**: wipes all data and configuration. Available even without entering the
  environment (i.e. from the lock screen / shadow mode).
  - The user configures the trigger:
    - Volume up/down + long screen tap, then confirm
    - Volume up + volume down N times (N configurable), then confirm
    - One very long screen press, or several 2-second presses
    - Any Bluetooth/USB keyboard combination repeated several times, or a key
      sequence such as `CTRL+ALT+Z+Z+Z+N+O+W`
  - When part of the trigger is detected, show what is left to finish it:
    - "ZZZ: two-second press detected. Press for 2 seconds two more times."
    - "3 more times Volume up+down for ZZZ"
    - "Press Ctrl+ALT+Z+N+O+W" → "Press Ctrl+ALT+N+O+W"
  - Deletes and securely wipes the files in the folder chosen for this feature.

## Decisions (2026-12-05)

**Platform**
- A **normal app** (not a home launcher) plus a foreground service whose job is
  to bring it back if Android kills it on its own. User-initiated close is
  respected.
- Same stack as the other panel apps: Kotlin, self-drawn Views, no Compose, no
  AppCompat, `build.sh` / `deploy.sh`, toolchain from `c:\workenv`. minSdk 28.
- Test device: to be chosen by the author.

**Desktop**
- The grid cell ("symbol") follows the **global** font size.
- A split area may be **any shape**: L-shapes, holes, disjoint pieces. Tools draw
  into a non-rectangular mask.
- **Each area has its own zoom**, independent of the others.

**Add coolness** opens a gallery of looks, with a **Reset** button that returns
all of it to defaults:
- CRT scan lines
- Cool frames (area borders)
- Colour tones
- Font and background colours
- Background images

**Messages between areas** are a real data path, e.g.:
- a BASIC program reads a value published by another area;
- tapping a track in a playlist area plays it in a media-player area.
So each tool publishes named values and accepts named commands; areas are
linked to each other (playlist → player).

**BASIC**: both styles, **line-numbered** (`10 PRINT`) and **structured**
(QBasic-like), switchable by context. Exact dialect to be decided later.

**Lock** (datapad's own, separate from Android's) fires on **conditions**, not
only a timer — each configurable:
- GPS position (e.g. leaving / entering a place)
- Screen face down
- A G-level threshold, or a drop to the floor
- A sound trigger, e.g. a double clap

**ZZZ** wipes **one configurable folder** — not encrypted, a plain folder on the
device. It has default subfolders where the datapad saves its data:
`DOCS`, `DOWNLOADS`, `DCIM` (and more as tools need them). Wipe = overwrite,
then delete.

**Media player** is a multi-format retro hacker tool: **audio, video and
tracker music** (MOD / S3M / XM / IT …).

**Spectrum / waterfall**: log frequency axis, dB scale, and both share one mic
stream when shown together.

**GPS gauge**: fields selected in the tool's own settings (lat/lon, speed,
heading, altitude, satellites/SNR, accuracy, …).

**Power control for realtime tools**
- **Double tap** on an area: reset calibration (tools that have one).
- **Triple tap** on an area: go / stop.
- **Quadruple tap** on an area: halt / unhalt (deep sleep).
- Automatic triggers, **each configurable per tool**:
  - external power cut off → pause
  - screen face down **and** G sensor still → halt; picking the device up → unhalt
  - battery below 25 %
  - screen off
- Some tools opt out by default: the **dictaphone** keeps running with the screen
  off; **Zooda is always active**.

### Decided while building steps 2–3 (2026-12-05)

- **Landscape by default**, fixed: the screen does not follow the
  accelerometer. **Double Volume Up** turns it a quarter turn (landscape →
  portrait → reverse landscape → reverse portrait). A single Volume Up still
  raises the volume; holding it raises continuously; Volume Down is the
  system's. Rotation waits while a menu or Draw Split is open.
- Sensors follow the display's **live** rotation (android-yacht-compass's
  lesson): `sensors/DisplayRotation` + `sensors/ScreenAxes`.
- A grid cell is one monospace **character** (about 1:2), so areas align with
  text rows and columns. Square cells remain a one-line change if wanted.
- A hold tolerates ~24 dp of finger drift (the system's 8 dp touch slop made
  real 2 s holds fail). Every touch shows a short pulse, so a tap on an empty
  area is visibly received.
- Save All / Load All are a snapshot; the live desktop is also saved after
  every edit, so a restart never loses it.

### File browser (2026-12-07, ahead of the plan)

- Network shares use **smbj** (approved by the author), SMB2/3 only.
- Touch has no right button: **long press selects**, as right click does with a
  mouse. A sideways drag copies; MOVE is the button.
- VIEW and EDIT live inside the panel, with HEX, Cyrillic encodings and
  wildcard find / replace; files up to 2 GB, none loaded whole.
- Secure delete overwrites, then deletes; flash storage gives no guarantee.
- Not yet: renaming, listing a server's shares, inserting bytes in HEX.

### Code editor (2026-12-07, ahead of the plan)

- A tool with its own panel: tabs, action keys below, the menu on a one second
  hold. Six dialects: C64, MS, Turbo and ZX BASIC, Arduino C, Micro Java.
- It **does not run** programs; it edits and colours them.
- Leaving saves the workspace, never the files: only SAVE overwrites.
- No size limit. Opening is the slow part (the whole text is laid out once);
  typing and saving stay quick.
- Not yet: tokenised formats (`.prg`, `.tap`).

### BASIC runner (2026-12-08, ahead of the plan)

- One area, one program, one sandbox; up to 10. Interpreters of our own for the
  six dialects of the editor, not emulators of the old machines.
- One screen and memory map for all: VGA 640 × 480, three pages from address 0,
  standard VGA palette, 80 × 30 text. 16 MB per program, screen included.
- RAM drive: up to 5 % of the device's memory, shared by the sandboxes.
- PAUSE freezes, STOP halts and rewinds, RUN continues or starts.
- Messages between areas are strings.

### Follow-ups these answers raise
- Wide video support would need Media3/ExoPlayer — a second dependency beyond
  `core-ktx`. Android's built-in `MediaPlayer` covers common audio/video only.
- Double / triple tap are reserved by the desktop, so tools must not use them
  for their own input (a triple tap begins with a double tap — the desktop has
  to wait out the third tap before acting on two).

## Phase 1 scope

1. The desktop environment (blank screen, long-press menu, Draw Split, areas,
   zoom, Select tool, Save/Load All)
2. Battery gauge
3. Pressure gauge
4. Humidity gauge
5. GPS gauge(s)
6. Mic spectrum analyzer, 20 Hz – 22 kHz
7. Mic FFT waterfall
8. Media player
9. Media player playlist

### Phase 1 build order

Each step ends installable and runnable on a device with no sensors.

1. ✅ (2026-12-05, run on Note 10 / Android 12 and Note 3 / Android 11) **Skeleton** — Gradle project, `build.sh`/`deploy.sh`, full-screen black
   `DesktopActivity`, keep-alive foreground service, boot receiver.
2. ✅ (2026-12-05, with step 3) **Area model** — a cell grid at the global symbol size; an area is a set of
   cells (any shape); up to 32; Save All / Load All as one JSON blob.
3. ✅ (2026-12-05; pinch brush confirmed by hand) **Gestures** — 2 s hold → ring → swipe out → context menu; Draw Split
   (paint/unpaint cells, pinch brush size, 2 s press to apply); delete icon;
   per-area zoom; double/triple tap reserved for go-stop / halt.
4. ✅ (2026-12-05, BATTERY and G-FORCE on Note 3; double/triple tap to be confirmed by hand) **Tool runtime** — tool interface with power class (sleepy / timer /
   realtime), shared per-sensor sources (one mic stream, one GPS listener),
   the message bus (published values + commands), the power-trigger engine.
5. ✅ (2026-12-05, Note 3: battery, barometer, GPS search; its humidity sensor is silent) **Timer gauges** — battery, pressure, humidity, GPS, each text / graph / icon,
   "no sensor" when absent.
6. ✅ (2026-12-05, Note 3: 1 kHz tone from its own speaker found at 1.00k; mic stays live with the desktop closed) **Mic analysis** — spectrum and waterfall, log axis, dB, shared stream.
   Ahead of order (2026-12-05, Note 3): **Zooda** — nine tone patterns with
   per-pattern sliders in a settings panel, speaker calibration (found 3.2 kHz
   on the Note 3), G-hit trigger, triple tap halts it; and **SETTINGS** —
   main, background and frame colour and frame brightness, the first piece of
   step 8.
   Also ahead of order (2026-12-05, Note 3): **CLOCK** with five faces,
   **FORECAST** (Zambretti), **MAGNET**, **SYSTEM**, **COMPASS**, **LEVEL**, and
   the launch screen listing every gesture.
   And (2026-12-05): **SENSORS** (telemetry: sensors), **WI-FI** and
   **BLUETOOTH** monitors, **NOTEPAD**, **DTMF KEYPAD**, Internet **WEATHER**
   (Open-Meteo / MET Norway / wttr.in, chosen in its settings, separate from
   the barometer FORECAST) and a **SERIAL** terminal on USB-to-TTL adapters;
   with them, keyboard input for every tool.
   And (2026-12-05, Note 3): the **screensavers** (MATRIX, BLACK WALL, BLACK
   HOLE) in a SCREENSAVER settings tab; then a SECURITY tab with the **lock**
   (PIN or password; at start, on leaving, after idle, LOCK NOW) and **ZZZ**
   (volume up+down N times, N 2-second presses, a keyboard sequence such as
   Ctrl+Alt+ZZZNOW, each showing
   what is left; a 3 s hold confirms). The chosen ZZZ folder is erased
   besides the app's own storage (picked with the system folder picker). The app's own
   storage is always wiped, and the volume trigger works only with the datapad
   in front.
7. ✅ audio (2026-12-07, Note 3, silent test files: playlist to player, screen
   off, seek, STOP, restart) **Media** — player + playlist areas linked over the bus; built-in codecs
   first, tracker and wide-format support as a follow-up.
   Music takes no hold trigger by default, and one player sounds at a time.
   Dictaphone (2026-12-07): combined with the media tools instead of being
   tools of its own: a record button on the player, and MUSIC | RECORDINGS tabs
   in the playlist. Files are M4A (AAC): the author chose it over MP3, which
   Android cannot encode without adding a library.
8. ✅ (2026-12-08, Note 3: tone, scan lines, glow frames, circuit backdrop)
   **Add coolness** — scan lines, frames, tones, colours, background images,
   Reset.

### Filling the gaps (2026-12-08)

- **Media**: video in the player's area, headset buttons, deleting and renaming
  notes, and tracker modules (MOD, S3M, XM, IT). The tracker player is written
  in Kotlin instead of adding libxmp or libopenmpt, so there is no native code;
  IT resonant filters are left out.
- **Files**: RENAME, a server's share list, inserting and deleting bytes in HEX.
- **Editor**: C64 `.prg` and ZX Spectrum `.tap`.
- **Shadow mode** is a black screen or a failed boot, left by tapping the four
  corners; tools keep running, as behind the lock. **Lock conditions** (face
  down, shock or drop, double clap, place) lock or shadow, and are watched only
  while the datapad is on screen, so no background location is asked for.
- **Drawing, camera and SMS** (2026-12-09, from the backlog): DRAWING (bitmap +
  undoable strokes, autosave, SAVE PNG), CAMERA (Camera2, no dependency; YUV
  frames converted by hand, full-size JPEGs) and SMS (the phone's store and
  radio).
- **SSH** (2026-12-10): written in-house on JCA instead of adding sshj (the
  author's choice; the project keeps two dependencies). Offers ECDH nistp256 and
  group 14 (SHA-256, SHA-1) key exchange; ECDSA nistp256 and RSA (rsa-sha2, ssh-rsa)
  host keys; AES-CTR and AES-CBC; HMAC-SHA2-256/512 and SHA1. Password and
  keyboard-interactive login. Not offered, on purpose or for now: Ed25519 and
  Curve25519 (not in the platform before API 33), AES-GCM and ChaCha20, public
  key login, port forwarding, SFTP, compression, group 1. Host keys are trusted
  on first use. The password is typed each time and never stored.
- **SDR** (2026-12-09): one receiver, a switch area and four view areas, or the
  whole radio in a panel when the switch is alone. I/Q comes from rtl_tcp (an
  app on the phone, or another machine) or a simulated band; a direct USB
  driver is not written. Tried on the Note 3 and an emulator against the
  simulated band; not heard, and not tried against a real dongle. The Note 3
  showed that its audio path takes sound in bursts (one write() waited a quarter
  of a second, every two seconds), so the speaker has a thread of its own.
- **DOCS in the ZZZ folder** takes new programs and voice notes. Writing there
  needs the all-files access the file browser asks for; without it the
  datapad's own storage is used.

## Feasibility notes (to keep in mind, not blockers)

- **"Cannot be closed"**: a foreground service + boot receiver + battery
  optimisation exemption keeps it alive against the system; nothing survives a
  user "Force stop" or uninstall, and that is the user's consent anyway.
  (Decided: normal app + keep-alive service, not a launcher.)
- **Volume keys while locked / outside the app** need an AccessibilityService
  (or our activity in front). Keyboard sequences likewise.
- **Secure wipe** on flash storage cannot guarantee overwritten blocks (wear
  levelling). Decided: plain folder, overwrite then delete, accepting that limit.
- **"Pretend bricked"** is limited by what an app can draw: a black screen that
  ignores input and keeps the backlight at minimum is achievable; faking the
  hardware power state is not.
- **SMS**: read needs READ_SMS and send needs SEND_SMS, both asked from the
  tool's menu; the datapad does not become the default messaging app. Android
  then lets it read the store and send, but not write to the store, so what it
  sends is kept in its own outbox (`files/sms-outbox.json`). Nothing but the
  SEND button sends: no command, no BASIC.
- **Humidity and pressure sensors** are missing on many devices; gauges must show
  "no sensor" rather than fake values.
- **Mic to 22 kHz** needs a 44.1/48 kHz sample rate; most phone mics roll off
  well before that, so the top of the band will read as noise floor.
- **SDR** means an RTL-SDR dongle over USB OTG and a native driver (NDK).

## Decisions: instruments, rotation, depth camera

- **ROTATE 90 is the desktop's, not the tool's.** `Area.turn` (0..3) turns the canvas a tool draws on and turns touches back (`desk/Turn`), so every tool, present and future, can lie on its side with no code of its own. A tool is handed a box of the turned shape.
- **The mount lives in the instruments' menus.** Aviation and marine tools share `NavTool`: SET MOUNT captures flat (top edge forward) or upright (camera forward) from the pose, as G-FORCE and COMPASS already did. With none captured the pose is read live. A generic menu item for tools that never ask for orientation would do nothing, so there is none.
- **Weather is not duplicated.** WEATHER and FORECAST exist; the altimeter takes a QNH the user types or calibrates from GPS height.
- **DISTANCE is the depth camera, read-only reuse of android-depth-cam's source search.** Written for the Note 10; the emulator has no depth sensor, so only the "NO DEPTH CAMERA" path ran.
- **Instrument text fits by construction, then by clipping.** `NavTool` scales the text size to the area (grown at most 1.3x, shrunk to 0.3x) so each layout's declared `rows` lines fit its height, and every line is drawn through `fit`/`left`/`right`, which shrink a string to its width. The body is clipped to its box, so nothing can spill onto a neighbour. A new instrument sets `rows` to the text lines its layout needs; its dial maths should keep using `s.text.textSize`.

## Decisions: needles, radio dial, ADS-B

- **A needle is a theme colour pulled 40% toward amber** (`ToolStyle.needle`, `needleColor`), so it follows the user's theme and still reads apart from text, borders and ticks drawn in the theme colour itself.
- **The radio panel is a fifth view of the one receiver** (`sdr/DialView`, after an aircraft COM set: LCD and round buttons; a sliding-ruler dial was tried first and replaced), not a second radio: it attaches like the other SDR areas and needs the SDR RADIO area for power and sound.
- **The ADS-B map is native, not the peleng WebView.** Peleng's map is MapLibre (1 MB of JavaScript) inside a WebView; the datapad draws every tool on one canvas and takes no dependencies, so the map is raster tiles drawn with `Canvas` (`map/TileMath`, `map/TileCache`). Same idea, different engine; peleng itself is untouched.
- **Tiles: OpenStreetMap's own server only.** CARTO's dark tiles now return "API KEY REQUIRED" images, so a dark map is the plain tiles inverted and muted by a colour matrix. Requests carry an identifying User-Agent, go out only while the area runs and only for tiles on screen, are cached on disk for 14 days, and the credit is always on the map.
- **The decoder is ours** (`adsb/ModeS`, `Demod`): CRC-24, DF17/18, CPR global decode, checked against the published "1090 MHz Riddle" frames; the 2 MS/s demodulator is tested on synthetic signals, **not yet on a real antenna**. No error correction, so a frame with a bad checksum is dropped rather than guessed.

## Decisions: ready-made desktops

- **A preset is rectangles in fractions of the screen** (`desk/Presets`), drawn on whatever grid the screen has, so one definition is right in both orientations and at every symbol size. It replaces the desktop only after a yes, and says to SAVE ALL first, because there is one live desktop and no undo.
- **The battery sits in a strip down the right edge** (10% wide, about four rows tall), and what is under it is whatever the desktop needs there: a narrow clock face, the radio's power area, or the hacker tools. Rectangles only: an L-shaped area is clipped, and would lose the corner to the battery.
- **Radio views need the SDR RADIO area on the same desktop** (they say NO RADIO AREA without it), so the radio, analysis and tech radio desktops carry the small one beside the battery.
- **A square 25%-of-height radio area is too small for ten finger-sized keys.** The radio panel switches to a compact face there: the five keys that tune, with volume, squelch and the swap in the menu.
- **The GPS MAP is the ADS-B map with the aircraft switched off** (`MapTool` = `AdsbTool(mapOnly = true)`): one tile engine, one place to fix it.
- **The generators are two icons over one panel** (`GeneratorTool`, `audio/SignalGen`): a tone and a sweep share the oscillator, the wave shapes and the level. They start at 25% and use the alarm stream like ZOODA, so they sound with media muted; they stop the moment the area leaves RUN.
- Not tried: any of the twelve on the phones and tablets; the desktops were laid out and drawn on the emulator at 109 x 25 cells. The generators were played on the emulator with its audio off, so nobody has heard them.

## Decisions: small areas become icons

- **An area narrower than 150 dp or shorter than 100 dp shows its tool's icon, and a tap opens the tool whole over the desktop** (`ToolType.icon`, `ui/ToolIcons`, `DesktopView.openHosted`). The panel hosts the tool's own `draw` and `onTouch`, so no tool needed a second layout; a tool may draw its own icon (`drawAsIcon`: the weather sky and temperature) or add live text (`iconLabel`: the forecast's hPa).
- **Tools that hold the camera, microphone or network are halted while only an icon** (`ToolType.haltAsIcon`: camera, spectrum, waterfall, ADS-B map, GPS map) and wake when opened. Players, serial, SSH and SMS keep their state, so music keeps playing and a session stays up behind an icon.
- **Left alone on purpose:** the readouts and gauges, ZOODA (it works as an icon already), and every SDR area (the radio panel is a tool at all sizes).
- Not tried: the icons on the phones and tablets. They were drawn and opened on the emulator.

## Decisions: online ADS-B

- **ADSB.LOL is a fourth source** (`AdsbSource.ONLINE`): the public adsb.lol API (`api.adsb.lol/v2/point/{lat}/{lon}/{nm}`, readsb JSON), polled every 5 s for the aircraft within 100 nm of the map's centre, so panning moves the query. It needs no key and no hardware; a refusal (the rate limit is dynamic) is shown and retried after 15 s. Nothing is requested until the area runs.
- Checked against the live API from the emulator (20 aircraft round Berlin); the parser is unit-tested on a sample reply.

## Decisions: one dongle, two claimants

- **ADS-B has an AUTO source** (`AdsbSource.AUTO`) next to RTL-TCP: it wants the dongle, and gets it by these rules (`AdsbTool.plan`). No dongle configured: the internet (ADSB.LOL). ADS-B opened whole (from its icon, `Tool.onPanelShown`): it takes the dongle, tunes 1090 MHz on its own rtl_tcp connection, and every area that listens to the dongle (`ToolType.usesSdr`: the six SDR tools) is halted until the panel closes (`SdrReceiver.claimDongle`, applied in `Runtime.applyStates`). Otherwise a radio that is powered on keeps the dongle, and ADS-B runs on the internet with a small red "ONLY ONLINE SOURCE AVAILABLE" at the top right.
- Explicit SIMULATED, ADSB.LOL, DUMP1090 sources are never overridden. A radio working near 1090 MHz is not given a shared stream: it counts as busy like any other.
- When the panel closes the radio areas wake but the radio stays powered off: the user turns it on again.
- Tested on the emulator with a stand-in rtl_tcp server on the host (the radio running, then ADS-B opened: radios halted, ADS-B connected to the dongle at 1090; no aircraft, as the stand-in sends noise). **Not tested on a real dongle.**

## Decisions: panels put the desktop to sleep

- **While any panel is open, a tool that is not logging, playing or holding a connection is halted**, and wakes when the panel closes unless the user had stopped or halted it (their word is the area's power, untouched). The tool whose panel it is stays up. `Tool.keepsRunningInPanel()` is the one question each tool answers: gauges drawing a graph, SENSORS with bars or a graph, spectrum and waterfall, the radio views while the radio is on, the player while playing or recording, the generators while sounding, ZOODA while firing, the camera while recording, TRIP, SERIAL and SSH.
- **The BASIC RUNNER always goes on**: nobody can tell what its program is for.
- Why: a panel has the user's whole attention, and every tool behind it was being redrawn and fed for nothing.

## Decisions: the screensaver and the battery

- The wait is restarted only by the user or by a change to the saver's own settings; any other desktop change used to restart it, so a tool that saved its config could keep it from ever starting.
- It does not start while the radio is on, a map (GPS, ADS-B) or an aviation / marine instrument is running; it asks again every 10 s (`SaverGate`).
- On battery a black screen at the lowest brightness replaces it: the moving picture costs power. With music playing the saver has stop and volume buttons.

## Decisions: flashlight and USB OTG (2026-12-11)

- **The flashlight is an icon that works as a button**: a tap lights it even in icon mode (the desktop does not open a panel for it), two taps are SOS. Modes and the strobe timing are in the area's menu. The torch needs no permission (`CameraManager.setTorchMode`).
- **The LED's speed is the phone's.** `setTorchMode` goes through the camera service and costs about 330 ms a call on the Note 3, so there it switches about 3 times a second: 50 Hz, 60 Hz, the irritating blink and the camera buster cannot reach their rates there, and a strobe pulse is stretched. The tool times each step from a deadline, does not queue lateness, and shows (and logs, `datapad.flash`) the switches a second it reached, so it never claims a rate it did not make. Faster phones get closer. A faster driver would need an open camera session and per-frame flash requests, which takes the camera away from the camera tool; not done.
- **The LED goes dark when the tool is halted or the camera tool opens the camera**, and the tool says so.
- **USB OTG** lists mounted removable volumes (`StorageManager`) and USB devices by interface class, reads only and asks for no permission. A drive tap sets `FileHub.goTo` and opens the file browser on it. A raw UVC camera cannot be read from Java (no isochronous transfers), so it is listed as NO DRIVER unless the system offers it as an external camera.
- Play history (decision): the last 1000 tracks played or recorded, kept in files/play-history.json (wiped by ZZZ), listed under the player when it is open as a panel. Playlist menu: SHUFFLE (one-off mix of the shown list) and SORT (file name, folder, artist, album); rows are coloured by file type (AAC blue, lossless green, ogg orange, midi violet, modules yellow, video pink, mp3 theme colour).
- Per-area looks (decision): ADD COOLNESS opened from an area's menu changes that area alone (colours, backdrop, frames, scan lines); a switch in the panel sends the choice to the whole desktop instead, and RESET on an area hands it back to the desktop's look. Stored as `look` in the area's JSON. Areas on the desktop's look are drawn exactly as before.
- Time tools (decision): WORLD CLOCK (zones chosen from a letter strip and list, up to 12), STOPWATCH and TIMER, each an area and an icon. Times are differences of clock readings, never tick counts, and are saved as start/end instants so they survive a restart. The timer rings with beeps and vibration; a deep-sleeping device may ring a little late (no alarm-manager wake-up, to keep battery use at zero). TIME TOOLS is a neon desktop preset built on per-area looks.
- Gauges: the graph fills the spare room of a big area and is kept across restarts (saved every 10 min and on stop, 24 h at one-minute steps).
- LAUNCHPAD preset is the user's own arrangement on the Note 3 (112 x 31 grid, as fractions).
- Video panel (decision): every video, from the file browser, the media player or the playlist, plays in one full-screen panel (`ui/VideoScreen`). Controls (timeline, previous, play/pause, next, red X) show for 1 s on start, return on a short tap and fade after 3 s idle. Previous/next walk the list the video came from: the folder's videos, or the player's queue. The player steps aside while the panel is up. The playlist menu has a TYPE quick filter over the file types in the list.
- Playlist VIDEO tab: the videos of the datapad's Music folder and the device's video library (READ_MEDIA_VIDEO from Android 13); MY TRACKS no longer lists videos. A tap plays in the video panel over that tab's list.
- Save / load desktops (decision): MENU > SAVE / LOAD DESKTOP replaces SAVE ALL / LOAD ALL. Saves are whole desktops (layout, colours, screensaver, looks) in saves/*.json. SAVE names it like Launchpad-11-12-26; LOAD-REPLACE (asks twice) replaces the open desktop, LOAD-NEW puts a save in the DESKTOPS selector, RENAME, DELETE; RESTORE on a ready-made desktop removes what stands in for it. A menu save named like a ready-made desktop stands in for it; deleting it brings the original back. The old Save All snapshot is imported as the first save.

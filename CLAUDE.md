# CLAUDE.md

Android Datapad: a full-screen, multi-area cyberpunk desktop for any Android 9+
device. The user splits a black screen into up to 32 free-form areas and drops a
tool into each. The design, the decisions taken and the Phase 1 build order are in
`docs/VISION.md` — read it before starting a step, and record new decisions there.

Kotlin, self-drawn Views, no Compose, no AppCompat. `minSdk 28`, targetSdk 35.
Two dependencies: `androidx.core-ktx` and `smbj` (network shares; the author
approved it). Package and `applicationId` are both
`com.example.datapad`.

## Build and deploy

```
./build.sh                    # -> out/datapad-debug.apk
./deploy.sh                   # build + install + launch (DEVICE=ip:port optional)
./deploy.sh log               # ...then follow logcat
```

`build.sh` / `build.cmd` resolve the JDK themselves from `tools/toolchain.env`
(written by `download-tools.sh` / `.cmd`) or `JAVA_HOME`. Do not pin
`org.gradle.java.home` in `gradle.properties`. On this machine:
`./download-tools.sh --jdk /c/workenv/jdk --sdk /c/workenv/AndroidStudio`
downloads nothing. adb is `C:\workenv\platform-tools\adb.exe`.

Test devices (USB): **Galaxy Note 3** SM-N9005, serial `f921beed`, LineageOS
18.1 / Android 11 / API 30, 1080x1920, no screen lock — the one to test on.
**Galaxy Note 10** SM-N9750, serial `RF8M81H9GLT`, Android 12 / API 31, has a
barometer, but its screen locks with a PIN: don't drive it unattended. With two
attached, pass `DEVICE=<serial>` to `deploy.sh`.

Driving gestures over adb: `input motionevent DOWN|MOVE|UP x y` inside one
`adb shell "...; sleep 2.5; ..."` gives a real 2 s hold; `input swipe` for
strokes. adb cannot do two fingers, so pinch must be tried by hand. Nor can it
double or triple tap: each `input` call starts a JVM (~0.5 s, past the 350 ms
tap gap), and SELinux refuses `sendevent` to the touchscreen. Use the
menu's STOP/GO and HALT/WAKE, which run the same toggles.

JVM unit tests: `sh ./gradlew -Dorg.gradle.java.home="$JAVA_HOME" testDebugUnitTest`
(after `. ./tools/toolchain.env`).

## Rules

- **Never require hardware.** Every tool runs on a device without its sensor and
  says "no sensor"; it never shows a made-up value.
- **The user has the last word on lifetime.** `DatapadService` keeps the process
  alive against the system (foreground + START_STICKY + boot receiver), but Quit
  sets `Prefs.userQuit` and nothing — sticky restart, boot, update — revives it
  until the user opens the app again. Swiping from recents closes the window
  only; background tools keep running.
- **Tools declare a power class** — sleepy, timer, realtime — and realtime tools
  must honour halt. Triggers (power cut, face-down + still, battery < 25 %,
  screen off) are per-tool configurable; some tools opt out (dictaphone, Zooda).
- **Double and triple tap belong to the desktop** (go-stop, halt). Tools must not
  bind them. So does the **2 s hold** (menu) and **double Volume Up** (rotate).
- **Orientation is fixed, landscape by default**, and changes only by double
  Volume Up. Anything showing a direction from a sensor reads
  `DisplayRotation.rotation` live and maps through `ScreenAxes` — never a
  rotation captured at start-up (a stale one mirrors the axes; yacht-compass
  found this). The remap tables in `ScreenAxes` are pinned by a test: change
  them only with a measurement from a device. remapCoordinateSystem's
  arguments say which new axis each device axis becomes — easy to read
  backwards.
- **Layouts are immutable** (`desk/Layout`): every edit returns a new one, so it
  can be handed to other threads. `Desktop` keeps the layout as last edited and
  resamples it per grid size; never save a resampled copy over it except as the
  result of a real edit.
- **Holds use `holdSlop` (~24 dp), not the system touch slop**: real fingers
  drift during a 2 s hold.
- **One source per sensor.** Two areas showing the mic share one `AudioRecord`;
  two GPS gauges share one listener. Tools get sensors from `SensorHub` (or a
  `SharedSource` of their own kind), never from `SensorManager` directly.
- **Tools live in the runtime, not the view.** `Runtime` creates and destroys
  them as the desktop changes; the view only calls `draw()`. A tool touches its
  sensors only while `state.run == RUNNING` (acquire in `onState`, close on
  leaving it). Whether it runs is `PowerPolicy.effective` — the area's
  STOP/HALT, then the first active trigger — and nothing else.
- **Areas talk over the `Bus`**, never to each other's objects: `publish` a value,
  `command` an area. Delivery is posted to the main thread.
- **Timer gauges read, then let go.** `SensorSampler` opens a continuous sensor
  for one reading (first event dropped: a freshly woken barometer reads ~1 hPa
  off; next three averaged) and closes it. On-change sensors (humidity,
  ambient temperature) may say nothing for minutes after opening, so they stay
  registered and each tick takes the latest value. A sensor that exists but
  never answers shows NO READING. The Note 3's SHTC1 (humidity + ambient
  temperature) does exactly that: enabled, yet its kernel input device
  (`temp_humidity_sensor`) emits nothing, while the light sensor's streams —
  checked with `getevent`. Not fixable from an app.
- **Gauge history runs on `elapsedRealtime`**, never wall time, and is in
  memory only: a restart loses it (the barometer trend then waits 30 min again).
- **GPS needs the window to ask.** The permission is requested only from the
  tool's menu; the GPS gauge holds on screen-off by default, which also keeps
  it within Android's while-in-use location rules for a specialUse service.
- **GPS time is UTC + 18 leap seconds** (`GpsTool.LEAP_S`, true since 2017).
  Change it with the next leap second, if there ever is one.
- **Effects run on time, not frame count.**
- **Redraw for a change that shows, not for every reading.** A 50 Hz sensor
  that redraws on each event draws 30 frames a second while the device lies
  still, and on the Note 3 each frame is real work (text layout on the UI
  thread, anti-aliased strokes turned into shapes on the CPU): COMPASS took
  98% of a core, LEVEL 47%, G-FORCE 34%. Redraw when a shown value has moved by
  a displayed step, and remember what was drawn only when `ctx.redraw()`
  returns true (the throttle may drop it). Measured with the screen on and
  confirmed on (the 60 s timeout puts it to sleep mid-measurement, and a
  sleeping tablet reads near 0%), `/proc/<pid>/stat` over 30 s.
- **A raw sensor runs as fast as anything else using it**, whatever rate is
  asked: the system's own fusion keeps the Note 3's gyroscope at 200 Hz and
  magnetometer at 100 Hz, and every reading reaches every listener. SENSORS
  therefore samples raw continuous sensors (open, drop the first reading,
  keep the second, close) and listens only to fused and on-change ones.
- **Long lines on a graph are drawn without anti-aliasing** (1-pixel
  hairlines): three anti-aliased 120-point graphs kept a core busy on the
  Note 3; plain hairlines took it to a quarter.
- **`Locale.US`** for numbers formatted as data (readings, coordinates): the
  default locale can produce Eastern Arabic digits or comma decimals.
- Guard API-gated calls with `Build.VERSION.SDK_INT`.
- Foreground-service type is `specialUse` for the keep-alive. **The microphone
  type is added only while the mic is open** (`DatapadService.useMicrophone`,
  called by `SpectrumSource`): without it Android 11+ hands a backgrounded app
  silence, and Android 14+ grants it only while the app is visible, which it
  is when the user puts a spectrum on screen. Never start the service with it:
  Android 15 forbids that from `BOOT_COMPLETED`. `location` and
  `mediaPlayback` follow the same pattern when they need to.
- **dBFS means a full-scale sine reads 0** (`SpectrumAnalyzer`: Hann window,
  power over (N/4)², peak refined by quadratic interpolation). A clipped
  tone reads above 0 — the fundamental of a square wave is +2 dB — and that is
  right, not a bug. Phone mics clip easily: the Note 3 does with its own
  speaker playing a -9 dBFS tone.
- **Mic tools do their per-frame work on the mic thread** (`onFrame`) under a
  lock and only copy in `draw`; decay and peak hold advance by the frame's
  duration, never by redraws.
- **Panels are forms over the desktop** (`ui/Panel`, `DesktopView` `Mode.PANEL`).
  A tool opens its own with `ToolContext.openPanel()` and draws it in
  `drawPanel` / `onPanelTouch`; the desktop owns the box, title bar, ✕ and
  Back. Tool settings live there, not in the area: an area shows the tool.
- **The launch screen lists every gesture and button** (`ui/SplashScreen.SECTIONS`).
  A new gesture, button or menu item that matters goes in that list too.
- **A mounted device is captured, not inferred** (`sensors/Mount`, android-yacht-compass's
  axis switch). SET MOUNT in G-FORCE and COMPASS takes the pose the device is in:
  screen within 25° of level is FLAT (forward = displayed top edge), within 25° of
  upright is VERTICAL (forward = the camera, −Z), in between is refused. The basis
  is stored in DEVICE axes, levelled against the gravity at capture, so turning
  the display afterwards changes nothing. Keep those thresholds.
- **The compass heading is the bearing of a device axis** through the rotation
  matrix (east = R0·v0+R1·v1+R2·v2, north = R3·v0+R4·v1+R5·v2): the displayed top
  edge flat, −Z upright, the mount's forward when mounted. No
  `remapCoordinateSystem`; `ScreenAxes.remapUpright` is no longer used by it.
- **Typing goes through the desktop, never a widget.** A tool calls
  `ctx.showKeyboard()` and receives `onText` / `onKey`; `DesktopView` owns the one
  `InputConnection` (visible-password text, so no IME composes or corrects) and
  turns soft and hardware keys alike into those calls. One area holds the
  keyboard at a time; the menu, Draw Split and Back take it away
  (`onKeyboardClosed`). The activity is `adjustNothing`, so the grid never
  resizes: a text tool keeps its cursor above `ctx.keyboardTop` (known on
  Android 11+ only). Tools that take taps (keypad, notepad, serial) set
  `desktopTaps = false`.
- **The radio is one receiver, `SensorHub.sdr`, and its areas are faces.**
  `RadioTool` owns the power switch; the FFT, waterfall, frequency and
  settings areas (and the full-radio panel) are `SdrView`s that draw from the
  same `SdrReceiver` and need no link. A view draws into whatever rectangle it
  is given, so the panel can hold all four. The receiver starts OFF and stops
  when its area stops. **A made-up band is always captioned SIMULATED**; the
  header of every view says RADIO OFF, CONNECTING or the error otherwise. The
  source is an `IqSource`: `SimSource` and `RtlTcpSource` (rtl_tcp over
  TCP, no native code); a direct USB driver would be a third. 1.024 MS/s is
  fixed, so the channel rates (256 kHz for WFM, 32 kHz for the rest, audio at
  32 kHz) divide it exactly. Frames and sound are made on the receiver's
  thread; views only copy them.
- **The SSH client is ours, on the platform's crypto, by the author's choice**
  (a library such as sshj was offered and declined). That makes the protocol
  our responsibility, so keep it small and tested: `ssh/` is pure Kotlin on
  JCA (no Android classes), the group 14 prime is checked against its RFC 3526
  definition, packets round-trip through every cipher and MAC in
  `SshProtocolTest`, and `SshLiveTest` (set `SSH_LIVE_HOST`) runs each key
  exchange, host key and cipher path against real servers. Offer nothing we
  cannot verify; never store a password; a changed host key refuses the
  connection. No bus command types into the shell.
- **Nothing but a tap on SEND ever sends a text.** `SmsTool` has no command
  that sends and publishes no way to: a BASIC program or another area can read
  `from` / `text` and nothing more. A message costs money and goes to a person;
  it needs a person's finger. Only `SmsBox.send` talks to the radio, and only
  `SmsTool.send` (the button, or Enter) calls it.
- **The camera opens only while its tool runs and the desktop is in front.** It
  halts with the screen (ALL_TRIGGERS), because Android closes it then anyway.
  A frame is turned upright by `CameraMath.rotationFor` from the live
  `DisplayRotation`, never one captured at start-up. Drain every image a reader
  has (`acquireNextImage` in a loop): `acquireLatestImage` throws the rest away,
  and two photos can arrive together.
- **A drawing is bitmap plus undoable strokes.** Strokes past `Sketch.maxStrokes`
  are painted into a base bitmap and can no longer be undone; the picture is
  autosaved a moment after each stroke so a killed process loses nothing.
- **WEATHER and the playlist's MOD ARCHIVE tab are the only things that use
  the Internet.** MOD ARCHIVE (`media/ModArchive.kt`) reads modarchive.org's
  public RSS feed of new additions and its download links; the site's search
  needs an API key granted to an application, so there is none. Nothing is
  fetched before the user opens the tab or taps a module, the feed is cached
  for an hour, files over 12 MB are refused, and only the four formats the
  tracker mixes are listed. WEATHER uses only the source
  the user picked (plus Open-Meteo's geocoder for a typed place). Positions go
  out rounded to two decimals. Parsers are pure and tested on recorded answers
  (`weather/Weather.kt`); a new source is one enum entry.
- **USB serial has no library**: `usb/UsbSerial.kt` drives CH34x, CP210x,
  FTDI, PL2303 (HX) and CDC-ACM directly; the divisor maths is unit-tested
  against datasheet values. A bulkTransfer of -1 is a timeout, not a failure;
  unplugging is learnt from the DETACHED broadcast.
- **SYSTEM never guesses**: whole-device CPU load comes from `/proc/stat`,
  closed to apps since Android 8, and shows LOAD N/A where it is closed.
- **Every chrome colour derives from `desk/Theme`** (main, background, frame,
  frame brightness), saved in `desktop.json` as `"theme"`. `Look.apply`
  recolours the same `Paint` objects; never cache a colour from `Look` in a
  tool, read the paint when drawing. A file without `"theme"` reads as the
  defaults.
- **The screensaver is a layer, not an activity.** `DesktopActivity` runs the
  idle timer from its own touch and key dispatch, plus `DesktopView.onUserActivity`
  for soft-keyboard typing, which never passes the activity. While a saver
  shows, the desktop is INVISIBLE, so tool redraws cost nothing; the touch or
  key that closes it is swallowed to its UP. Settings live in `desktop.json` as
  `"saver"`; KEEP SCREEN ON is `FLAG_KEEP_SCREEN_ON`, never a wake lock.
- **A screensaver frame costs the RenderThread as much as the main thread**
  (a full 1080p frame), so each saver sets `frameMs` as low as its motion
  allows: MATRIX 80 ms (it steps whole cells), WALL 66, HOLE 100. Measured on
  the Note 3: MATRIX ~27 %, WALL ~32 %, HOLE ~22 % of a core. HOLE traces its
  view once on a worker thread (~1.4 s at 200 px wide) and a frame only
  indexes tables; WALL hoists every row term so a point costs no trigonometry.
- **The lock and ZZZ are layers too**, in this order over the desktop:
  `LockView`, `SaverView`, `ZzzView` (topmost). The secret and the security
  config live in their own `security` SharedPreferences (`SecurityStore`),
  **never in `desktop.json`**, which SAVE ALL copies around. The secret is a
  salted PBKDF2 hash (`SecretHash`); what is typed lives in a `CharArray`
  that is blanked once used, never a `String`. PBKDF2 takes ~1 s on the
  Note 3, so checking and hashing run on `DesktopActivity`'s `hasher` thread,
  never the main one (on it, a check skipped 59 frames). A result is dropped
  if the lock screen has moved on since (`flowGen`).
- **Shadow mode is a layer too** (`ShadowView`, above the saver, under ZZZ).
  While it shows, nothing may say the datapad is there: no hint, flash,
  keyboard or screensaver, and keys count only towards ZZZ. The flag is in
  `SecurityStore`, so a restart comes back shadowed.
- **Lock conditions run only while the datapad is on screen and unlocked**
  (`LockWatch`; detectors in `Triggers.kt`, pure, tested). Watching in the
  background would need more permissions and foreground types.
- **Documents go to DOCS in the ZZZ folder** only through
  `security/SecureFolder`; anything new that saves a document asks it first and
  falls back to the app's own storage.
- **The chosen ZZZ folder is a picker tree** (`FolderWipe`): no storage
  permission, only that folder. It is erased first, off the main thread, while
  the settings naming it still exist. Picking one on a test device grants the
  app access to it: leave that tap to the user.
- **ZZZ order matters** (`AppWipe`): freeze `DesktopStore` first, so nothing
  saves the layout back mid-wipe, then stop every tool, clear both prefs,
  overwrite and delete every app folder, and only then relaunch and kill the
  process. A trigger (`ZzzTrigger`, pure, tested) never wipes by itself; it
  only opens `ZzzView`, which needs a 3 s hold. The gap between trigger steps
  runs from one step's end to the next one's start, so a 2-second press
  leaves the full 3 s for the next. Never press the volume keys on the test
  tablet to try the volume trigger: that changes the user's volume.
- **Media goes through `media/Deck`** (one MediaPlayer, audio focus, headphones
  pulled, wake lock, the `mediaPlayback` type while it sounds). The tool keeps
  the user's wish (`wantPlaying`) apart from the area's state, which decides
  whether it happens. The playlist finds players by the `role` value on the
  bus and sends the whole queue with `play`.
- **A module is played as a WAV made on the fly** (`media/tracker`:
  `ModuleWave` is a `MediaDataSource` over `Engine`), so it goes through `Deck`
  like any song. Module files are untrusted: loaders clamp what they read.
- **Video is a `TextureView` under no touches** (`ui/VideoLayer`), clipped to
  the area's shape; a tool asks for it with `videoBox()` / `onSurface()`.
- **Tokenised programs must not lose anything** (`code/Tokenized`, tested): what
  else a file holds is kept, or SAVE is refused.
- **The dictaphone is `media/Recorder`** (`ctx.sensors.recorder`): one recording
  at a time, fed by the shared mic through `SpectrumSource.listen`, AAC in .m4a
  (`.part` until complete). The tool that started it owns it and must call
  `stopIfOwner` when it leaves RUNNING and in `onDestroy`.
- **A tool never saves its config from `onDestroy` or straight from `onState`**:
  the area may already hold another tool. Post it, and cancel in `onDestroy`.
- **Test audio on the tablet with silent files**: its media volume is the
  user's and is left alone.
- **Zooda plays on the alarm stream** (`ToneEngine`, 48 kHz float). `ToneSynth`
  is pure and time-based, so patterns are unit-tested. Leaving RUNNING —
  double tap, **triple tap (HALT)**, the menu — stops the sound in `onState`;
  keep that the one stop path. Zooda has no default hold triggers.
- **Calibration bins by the frequency heard, not the one played**, so speaker
  / mic latency cannot skew it (`ResonanceFinder`: max per bin, median of
  three to beat lone spikes). Phone mics clip on their own speaker: over 10 %
  clipped frames retries at a quarter of the gain, up to three times.
- **The file browser must never lose a file** (`files/FileOps`, tested): the
  source tree is scanned first; a copy goes to a temporary `.dp-*.part` and is
  renamed into place; a move deletes only after the copy is in place; links are
  never followed. The editor's SAVE goes the same way.
- **Nothing in the viewer loads a whole file** (logs are 120 MB): `Doc` is a
  piece table over a `RandomAccessFile`, `Rows` one Int per screen row,
  `Search` runs over blocks of whole lines off the main thread. A share's file
  is copied to the cache first, so the page never reads the network.
- **Every byte survives a save.** Undefined table entries become private-use
  characters and broken UTF-8 lone low surrogates; a character the encoding
  lacks is refused, never written as `?`. All encodings keep ASCII, which the
  line index relies on (UTF-16 would break it). The one-byte tables in
  `Encodings.kt` are generated from the JDK's and tested against them.
- **Saved share passwords** are Keystore AES-GCM in their own `netauth` prefs
  (`files/NetAuth`); ZZZ shuts the file hub down, then erases them.
- **The code editor writes a user's file only on SAVE** (`code/CodeEditor`).
  Tabs are kept as copies in `filesDir/ide` (`WorkspaceStore`, frozen by ZZZ);
  a tab is dirty when its text differs from what its file held, and SAVE
  re-reads the file first to catch outside changes. It never runs code. Its
  `CodeField` colours only the lines in sight (`Highlighter` is pure, tested).
- **Runner programs are sandboxed** (`runner/`). Each area has its own
  `Machine`, `RamDrive`, `Env`, interpreter and thread; nothing is shared but
  the drive pool. Programs reach the datapad only through `World`. A RAM drive
  is visible to the file browser only when BROWSE DRIVE mounts it. Interpreter
  loops must call `env.step()` so STOP and PAUSE work.
- **The manuals in `assets/runner/Docs` are the language spec.** Change them
  with the interpreters; `ManualTest` runs what they promise, `ExamplesTest`
  runs every shipped program. The examples are copied out to the user's folder
  once and never overwritten.
- **`Examples/Games/ZorkI.java` is generated** from `zork/zork-engine.java`;
  edit the engine and rebuild it as `zork/README.md` says.
- **Raise the on-screen keyboard only through `ui/SoftKeys`** (text fields are
  `ui/Field`): it stays away while a real keyboard is attached. A box the
  keyboard can cover must scroll.

## Layout

```
DesktopActivity   full-screen immersive shell; orientation + Volume Up; Back never closes it
DesktopView       grid, frames, the hold ring, menu, Draw Split (gesture state machine)
DatapadApp        process singletons: desktop, bus, sensors, runtime
DatapadService    keep-alive foreground service; starts the tool runtime
BootReceiver      restarts the service after boot / update unless the user quit
Prefs             process-level flags (userQuit, battery asked, screen turn)
desk/             Area (+ Power, Trigger), Layout (pure, tested), DesktopJson, DesktopStore, Desktop,
                  Theme, Coolness (pure, tested)
ui/               Look (paints, recoloured from Theme), ContextMenu, SplitEditor,
                  Panel + SettingsPanel (COLOURS, SCREENSAVER and SECURITY tabs), SplashScreen (launch / HELP),
                  Form (labelled choice rows for tool panels), CoolPanel + Looks (ADD COOLNESS),
                  VideoLayer
sensors/          DisplayRotation (live), ScreenAxes (pure, tested), Mount (pure, tested),
                  SharedSource (pure, tested), SensorHub (one listener per sensor, fastest rate wins),
                  GpsSource (one location + satellite listener)
audio/            Fft, SpectrumAnalyzer (pure, tested), SpectrumSource (the one AudioRecord),
                  ToneSynth + ResonanceFinder (pure, tested), ToneEngine (the AudioTrack)
tool/             Tool, ToolType, ToolContext, ToolState + PowerPolicy (pure, tested),
                  Runtime (one instance per area, follows the desktop), ToolRegistry
gauge/            GaugeTool (text / graph / icon views), History (pure, tested),
                  SensorSampler (timer reads of slow sensors)
tools/            the tools: BatteryTool, PressureTool, HumidityTool, LightTool, GpsTool, GForceTool,
                  ClockTool (+ ClockFaces, pure), ForecastTool (+ Zambretti, pure), MagnetTool,
                  SystemTool, CompassTool (+ Heading, pure), LevelTool (+ Tilt, pure),
                  MicTool (base) + SpectrumTool, WaterfallTool, ZoodaTool, SensorsTool,
                  WifiTool + BluetoothTool (ScanList, RadioMath pure), NotepadTool, KeypadTool,
                  WeatherTool, SerialTool, PlayerTool + PlaylistTool,
                  SdrTools (RadioTool + SdrFft/Waterfall/Freq/ParamsTool),
                  SshTool (+ ssh/: SshWire, SshAlgs, SshTransport, SshConnection, VtScreen),
                  DrawTool (+ sketch/Sketch, pure), CameraTool (+ camera/CameraMath, pure),
                  SmsTool (+ sms/SmsModel pure, sms/SmsBox: the message store, the radio, the outbox)
sdr/              Dsp (Channel, Fir, IqSpectrum: pure, tested), Sources (IqSource, SimSource,
                  RtlTcpSource), SdrReceiver (the one receiver), Views (the four faces)
text/             TextBuffer (notepad), TermBuffer (serial screen): pure, tested
weather/          WeatherSource (URLs + parsers, pure, tested), WeatherIcon
usb/              UsbSerial: the five USB-to-TTL chip drivers
media/            PlayQueue (pure, tested), MediaLibrary (own Music and Recordings folders +
                  MediaStore), Deck, Recorder, VoiceGain (pure, tested), Remote (headset buttons),
                  tracker/ (Module, Loaders, Engine, ModuleWave: pure, tested)
bus/              Bus: published values + commands between areas (pure, tested)
power/            Conditions (screen, battery, power cut, face down), FaceDownDetector
saver/            SaverConfig (pure, tested), SaverView (the layer over the desktop, clock),
                  MatrixSaver, WallSaver, HoleSaver + HoleLens (ray tracing, pure, tested)
security/         SecurityConfig, SecretHash, ZzzTrigger, Wiper, FolderWipe (walk is pure, tested), SecurityStore,
                  LockView + ShadowView + ZzzView (layers), AppWipe (ZZZ itself), SecurityHost (settings to activity),
                  Triggers (pure, tested) + LockWatch, SecureFolder (path is pure, tested)
files/            FileBrowser (+ BrowserView, Dialogs, Viewers), FileHub; Paths, FileSys, FileOps (pure, tested),
                  SmbFs, ShareList (pure, tested), NetAuth; TextScreen + PageView (view / edit / HEX / find) over Doc + Rows,
                  Search, Wildcard, Encodings, TextFile (pure, tested)
code/             CodeEditor (+ CodeField, FilePicker); Tokenized, Dialect, Highlighter, Words, Typing,
                  Workspace + WorkspaceStore (pure, tested)
runner/           Machine, RamDrive, Env, Sandbox, Mail, BASIC (BasicLexer, Basic, BasicVm, BasicExpr),
                  C and Java (CLexer, CTypes, CCompiler, CLibrary) (all pure, tested);
                  RunnerHub, RunnerWindows, SensorFeed, Tones, FontGlyphs, Examples; tools/RunnerTool
docs/VISION.md    the design, decisions, Phase 1 order
```

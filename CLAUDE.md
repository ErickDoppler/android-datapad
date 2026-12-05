# CLAUDE.md

Android Datapad: a full-screen, multi-area cyberpunk desktop for any Android 9+
device. The user splits a black screen into up to 32 free-form areas and drops a
tool into each. The design, the decisions taken and the Phase 1 build order are in
`docs/VISION.md` — read it before starting a step, and record new decisions there.

Kotlin, self-drawn Views, no Compose, no AppCompat. `minSdk 28`, targetSdk 35.
One dependency: `androidx.core-ktx`. Package and `applicationId` are both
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

Test device: not chosen yet.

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
  bind them.
- **One source per sensor.** Two areas showing the mic share one `AudioRecord`;
  two GPS gauges share one listener.
- **Effects run on time, not frame count.**
- **`Locale.US`** for numbers formatted as data (readings, coordinates): the
  default locale can produce Eastern Arabic digits or comma decimals.
- Guard API-gated calls with `Build.VERSION.SDK_INT`.
- Foreground-service type is `specialUse` for the keep-alive. Tools that need
  `microphone`, `location` or `mediaPlayback` add those types when they arrive;
  Android 15 forbids starting those from `BOOT_COMPLETED`.

## Layout

```
DesktopActivity   full-screen immersive shell; Back never closes it
DesktopView       the self-drawn desktop (blank black for now)
DatapadService    keep-alive foreground service; will own the tool runtime
BootReceiver      restarts the service after boot / update unless the user quit
Prefs             process-level flags (userQuit, battery-exemption asked)
docs/VISION.md    the design, decisions, Phase 1 order
```

# Android Datapad

A full-screen cyberpunk desktop for any Android 9+ phone or tablet: split the
black screen into up to 32 free-form areas, drop a tool into each — gauges,
spectrum analyzers, a media player, a BASIC interpreter — and wire them together.

Early work in progress. See [docs/VISION.md](docs/VISION.md) for the plan.

## Build

```
./download-tools.sh     # once: finds or downloads JDK 17 + Android SDK 35
./build.sh              # -> out/datapad-debug.apk
./deploy.sh             # build, install and launch on the attached device
```

On Windows without a POSIX shell: `download-tools.cmd`, then `build.cmd`.

## Contributing

Anyone may clone, fork and download under the [MIT licence](LICENSE). Pull
requests are welcome; merging into `main` needs the owner's approval.

## Status

Phase 1, steps 1–3: the shell and the desktop.

- **Hold 2 s** anywhere, then **swipe out of the ring** to open the menu (lift
  inside the ring to cancel).
- **Draw Split** carves a new area of any shape out of the one you held: tap or
  drag over cells (crossing a drawn cell clears it), pinch to change the brush,
  hold 2 s to apply, Back to cancel. Up to 32 areas.
- The red **✕** beside the menu deletes the area (tap twice).
- **Double Volume Up** rotates the screen a quarter turn; landscape by default.
- The layout is saved after every change; **Save All / Load All** keep a snapshot.
- A foreground service keeps the datapad running until you choose **Quit** in
  its notification.

No tools yet: areas are empty.

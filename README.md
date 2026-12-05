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

Phase 1, step 1: the shell. A black full-screen desktop and a foreground service
that keeps it running until you choose **Quit** in its notification.

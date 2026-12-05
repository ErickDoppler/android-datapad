## What this changes

<!-- One or two sentences. What is different, and why. -->

## How it was verified

<!-- Say which device(s) and Android version(s) you ran it on, and what you
     checked. If a tool needs a sensor your device lacks, say so — the tool
     must still run and show "no sensor". -->

## Checklist

- [ ] `./build.sh` passes
- [ ] Runs on a device without the sensors the change uses
- [ ] Animations are functions of elapsed time, not frame count
- [ ] Realtime tools honour halt; double / triple tap are left to the desktop
- [ ] Decisions that change the design are recorded in `docs/VISION.md`

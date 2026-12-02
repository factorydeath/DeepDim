# DeepDim

**English** · [Русский](README.ru.md)

[![Android CI](https://github.com/factorydeath/DeepDim/actions/workflows/android.yml/badge.svg)](https://github.com/factorydeath/DeepDim/actions/workflows/android.yml)
[![MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

![DeepDim](docs/banner.png)

DeepDim dims an Android screen below the system brightness floor. Five layers —
veil, Accessibility overlay, Extra Dim, backlight and warm tint — stack
independently, so the screen can go much darker than the brightness slider
allows while keeping a reliable way back.

## Features

- **Layered dimming** — veil, Accessibility overlay, Extra Dim, backlight and
  warm tint, each with its own level.
- **Presets** — Reading, Night, Cinema, Max, Off.
- **Automation** — sleep timer with a countdown notification, and a night
  schedule that restores the previous state in the morning.
- **Quick access** — Quick Settings tile, launcher shortcuts, four widgets.
- **Per-app rules** — extra veil and tint for selected apps.
- **Volume keys** — adjust dimming when nothing is playing (optional).
- **Clean screenshots** — dimming that stays out of screen captures.
- **Optional root** — Extra Dim, direct backlight control, one-tap permission
  grants.
- **Offline by design** — no `INTERNET` permission, ads or telemetry; Russian
  and English UI.

## Layers

| Layer | Mechanism | Limit | Requires |
| --- | --- | --- | --- |
| Veil | `TYPE_APPLICATION_OVERLAY`, depth is the window alpha | 80% touch-through cap; 95% with the Accessibility overlay | Overlay permission |
| Accessibility overlay | `TYPE_ACCESSIBILITY_OVERLAY`, above system bars, unaffected by `hideOverlayWindows()` | 95% | Accessibility service |
| Extra Dim | `reduce_bright_colors_*` | 80% | Root |
| Backlight | `Settings.System`, `DisplayManager` (API 36.1+), `/sys/class/backlight` | 3% floor | `WRITE_SETTINGS` or root |
| Warm tint | Amber tone inside the veil | 30% of veil opacity | — |

The touch-through limit, the rollback journal and the deep-mode confirmation are
described in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Safety

Deep dimming can make a screen hard to read, so every way in has a way out:

- hold the floating handle at the right edge to turn dimming off — it stays
  visible at high veil levels;
- deep mode asks for confirmation and rolls back on its own after 10 seconds
  without a tap;
- three Volume Down presses (with the Accessibility service) or the notification
  action turn it off immediately;
- system brightness, sysfs backlight and Extra Dim are journalled before they
  change and restored after a crash, Force stop or reboot.

## Requirements

Android 8.0 (API 26) or newer. Root is optional and is never requested without
an explicit tap.

## Build

```bash
git clone https://github.com/factorydeath/DeepDim.git
cd DeepDim
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

JDK 17 and Android SDK 37 (`platforms;android-37.0`, `build-tools;37.0.0`) are
required. The version is read from `version.properties`. `./gradlew
testDebugUnitTest lintDebug` runs the JVM tests and lint.

Release builds take the signing key from the environment and fail if it is
missing:

```bash
export DEEPDIM_KEYSTORE_FILE=/path/to/deepdim.jks
export DEEPDIM_KEYSTORE_PASSWORD=...
export DEEPDIM_KEY_ALIAS=deepdim
export DEEPDIM_KEY_PASSWORD=...
./gradlew assembleRelease
```

`tools/build_apk.sh` builds the same APK without Gradle
(aapt2 → javac → d8 → zipalign → apksigner); pass `--unsigned` for a build-check
artifact.

## Project layout

| Path | Contents |
| --- | --- |
| `app/src/main/java/com/deepdim/` | Application code (plain Java, no AndroidX) |
| `app/src/main/res/` | Layouts, drawables, strings (ru/en) |
| `app/src/test/java/com/deepdim/` | JVM unit tests for state and safety logic |
| `docs/` | Banner and architecture notes |
| `tools/build_apk.sh` | Build without Gradle |

## License

MIT. See [LICENSE](LICENSE).

# Architecture

DeepDim is a single-module Android app written in plain Java (minSdk 26,
targetSdk 37, no AndroidX, no third-party runtime dependencies). The UI, the
Quick Settings tile, widgets and shortcuts all talk to one foreground service;
there is no second source of truth for the dimming state.

| Component | Responsibility |
| --- | --- |
| `DimService` | Owns `DimState`, applies layers, updates the notification, tile and widgets |
| `OverlayController` | Veil, floating reset handle, deep-mode confirmation panel |
| `BrightnessEngine` | System brightness, sysfs backlight, Extra Dim, rollback journal |
| `LayerPlan`, `SafetyPolicy`, `DimState` | Pure logic: limits, layer allocation, state snapshot |
| `Prefs` | `SharedPreferences` storage for state, journal and app rules |
| `ScheduleController` | Exact alarms for the night schedule |
| `ForegroundMonitor` | Active package detection for per-app rules |

## Dimming stack

Dimming is multiplicative. The veil and the warm tint are one window: the tint
is mixed into the veil colour and the window alpha becomes
`1 - (1 - veil)(1 - warmAlpha)`, capped by the layer limit. Extra Dim and the
backlight then remove another fraction of the light, so 50% veil plus 50% Extra
Dim leaves roughly 25% of the original output, not 0%.

### Veil and the touch-through cap

Depth is set through `WindowManager.LayoutParams.alpha`, not through the paint
alpha of the view. Since Android 12 the input system lets touches pass through a
window only if the **window** alpha is at most
`InputManager.getMaximumObscuringOpacityForTouch()` — usually 0.8. The opacity of
the drawn content is not considered.

A `TYPE_APPLICATION_OVERLAY` window therefore stops at about 80%. DeepDim reads
the real limit at runtime (`veilCap`), subtracts 0.005 for float rounding and
clamps the combined veil/tint alpha to it. Beyond that point the veil relies on
the Accessibility overlay.

### Accessibility overlay

`TYPE_ACCESSIBILITY_OVERLAY` is a trusted window: it is drawn above the system
bars, is not affected by `hideOverlayWindows()`, and has no touch-through cap,
so it can reach the 95% policy limit. The trade-off is an optional Accessibility
service, which the user enables manually.

### Extra Dim

Applied with `settings put secure reduce_bright_colors_level` and
`reduce_bright_colors_activated` through root. Before the first write the engine
reads the current values and stores them in the journal; if they cannot be read,
the layer is not applied at all. This is deliberate: a blind rollback could turn
off Extra Dim that the user had enabled themselves.

### Backlight

Three paths, tried in order:

1. `Settings.System.SCREEN_BRIGHTNESS` with `WRITE_SETTINGS`, or the same keys
   through root when the permission is missing. The brightness mode is switched
   to manual and restored together with the value.
2. `DisplayManager.setBrightness(..., BRIGHTNESS_UNIT_PERCENTAGE)` on
   Android 16.1 (API 36.1) and newer — a separate percentage scale used by Even
   Dimmer. Best effort, wrapped in a capability check.
3. `/sys/class/backlight/*/brightness` through root, when enabled in settings
   and the nodes are readable.

The floor is 3%. Hardware layers outlive the process, so if the veil disappears
after a crash the screen must still be readable.

## Journal and crash recovery

Every persistent layer is changed in this order:

1. read and store the original value with `commit()` (synchronous, on disk);
2. write the new value;
3. keep the journal entry until a restore succeeds.

The journal is considered dirty while any original is stored (`journalDirty()`).
`App.onCreate()` schedules `BrightnessEngine.restoreStaleAsync()`; if the
journal is dirty, the previous process died (or the device rebooted) with layers
still applied, and they are rolled back before a new state is applied. A failed
restore keeps the entry, so the next start tries again. sysfs values are stored
as a JSON map of node path to raw value, which also covers devices with several
backlight nodes.

`BootReceiver` restores the saved state after `BOOT_COMPLETED` only when
"Restore after reboot" is enabled.

## Deep mode

`SafetyPolicy.isDeep()` returns true for a veil of 85% or more, or for a
combination of at least 70% veil, at least 70% Extra Dim and hardware brightness
at or below 6% — the range where the screen is nearly unreadable.

When deep mode starts, `DimService` shows a confirmation panel with a 10-second
countdown. Without a tap the service reverts to `lastSafeState`. The flag resets
as soon as the state leaves deep mode, so every entry asks again. The floating
handle, three Volume Down presses (Accessibility service) and the notification
action remain available as independent escapes.

## Service lifecycle

`DimService` is a foreground service of type `specialUse`
(`screen_dimming`) and returns `START_STICKY`. Notification, tile and widget
updates are debounced by 400 ms because `NotificationManager` throttles rapid
updates. The sleep timer is scheduled with `setExactAndAllowWhileIdle` when the
exact-alarm permission is present and falls back to inexact otherwise; a Handler
would not fire in Doze.

## App rules

`ForegroundMonitor` receives package changes from the Accessibility service
when it is connected, and otherwise polls `UsageStatsManager` every 2.5 seconds
on a background thread. Without either source the rules are inactive. The boost
is added to the veil inside `DimState.effectiveDim()`, so a rule cannot push
dimming past the 95% policy limit.

## Build and tests

`version.properties` is the only version source; both Gradle and
`tools/build_apk.sh` read it. Release signing comes from environment variables
or `~/.gradle/gradle.properties`, and a release build without a key fails
instead of producing an unsigned APK.

JVM unit tests cover the pure logic (`DimState`, `LayerPlan`, `SafetyPolicy`,
`ScheduleController`, `AccessibilityList`). CI runs those tests, lint, a debug
build, a check that an unsigned release is refused, and the Gradle-free build.

## Privacy

The manifest has no `INTERNET` permission, `allowBackup` is disabled, and there
is no analytics, crash reporting or remote configuration. State, journal and app
rules live in private `SharedPreferences`.

# Changelog

## 1.2.2 — 2026-11-29

### Added

- Volume-key control with configurable direction; active only while no call is
  in progress and no audio is playing.
- Configurable night schedule profile with exact-alarm rescheduling.
- JVM unit tests and a GitHub Actions pipeline.

### Changed

- Root is checked only from an explicit button; permission grants and
  diagnostics moved off the main thread.
- Manifest reduced to the permissions the app actually uses.

### Fixed

- Dial precision and TalkBack labels.
- Service lifecycle, notification updates and sleep-timer reliability.
- Widgets and shortcuts reject intents from other apps.
- Touch pass-through under the veil on Android 12+ and emergency shut-off.
- System brightness and Extra Dim rollback after process death.

### Build

- Single version source in `version.properties`, release signing from the
  environment, committed Gradle wrapper.

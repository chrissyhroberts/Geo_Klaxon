# GeoKlaxon 0.2.3 (build 24)

## Alarm timing and widget sound profiles

- Clock alarms armed during their configured minute now target that minute instead of skipping to the following occurrence.
- Repeating alarms still use strict next-occurrence scheduling after firing, preventing same-minute retriggers.
- Timer, time-alarm and geoklaxon widget setup now exposes BEEP ONLY, RANDOM and SKUNK sound profiles.

## Verification

- `:app:testDebugUnitTest` — passed.
- `:app:assembleDebug` — passed.

# GeoKlaxon 0.2.3 (build 23)

## Reliability and architecture fixes

- Made the timer deadline authoritative across the app, notification and widget surfaces.
- Kept `+1 MIN` runtime extensions separate from the saved timer duration.
- Cleared stale timer deadlines when re-arming or disabling a timer.
- Added a one-time migration for legacy presets whose saved duration was overwritten by runtime changes.
- Fixed time and geo widget configuration activities to report successful completion to the launcher.
- Made widget configuration writes synchronous and stabilized `AlarmPreset` Java serialization.
- Added live SystemUI chronometers for lock-screen timer notifications.
- Added a dismiss action for the playback-fallback notification.
- Corrected widget geofence disarm routing, boot-state reset, stale widget schedule cancellation, and geofence-capacity accounting.
- Added regression tests for timer deadline, paused remainder and saved-duration separation.
- Timer widgets are now transient launchers: tap, enter a name and H/M/S, press GO; the runtime disappears when stopped and never becomes an app preset.
- Timer, time-alarm and geoklaxon widgets remain separate desktop widget types with concise baseline labels and live state when active.
- Completing widget setup now removes the setup task, returning to the launcher instead of exposing the open GeoKlaxon app underneath.
- Widget timer snooze now re-arms the widget-owned countdown instead of writing the extra time only to the app alarm store.
- A running 1×1 timer widget ignores taps until that timer is dismissed or finishes, preventing accidental second timers.
- Added a System Check warning and settings route for Android 14+ full-screen alarm access needed for locked-screen alarm presentation.
- 1×1 widgets remain single-action controls; resizing one to 2×2 shows a compact overview of up to five active alarms/timers.
- If Android blocks background playback, the fallback notification now cleans up the widget-owned alarm when dismissed and points to the lock-screen access check.
- Widget timer notifications now always include PAUSE/RESUME alongside +1 MIN and DISARM.
- Widget setup activities use a separate task, so pressing GO returns to the launcher rather than the open app dashboard.
- Standard widgets now default to 2×1 cells, show timer H/M/S horizontally, pause/resume from the main surface, and expose a visible disarm control.
- Alarm-name fields now select all existing text on focus.
- Simplified time-widget scheduling to NEXT TIME or weekly DAYS, removing the conflicting date picker.
- Fixed configured geo widgets reopening setup instead of arming when tapped.
- Geo widgets showing CHECK PERMISSIONS now open a recovery setting that can request precise location or open background-location settings.
- All widget types now expose PAUSE/RESUME and CANCEL, with pause state kept separate from cancelling the widget configuration.
- Corrected over-one-day widget countdown formatting to compact `Xd HH:MM:SS` output.

## Verification

- `:app:testDebugUnitTest` — passed.
- `:app:assembleDebug` — passed.
- Physical-device and OEM background-behaviour testing remains outstanding.

# GeoKlaxon 0.2.1

## Fixes

- Fixed timer countdown consistency across the home screen, widget and lock notification.
- Replaced the widget chronometer with a live refreshed countdown, including vertical long-duration formatting.
- Removed the widget mascot icon to reclaim 1×1 widget space.
- Fixed `+1 MIN` to extend from the timer’s actual remaining duration.
- Corrected timer rocker snapping and zero-value handling.

## Notes

- This source release has not yet had a fresh APK built in the constrained environment.

# GeoKlaxon 0.2.0

## Highlights

- Added persistent lock-screen status for armed clock and timer alarms.
- Added live timer countdowns on the home screen, widget, and lock notification.
- Added timer pause/resume and `+1 MIN` controls.
- Added swipeable, snapping day/hour/minute/second timer rockers.
- Added staged alarm audio with scream and abrasive inverse-sine layers.
- Added automatic disarm on dismissal and automatic re-arm when editing or using the widget.
- Added OpenStreetMap/MapLibre basemap with towns, villages, railway stations and POIs, without a map API key.
- Improved one-shot timing, notification wording, widget layout, and notification iconography.

## Notes

- Timer alarms are one-shot only and require a non-zero duration.
- `TIME & PLACE` remains the user-facing name for the combined trigger type.
- Debug APK: `release/GeoKlaxon-0.2.0-debug.apk`.
- APK SHA-256: `20b1d5ee79976e48841f6796a9b131502ec397c9c87b132746d43e1b914f69c2`.
- Android Studio/device verification is still required before treating this as production-ready.

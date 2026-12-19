# Phone Usage Tracker

A privacy-first Android app for understanding app usage and call activity. Data stays on device; no Firebase or account is required.

## Build
Open with Android Studio (JDK 17, Android SDK 35) or run `gradle assembleDebug`.

## Permissions
Enable Usage Access in Android Settings to see app usage. Call statistics require granting Call Log permission; the current starter reads call-log data only when permission is granted.

## Current scope
- App usage totals and per-app breakdown for today, week, month, year and all-time.
- Call counts and talk-time summary separately.
- Refreshable dashboard and calendar-day average framing.

Further releases will add persisted daily history, reliable zero-day denominators, per-app historical drilldowns, export, unlock counts, and a proper runtime permission request flow.

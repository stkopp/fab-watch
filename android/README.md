# Fab Watch for Android

The Android app checks Fab seller reviews, discussions, rating totals and
Unreal Engine announcements using public HTTPS sources. It runs locally,
with no server or AI while checking. The first check saves a quiet baseline.
Unread items, snoozes, and source checkpoints stay on the phone in SQLite.

Open **Settings** and paste the Fab seller link. **Check now** requests a
scan for the enabled sources. Allow Android notifications to see new items
in the notification shade. You can mark them read or snooze them there.
Download the [Android 0.3.0 test APK](https://github.com/stkopp/fab-watch/releases/download/v1.6.0/FabWatch-Android-0.3.0-debug.apk) on Android 8 or later. Open the downloaded APK to install it. If Android asks, allow installation from the app you opened the file with. Grant notification permission in Fab Watch and visit **Background setup…** to configure background checks.

The APK is debug-signed for device testing. An installed copy can be updated in place when the incoming APK uses the same certificate.

## Unreal Engine compatibility

**Products** lists the UE versions published on Fab. Compatibility reminders
are enabled by default and repeat every 1,440 minutes, adjustable in **Settings**.
With Fab Watch open, the popup lists products missing the latest stable release.
In the background, Android shows a notification that opens the same list.
Use **Reminder settings…** in the popup to mute a product for this release or
all future releases. Use **UE update reminders…** in **Products** to restore it.
**Hide this time** leaves repeats on. **Hide this release for all products**
suppresses this release across the catalog and can be undone in **Settings**.
Keep Unreal Engine release checks on to discover new versions.

## Test a notification

Open **Settings**, set **Test notification delay (min)** and **Remove test
after (min)**, and tap **Schedule test notification…**. Pick a review,
discussion comment, or Engine release. A one-minute delay and three-minute
lifetime work for a quick test with the screen on. The scheduled item is shown
in Activity and then uses the same Android channel as a real event. After the
lifetime expires, the app removes the test and Android clears the notification.
Tests are local and can run offline. Android can defer background work during
sleep.

**Default snooze (min)** sets the notification button duration. **View details**
is available by tapping an activity card, where you can choose a different
snooze time. Dismissing a notification leaves a real item unread.

The activity list loads entries as you scroll. In **Settings**, turn that off
for numbered pages. The type and sort controls apply to either view. By default,
the app keeps 50 read or historical items in each seller's activity and in
Engine announcements, plus all unread items. Choose **Keep all history** to
disable automatic cleanup. Seller-authored comments are collected quietly and
are only visible with **Show seller-authored comments** enabled.

## Background checks

The default seller interval is one hour. Engine checks run every 12 hours by
default, and hotfixes are optional. WorkManager checks for due work in the
background. It requires network access and restores its schedule after reboot.
The app recreates the periodic request when started from a dead process, after
an update or after a reboot. This repairs schedules removed by some device
cleaners. Opening the app with automatic checks enabled uses the same local
collector as **Check now** and checks any due Engine source. Quick reopens
within one minute share the recent seller attempt.

If a connection drops, the next attempt starts from the saved checkpoint. A
failed request stays due for the next polling opportunity without extending
the regular cadence. Activity shows the last successful check and, when newer,
the last attempt. The collector has a two-minute network budget and reports
timeouts in the source status. Android decides when background work can run
after sleep or reconnection.

Use **Settings → Background setup…** to review battery settings and allow
notifications. On supported Xiaomi phones, **No restrictions** and **Background
autostart** are controlled by the system. Android's dedicated notification
permission controls alert delivery. Battery settings control background work.

A notification can be dismissed while its event stays unread. The operating
system controls notification presentation and can delay repeats. To run
ordinary background checks after explicitly force-stopping the app, open it
once again. [Android background scheduling](https://developer.android.com/develop/background-work/background-tasks/persistent)

## Build and test

Use JDK 17 and the Android SDK with platform 36 and build-tools 35.0.1.
Open this directory in Android Studio, or set `JAVA_HOME` and `ANDROID_HOME`
and run the Gradle wrapper in PowerShell:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r com.fabwatch.android.test/com.fabwatch.android.DeviceTests
```

The instrumentation runner uses synthetic data in a temporary database to
exercise parsing, pagination, author suppression, and durable acknowledgement
and snooze. The separate notification probe requires permission to post
notifications and uses a local fixture:

```powershell
adb shell am instrument -w -r -e scenario notify com.fabwatch.android.test/com.fabwatch.android.DeviceTests
```

Use a test emulator for airplane mode, simulated unplug, Doze, and reboot.
Keep the launcher in the foreground during catch-up tests. Verify the
checkpoint changes without forcing the scheduled job or opening Fab Watch.
See [Android Doze testing](https://developer.android.com/training/monitoring-device-state/doze-standby#testing_doze).

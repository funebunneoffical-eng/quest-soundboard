# Quest Soundboard

A soundboard companion app for rooted Meta Quest headsets.

## Status

The first build is a playback prototype: import audio clips and play them through the headset. It does **not** replace the microphone input yet. System-wide mic replacement on Quest requires a firmware-specific audio hook; this repository does not include an unverified root module or claim that playback is transmitted to other apps.

The target reported for development is Quest 3S. The firmware identifiers supplied so far are `210.0.0.136.904.1117463653` and `210.0.0.373.539.1117665616`; their relationship to the installed headset/build still needs confirmation before implementing a root audio bridge.

## Build in GitHub

A GitHub Actions workflow builds a debug APK on pushes to `main` and on manual runs:

1. Open this repository's **Actions** tab.
2. Select **Build Quest Soundboard APK** and run it if you want to build manually.
3. Open the completed run and download the `quest-soundboard-debug` artifact.

The APK is at `app/build/outputs/apk/debug/app-debug.apk` inside the artifact archive.

## Install on the headset (no computer)

You can download the workflow artifact from GitHub using the Quest browser. To install the APK, the headset needs an on-device root shell/terminal app that can run package-manager commands. Extract the artifact with an on-device file manager, then run this in the root shell (adjust the path if your Downloads folder differs):

```sh
su -c 'pm install -r /sdcard/Download/app-debug.apk'
```

Accept the root prompt. If you do not already have a root shell app or an on-device way to extract the artifact, this APK-only flow cannot install itself; the exact steps depend on the root manager and file tools installed on the headset. Do not flash a Magisk/KernelSU module from this project yet: no mic-routing module is provided.

## Use

Open Quest Soundboard, choose **Add audio**, select a supported audio file, then tap **Play**. Use **Stop** to cut off the current clip. Imported document access is persisted by Android so the list remains available after restarting the app.

## Development

The Android app is a standard Gradle project and is built in CI with Java 17 and Android SDK 35. The current prototype targets Android API 32 for broad Quest compatibility.

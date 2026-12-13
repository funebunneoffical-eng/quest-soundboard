# Quest Soundboard

An Android soundboard and LSPosed module for rooted Meta Quest headsets.

## Status and limits

The app can play imported audio locally. The experimental LSPosed hooks can replace reads from Java `AudioRecord` and native AAudio capture with a selected PCM 16-bit WAV clip in enabled apps. Native support covers blocking AAudio reads and AAudio data callbacks, including Oboe when it uses its AAudio backend. It requires Magisk with Zygisk and LSPosed installed and enabled.

This is not a universal microphone driver. Apps using OpenSL ES, private/vendor capture APIs, or other unhooked paths may continue to receive the real microphone. Oboe is covered only when it selects AAudio. Test one app at a time; native support has not yet been tested on a Quest 3S, so app compatibility is not guaranteed. Mic injection currently accepts mono/stereo PCM 16-bit WAV files up to 8 MB. Other formats remain playable locally.

The target reported is Quest 3S. Firmware identifiers supplied so far are `210.0.0.136.904.1117463653` and `210.0.0.373.539.1117665616`; their relationship to the installed build still needs confirmation.

## Build in GitHub

GitHub Actions builds a debug APK on pushes to `main` and on manual runs:

1. Open this repository's **Actions** tab.
2. Select **Build Quest Soundboard APK** and run it manually if needed.
3. Open a completed run and download the `quest-soundboard-debug` artifact.

The APK is at `app/build/outputs/apk/debug/app-debug.apk` inside the artifact archive. The APK is also the LSPosed module.

## Install on the headset (no computer)

1. Download and install the APK from the GitHub Actions artifact.
2. Open Quest Soundboard and tap **Check / install LSPosed**. Approve its Magisk root request. It checks Zygisk and installs the pinned, checksum-verified LSPosed Zygisk module when needed.
3. If prompted, open Magisk, enable **Zygisk** in Settings, and reboot. Return to Quest Soundboard and check again to install LSPosed.
4. Reboot when the app says the LSPosed module is staged, then tap **Check / install LSPosed** again.
5. Open LSPosed Manager, enable **Quest Soundboard**, and select the VR/chat apps you want it to affect. Force-stop and reopen each target app after changing its scope.
6. In Quest Soundboard, import a PCM 16-bit WAV and tap **Send to mic**. Tap **Stop mic sound** to return to the real microphone.

If you prefer to install the APK manually, use an on-device root shell:

   ```sh
   su -c 'pm install -r /sdcard/Download/app-debug.apk'
   ```

The installer requires Magisk, an enabled Zygisk setting, and internet access. It does not silently toggle Magisk settings or reboot the headset. You still need to enable Quest Soundboard and choose target apps in LSPosed Manager.

The target app must itself have microphone permission. The soundboard provider only exposes the currently selected clip to apps that request microphone permission.

## Use

**Play** outputs a clip through the headset. **Send to mic** supplies a supported WAV clip to enabled apps' Java `AudioRecord` or native AAudio capture path; it does not play that clip through the headset speakers. When the clip ends, the target app's original microphone data resumes. Use **Stop mic sound** to stop early.

## Development

The project is a Gradle Android app built in CI with Java 17, Android SDK 35, and NDK 26.1. The native library currently targets arm64-v8a. The current prototype targets Android API 32. The LSPosed API is compile-only and is not packaged into the APK; ShadowHook provides native symbol hooks.

# Quest Soundboard

An Android soundboard and LSPosed module for rooted Meta Quest headsets. It can play audio through the headset and, in selected apps, replace Java `AudioRecord` or native AAudio microphone capture with a soundboard clip.

## Download

Download the latest successful APK from the [Build Quest Soundboard APK workflow](https://github.com/funebunneoffical-eng/quest-soundboard/actions/workflows/build.yml): open a successful run, download the `quest-soundboard-debug` artifact, and extract `app-debug.apk`. The APK is an arm64 debug build; it is not a Quest Store app.

## Requirements

- A rooted Quest headset with **Magisk** installed and working.
- Zygisk enabled in Magisk. The app can check the setting but does not change it automatically.
- Internet access for the first LSPosed installation.
- Target apps must have microphone permission.

## Install and configure

1. Download the APK artifact to the headset. Open it from Downloads and approve Android's app-install prompts. If your file manager cannot install it, use a root shell:

   ```sh
   su -c 'pm install -r /sdcard/Download/Quest-Soundboard.apk'
   ```

2. Open **Quest Soundboard**, tap **Check / install LSPosed**, and approve its Magisk root request. It checks Magisk and Zygisk. If Zygisk is disabled, open Magisk, enable **Zygisk** in Settings, reboot, then run the check again.
3. When Zygisk is enabled, the app downloads the official LSPosed Zygisk module (v1.9.2), verifies its pinned SHA-256 checksum, and asks Magisk to stage the module. Tap **Reboot headset** when prompted.
4. After reboot, return to Quest Soundboard and tap **Check / install LSPosed** again. Tap **Open LSPosed Manager**, enable **Quest Soundboard**, then select the VR/chat apps where you want sound injection.
5. Ensure those target apps have microphone permission. Force-stop and reopen them after changing LSPosed scope.
6. Import a supported file with **Add audio**. Use **Play** for local playback or **Send to mic** to inject a supported WAV clip into scoped apps.

The app does not silently change Magisk settings or reboot the headset. You approve root access, enable Zygisk, and confirm reboot yourself. If you already have LSPosed installed, the setup check detects it and skips reinstalling.

## Audio files

The **Add audio** picker accepts files reported by Android as audio. **Play** uses Android's media decoder, so locally playable formats depend on the codecs available on the headset; common formats such as MP3, AAC/M4A, Ogg, and WAV generally work.

**Send to mic has stricter requirements.** It accepts only uncompressed RIFF/WAVE containing **little-endian PCM, 16-bit, mono or stereo**, with a sample rate from **8,000 to 192,000 Hz** and no more than **8 MB of PCM audio data**. The WAV container may include normal metadata chunks. Compressed WAV, MP3, AAC/M4A, Ogg, FLAC, 8-bit, 24-bit, 32-bit, and floating-point WAV files can be used for local playback when Android supports them, but cannot be sent to the mic directly. Convert them to the supported PCM WAV format first.

The clip is sent once. After its samples run out, the target app receives its real microphone input again. **Stop mic sound** stops the feed early. The soundboard clip is not played through the headset speakers while being injected.

## Compatibility and privacy

This is experimental, not a universal virtual microphone. Java `AudioRecord` and native AAudio blocking reads/data callbacks are hooked. Oboe is covered only when it selects AAudio. Apps using OpenSL ES, private/vendor capture APIs, or another unhooked path may continue to receive the real microphone. Test each app; compatibility has not yet been verified on a physical Quest headset.

LSPosed scope must include each target app, and that app must hold microphone permission. While a clip is active, the exported PCM provider allows callers with microphone permission to read that active clip.

## Troubleshooting

- **Root denied:** approve the Quest Soundboard request in Magisk and run setup again.
- **Zygisk disabled:** enable it in Magisk Settings, reboot, then run setup again.
- **LSPosed Manager is missing after installation:** reboot, return to Quest Soundboard, and run setup again to reveal the Manager button.
- **The app still hears the real mic:** check microphone permission, LSPosed activation and app scope; force-stop and reopen the target app. The target may use an unsupported audio backend.
- **A file plays but cannot be sent to mic:** convert it to the PCM WAV specification above.

## Building from source

GitHub Actions builds a debug APK on pushes to `main` and on manual workflow runs. The `quest-soundboard-debug` artifact contains `app-debug.apk`.

The project uses Java 17, Android SDK 35, NDK 26.1, and arm64-v8a native code. The LSPosed API is compile-only; ShadowHook provides native hooks.

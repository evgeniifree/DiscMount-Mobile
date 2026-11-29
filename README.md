# DiscMount Mobile

[![License: GPL v3+](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android-green)
![minSdk](https://img.shields.io/badge/minSdk-26-informational)

Copy files and folders from your unencrypted CD, DVD or Blu-ray data discs to Android shared storage. DiscMount Mobile is based on [DiscMount for Android TV](https://github.com/everywherei/Android-TV-BLURAY-DVD-CD-PLAYER) and keeps its playback engine and mounted-disc provider.

DiscMount talks SCSI/MMC directly to the drive over USB (Bulk-Only Transport) and reads UDF / ISO 9660 in user space, in the spirit of
MLUSB Mounter. Playback is handled by LibVLC.

> **Legal notice:** DiscMount is meant for discs **you own**. Handling copy-protected discs (CSS / AACS) may be restricted by law where you live.
> No keys are included or downloaded. Please read [`DISCLAIMER.md`](DISCLAIMER.md) before using or building it.

## Install and copy

1. Open the successful **Build APK** run for the branch or pull request in GitHub Actions. Download and extract **DiscMount-Mobile-debug-apk**. On a computer with `sha256sum`, run `sha256sum -c DiscMount-Mobile-debug.apk.sha256` in the extracted folder.
2. Install **DiscMount-Mobile-debug.apk** from Android Files or run `adb install DiscMount-Mobile-debug.apk`. Android identifies the mobile package as `dev.discmount.mobile`, which can be installed alongside the original `dev.discmount`.
3. Connect the USB drive, insert your data disc and allow USB access. **Mount** reconnects the drive. Tap a folder name to open it, use **Up** or Back to go up, and use the checkboxes to select items.
4. Tap **Copy selected** or **Copy whole disc**. **Select all** selects every item in the current folder. To reread each saved file and compare its SHA-256, enable **Verify SHA-256** before copying. The default checks the saved size.
5. In Android's folder picker, select or create a folder such as **Documents/DiscMount**. Android may disable the storage or Downloads root. Copying uses the picker grant and requires neither root nor the All Files Access permission.
6. Keep this app visible until the report appears. You can rotate the screen or tap **Cancel**. Leaving the app or locking the screen cancels the active export. The job cannot resume after the process ends.
7. Open the chosen destination in Files. The report shows verified items, skipped items, errors and any incomplete files the provider could not remove.

Copying preserves the hierarchy beneath the selection, including empty folders and Unicode names. If a name already exists, the app saves the new file or folder with a numbered suffix and shows its destination path in the report. Existing items are preserved. If the provider cannot report free space, the app shows this in the progress and report. A provider can still impose its own quota, naming rules or per-file size limit.

Mobile export covers unencrypted data discs. Audio CD, DVD-Video, Blu-ray Video and protected layouts are excluded. ISO image creation is outside version 0.1.

## Features

- **Drive support:** detects USB optical drives (Mass Storage, SCSI transparent command set, Bulk-Only), asks for USB permission, waits for the disc and identifies its type (CD / DVD / BD).
- **File systems:** ISO 9660 (+ Joliet) and UDF 1.02–2.60, including the Blu-ray **metadata partition**.
- **Disc detection:** shows whether the disc is an audio CD, data CD, DVD-Video, data DVD, Blu-ray video or data Blu-ray.
- **Audio CDs:** TOC and CD-TEXT, tracks read with `READ CD` and streamed as WAV on the fly, with playlist, next/previous.
- **Audio files:** mp3, flac, wav, ogg, m4a, aac, opus, ape, wv, dsf/dff and more, with a folder playlist.
- **Video and images:** built-in LibVLC player and image viewer.
- **DVD-Video (CSS):** *Play DVD movie* picks the longest title set in `VIDEO_TS` and plays it through [libdvdcss](https://www.videolan.org/developers/libdvdcss.html).
- **Blu-ray (AACS):** *Play Blu-ray movie* picks the main playlist and decrypts `.m2ts` streams on the fly using **your own `KEYDB.cfg`** (see below).
- **Files app integration:** a `DocumentsProvider` exposes the mounted disc to Android's file picker, so VLC and other apps can open files on it.
- **11 interface languages:** English, Français, Deutsch, 日本語, Español, Italiano, Nederlands, Português, 한국어, Русский, Català. Open the top-right menu to switch. The new copy controls and report support Russian and English, with English as fallback.
- **Built-in file browser:** *Browse files* opens video, audio and image files from internal storage or a USB drive; the KEYDB.cfg import also uses it.

<img src="https://i.imgur.com/BiwxWyN.jpeg" alt="DiscMount screenshot" width="100%">

Video demo: https://youtu.be/kLmdMa___uI?si=bYNfJQtAp-3qLaYO

## Blu-ray and `KEYDB.cfg`

1. Open the top-right menu, tap **Import KEYDB.cfg** and pick your key file, or use `/sdcard/Android/data/dev.discmount.mobile/files/KEYDB.cfg` where Android permits access.
2. Insert the disc and mount the drive. DiscMount computes the disc hash (SHA-1 of `AACS/Unit_Key_RO.inf`) and looks it up in your file.
3. If the entry contains a **VUK** (`V`) or **unit keys** (`U`), the streams are decrypted on the fly and the disc plays.

Limitations:

- Only entries with a VUK or unit keys work. Entries with only a media key (`M`/MEK) do not, because there is no AACS drive authentication.
- No BD+ support.
- **Ultra HD Blu-ray (AACS 2.0) is experimental:** it only works if your `KEYDB.cfg` has a VUK (or unit keys) for the disc, and it assumes the bulk stream encryption is the same as AACS 1.0. It has not been verified on real UHD discs. DiscMount has no AACS 2.0 drive authentication, so a drive that can read UHD discs (e.g. one with custom firmware) is needed. 4K/HDR output depends on your device and LibVLC.
- The AACS code is original and was tested with synthetic data and on real Blu-ray discs by the author; coverage of all disc types is not guaranteed.
- DiscMount ships **no keys**. You are responsible for obtaining a key file lawfully, for discs you own.

## HDR and playback engines

DiscMount has two playback engines:

- **VLC** (LibVLC): plays almost everything, including every audio format and disc subtitles, but LibVLC 3.x does not signal HDR to the TV.
- **HDR engine** (AndroidX Media3 / ExoPlayer): decodes through MediaCodec and hands the video colour information to the TV, so HDR10, HDR10+, HLG and Dolby Vision (base layer) can switch the display to HDR. It only plays the audio formats your device supports (e.g. AC-3/E-AC-3/DTS, not TrueHD/DTS-HD) and has no disc subtitles.
  Single-layer Dolby Vision (profile 8) is detected in disc streams and sent to the Dolby Vision decoder; dual-layer discs (profile 7) play their HDR10 base layer. The built-in file browser (root of the system, USB drives) opens local video, audio and image files and picks your KEYDB.cfg; it needs the "all files access" permission to see the whole system.
  The HDR format is chosen automatically (HDR10+ when the stream carries it and the TV reports support, otherwise HDR10, HLG or Dolby Vision) and the player reports which one is active. If a Dolby Vision decoder fails, it falls back to the HDR10 base layer. For UHD it asks the TV for a 4K display mode when the output is lower, and sizes its buffer to the device memory.

Ultra HD Blu-ray discs start in the HDR engine. You can switch engines at any time (same position) from the **Video / HDR** menu of the on-screen controls. If the HDR engine fails, the app falls back to VLC automatically.

## Remote control

| Key | Playing (controls hidden) | Controls visible |
|---|---|---|
| **↓ / ↑ / MENU / INFO** | Show the controls | Move between the timeline and the buttons (MENU/INFO hide them) |
| **← / →** | Show the timeline and skip ±10 s (hold to go faster, up to 2 min) | On the timeline: seek; on the buttons: move |
| **OK** | Play / pause | Press the focused control (on the timeline: play / pause) |
| **Back** | Exit | Close the menu, then the controls |
| Media keys | Play/pause, ±30 s, previous/next, stop | Same |

The control bar has a timeline, previous/next, ±10 s, play/pause and the menus **Audio**, **Subtitles**, **Video / HDR** (engine and the HDR format in use), **Speed** and **Info** (engine, video/audio codec, HDR, display, frames, position). It hides itself after 6 seconds while playing and stays visible while paused.

## Requirements

- An ARM Android device (Android 8.0+, `minSdk` 26) with USB host support.
- A USB DVD/Blu-ray drive that works as a standard Mass Storage (Bulk-Only) device. Drives that need extra power may require a powered USB hub or a drive with its own supply.
- To build: JDK 17, Android SDK (compileSdk 35) and NDK/CMake (for the CSS bridge), or just a GitHub account and Actions.

## Building

### GitHub Actions (no local setup)

The workflow [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) runs for pull requests, main pushes and manual dispatch. It runs the core and exporter tests, Android lint and the debug build, then uploads **DiscMount-Mobile-debug-apk** with the APK and its SHA-256.

### Android Studio / Gradle

```sh
sh tools/fetch_libdvdcss.sh     # downloads libdvdcss (pinned commit) and applies the DiscMount patch
gradle :app:assembleDebug       # or open the folder in Android Studio and run "app"
adb install app/build/outputs/apk/debug/app-debug.apk
```

`tools/fetch_libdvdcss.sh` is required: libdvdcss is **not** stored in this repository.

### Core tests (no Android needed)

```sh
python3 -m pip install pycdlib==1.14.0
python3 tools/gen_test_images.py core/build/test-images
gradle :core:selfTest :core:exportSelfTest -PimagesDir=core/build/test-images
```

This builds the pure-Kotlin core, generates ISO / Joliet / UDF test images, reads them through a fake USB device and checks the SHA-256 of every file.
The AACS, `KEYDB.cfg` and Blu-ray playlist parsers are covered by synthetic tests in `core/src/test/kotlin/dev/discmount/core/AacsTest.kt`.
The export tests use a fake disc and storage provider. For hardware acceptance and the upstream source reference, see [the acceptance report](docs/MOBILE_ACCEPTANCE.md).

## Project layout

| Path | Contents |
|---|---|
| `core/` | Pure Kotlin/JVM (no Android): block devices, UDF/ISO 9660, USB Bulk-Only transport, SCSI/MMC commands, CD audio, AACS + `KEYDB.cfg` + MPLS parsing |
| `app/` | Android app: activities, USB transport, player, `DocumentsProvider`, i18n/flags, JNI bridge |
| `app/src/main/cpp/` | CMake build, JNI bridge and SCSI-over-USB replacement for libdvdcss's `ioctl.c` |
| `tools/` | libdvdcss fetch script, test image generator, test runner |

## Known limitations

- Bulk-Only Transport only (no UAS); no UDF virtual partitions (VAT), Rock Ridge or sparable-sector remapping.
- SACD discs cannot be played (protected format); `.dsf`/`.dff` files can, if LibVLC supports them.
- Disc menus are not supported: DVD and Blu-ray play the main title directly.
- `AndroidUsbTransport.CHUNK` (16 KiB) can be raised for more speed on drives that allow it.
- Real-world testing so far is limited; expect rough edges with some drives. Issues and pull requests are welcome.

## Contributing

Bug reports and pull requests are welcome. Please do **not** post keys, `KEYDB.cfg` files, host certificates or links to them in issues or pull requests.
By contributing you agree that your contribution is licensed under GPL-3.0-or-later, like the rest of the project.

## License

DiscMount is free software: you can redistribute it and/or modify it under the terms of the **GNU General Public License as published by the
Free Software Foundation, either version 3 of the License, or (at your option) any later version**. See [`LICENSE`](LICENSE).

The app links against **libdvdcss** (GPL-2.0-or-later) and **LibVLC** (LGPL-2.1-or-later), so a built APK is a GPL work: if you distribute it, you must
also make the corresponding source available. Third-party components and trademarks are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
Legal and usage notes are in [`DISCLAIMER.md`](DISCLAIMER.md).

DiscMount is provided without any warranty and is not affiliated with VideoLAN, Google, the DVD Forum, the Blu-ray Disc Association or AACS LA.

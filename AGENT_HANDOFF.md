# Agent handoff

## Current state (milestone 1)

- **Branch:** `claude/vibrant-clarke-k5bcr7` (default branch `main` is the untouched initial commit).
- **Work:** see the commit log on this branch; the milestone-1 commit is the first one after `27173cd`.
- **Target device:** OnePlus 15 (CPH2749), Android 16 / API 36, SM8850 (Snapdragon 8 Elite Gen 5),
  Adreno 840, Hexagon v81. Taken from the owner's LODNARB project reference, 14 Dec 2026. Not
  re-measured here.

### What exists

- `yue2-core`: Kotlin ports of upstream YuE2 `protocol.py` and `skills/yue2-music/scripts/abc_tools.py`
  (Apache-2.0; attribution in file headers and NOTICE). Lyrics checks, song preflight, a diagnostics
  model (step START/OK/FAIL events as JSON lines), and an original sample song.
- `yue2-runtime`: FastRPC capability probe (`dlopen libcdsprpc.so`, `remote_handle_control
  DSPRPC_GET_DSP_INFO` on CDSP: arch, unsigned PD, HVX, VTCM, HMX). It runs nothing on the DSP.
  Also a device report and a diagnostics store (`files/diagnostics/session-*.jsonl`, flushed per
  line; previous-session unfinished-step detection; crash handler; zip/clipboard/Downloads export).
- Identity (owner decision, 15 Dec 2026): application id `com.postcog.yue2`; Kotlin packages
  `com.postcog.yue2.core`, `com.postcog.yue2.runtime`, `com.postcog.yue2.lab`. The first APK the
  owner installed (build 0, `io.github.lodlock.yue2.lab`) is a different app and can be uninstalled.
- `app` (YuE2 Lab): device check, song input (style, lyrics, ABC, mode, seed), check song, strip
  chords, prompt preview, file open, diagnostics export.
- CI: `.github/workflows/android.yml` builds, runs tests, uploads artifacts and publishes the
  `dev-latest` pre-release (`yue2-lab.apk`).

### Verified results (cloud container, not the phone)

| Check | Result |
|---|---|
| `./gradlew test` | 42 tests, 0 failures: yue2-core 38 (including upstream parity over 450 fixtures, 177 valid, with identical verdicts, error texts, reports and chord-stripped output), yue2-runtime 4 |
| Native build | `libyue2probe.so` arm64-v8a, exports both JNI symbols, needs only libdl/liblog/libm/libc |
| APK | `:app:assembleDebug` OK; minSdk 28, targetSdk 36; `uses-native-library libcdsprpc.so` present; signed with the dev key |
| Upstream accepts the sample ABC | yes (upstream `abc_tools.parse`: 8 bars, 240/11 s) |
| CI on GitHub | run #2 (`f2e0589`): all steps passed; `dev-latest` pre-release holds `yue2-lab.apk` (7,023,715 bytes, `com.postcog.yue2`, versionCode 3, dev-key signature SHA-256 `b5970d79…c93b`), checked by downloading the asset through the API. Run #1 (`eb79a21`) was cancelled by the next push. |
| On the phone | **not verified.** The owner installed an early build-0 APK (old app id); the `com.postcog.yue2` build and its device-check log are not yet reported. |

Nothing here shows NPU execution: the probe only reads capabilities.

### Toolchain

JDK 21.0.13 (container) / Temurin 21 (CI); Gradle 9.9.4 (wrapper); AGP 9.5.3 (built-in Kotlin);
Kotlin 2.4.21; Android platform 36 (+36.1 installed), build-tools 36.0.0/36.1.0, NDK 30.0.16248370,
CMake 4.1.2; androidx.core 1.17.0; org.json 20261213 (tests only).

### Workspace note

Outside the repository the cloud session used these paths, all of them container-local and
temporary: the Android SDK at `/opt/android-sdk`, the Gradle cache in `~/.gradle`, and a scratch
directory for upstream reference clones (YuE, geode for reading only, GenieX, quic/fastrpc,
yue2.cpp, llama.cpp docs) and the fixture generator script. Nothing was written to the Vesta repository.

## Blocked / needs the owner

1. Run **Device check** and **Check song** on the phone, then send the copied log.

## Next action

M2: ordinary ABC to native-dialect conversion, using synthetic fixtures only; no private song
material is needed. In parallel, pin yue2.cpp and llama.cpp revisions and inventory the YuE2
model assets (variants, sizes, hashes, licences) for M3.

# YuE2-Android

Offline [YuE2](https://github.com/multimodal-art-projection/YuE) song generation on Android
Snapdragon phones, using the Hexagon NPU where it can. It is built as reusable libraries so it
can later become LODNARB's music module.

What sets it apart: you can give YuE2 **your lyrics and your own ABC melody at the same time**,
and it sings your tune instead of inventing one. This is YuE2's native "score-conditioned"
mode (`cot = full` with a chord-annotated ABC, or `cot = melody` with a chord-free ABC).

> **Status: milestone 1.** Song input, ABC checking, the device/NPU check and the diagnostics
> log work. No audio is generated yet: the inference engine is the next milestone. See
> [docs/ROADMAP.md](docs/ROADMAP.md).

## Get the test app

Open on your phone:
**https://github.com/lodlock/YuE2-Android/releases/download/dev-latest/yue2-lab.apk**

That link holds the latest published test build; it is replaced only when a build is asked for. See [docs/TESTING.md](docs/TESTING.md) for
what to test and how to send the results back.

## Layout

| Module | What it is |
|---|---|
| `yue2-core` | Pure Kotlin, no Android: YuE2's request protocol, the native-ABC toolkit (validate, inspect, strip chords, compare), lyrics checks, song preflight, diagnostics model. Unit-tested on any JVM. |
| `yue2-runtime` | Android library: device and NPU probe (FastRPC, no Qualcomm SDK needed), on-device diagnostics log and export. Will host the inference engine. |
| `app` | "YuE2 Lab", the standalone test app. |

LODNARB will later depend on `yue2-runtime` (which brings `yue2-core`) through a thin Expo/React
Native module.

## Build

JDK 21 and the Android SDK (platform 36, NDK 30.0.16248370, CMake 4.1.2):

```sh
./gradlew test :app:assembleDebug
```

CI (`.github/workflows/android.yml`) does the same and publishes the APK, but only
for a push whose last commit message contains `[apk]`.

## Licence

MIT (see `LICENSE`). Ported parts keep their Apache-2.0 notices (see `NOTICE`). The YuE2 model
weights are CC BY-NC 4.0 and are not in this repository.

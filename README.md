# YuE2-Android

Offline [YuE2](https://github.com/multimodal-art-projection/YuE) song generation on Android
arm64 Android phones, using the Hexagon NPU on Snapdragon phones where it can (other phones use the CPU). It is built as reusable libraries so it
can later become LODNARB's music module.

What sets it apart: you can give YuE2 **your lyrics and your own ABC melody at the same time**,
and it sings your tune instead of inventing one. This is YuE2's native "score-conditioned"
mode (`cot = full` with a chord-annotated ABC, or `cot = melody` with a chord-free ABC).

> **Status: test app.** It makes whole songs on the phone (tested on one model, a OnePlus 15: a 2:40 song in about
> eight minutes on the NPU). The screens are still a plain test bench. See [docs/ROADMAP.md](docs/ROADMAP.md).

> **Heat:** making songs is heavy work and the phone gets hot, above all with several songs in a row, long songs, or while
> charging. Let it cool between songs. By default the app slows down when Android reports heat and pauses when it is severe.

## Get the test app

> **Temporarily unavailable.** APK downloads are paused until the redistribution clearance for the Hexagon NPU
> libraries inside the APK is settled (see [docs/ROADMAP.md](docs/ROADMAP.md)). The former `dev-latest` download link
> no longer works. A new link will be given here when downloads return.

See [docs/TESTING.md](docs/TESTING.md) for what to test and how to send the results back.

## Layout

| Module | What it is |
|---|---|
| `yue2-core` | Pure Kotlin, no Android: YuE2's request protocol, the native-ABC toolkit (validate, inspect, strip chords, compare), lyrics checks, song preflight, diagnostics model. Unit-tested on any JVM. |
| `yue2-runtime` | Android library: the engine (yue2.cpp on the NPU, in its own process), model downloads, the song library, and `Yue2Studio`, the API a host app uses ([docs/MODULE.md](docs/MODULE.md)). |
| `app` | "YuE2 Lab", the standalone test app. |

LODNARB will depend on `yue2-runtime` (which brings `yue2-core`) through a thin Expo/React Native module; the app
here is the module's first host and uses the same API.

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

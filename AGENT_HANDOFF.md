# Agent handoff

## Current state: milestone 3 (engine on CPU), code done, phone run pending

- **Branch:** `claude/vibrant-clarke-k5bcr7`. M3 commits: `c88fa88` (engine build, engine process,
  core engine/model code) and the app commit after it (model install, Generate UI).
- **Engine:** `third_party/yue2.cpp` is a git submodule pinned at `1c5453a75dc8a52176dcb4dba21e5398bdd5e142`
  (MIT, 14 Dec 2026). Its `ggml` submodule is at `9b044a1dabb929ba14444fab3fdff5ddebe067ee`. It is
  compiled unmodified: CPU backend only, Release `-O3`, `armv8.2-a+dotprod+fp16+i8mm`, static, no
  OpenMP, into `libyue2engine.so` (23.4 MB unstripped in the debug APK). It needs only liblog,
  libandroid, libm, libdl and libc.
- **JNI** (`yue2-runtime/src/main/cpp/yue2_engine_jni.cpp`): it captures stderr through a pipe and
  forwards it line by line, supports cancel, and returns result JSON. It writes `song.mp3|wav`,
  `song.abc` (the score) and `song.json` (upstream's replay request) under `files/outputs/<time>/`.
- **Process model:** `Yue2EngineService` runs in `:yue2engine` and talks over a Messenger.
  `Yue2EngineClient` logs every step: `engine.request` (sizes and hashes only), `engine.bind`,
  `engine.line` (redacted), `engine.stage`, `engine.problem`, `engine.result` and `engine.died`.
  The engine process ends itself after each job. `LabApp` does nothing in the engine process.
- **Models:** `ModelManifest` pins `Serveurperso/YuE2-GGUF` at revision
  `e630f2b8f6aedf8254c3186438633c1b5eeaf80a` (sizes and SHA-256 in the file; weights CC BY-NC 4.0).
  `ModelInstaller` downloads only when the user asks. It resumes with HTTP Range, verifies SHA-256
  before accepting a file, imports through SAF by size and hash, and invalidates a file if it
  changes. Hugging Face redirects downloads to `us.aws.cdn.hf.co`.
- **App:** section 3 Models (download, verify, delete, import, cancel, free space) and section 4
  Generate (backbone, duration, flow steps, mp3/wav16, score-length button, memory estimate,
  progress, cancel, play, share audio and score). A foreground keep-alive service (`dataSync`, or
  `mediaProcessing` on API 35+) plus a partial wake lock run while a job runs, and the screen is
  kept on while the app is visible.

### M3 verified results (cloud container)

| Check | Result |
|---|---|
| `./gradlew test` | 61 tests, 0 failures (build 8): yue2-core 50, yue2-runtime 11. The runtime tests include a local HTTP server checking Range resume, hash rejection, marker invalidation and import rejection |
| Native build (NDK 30, arm64) | `libyue2engine.so` builds, exports the 3 JNI symbols; `.cxx/Release` uses `-O3` and the i8mm march |
| APK | `:app:assembleDebug` OK; the merged manifest has `Yue2EngineService` with `process=":yue2engine"`; both native libraries are in `lib/arm64-v8a` |
| CI | run #5 (`c88fa88`) passed with submodules |
| Host engine run (x86-64 container, 4 cores, so yue2.cpp used 2 threads) | The same `yue2_engine_jni.cpp` was built for Linux with the JDK's JNI and called from a Java harness that used `yue2-core`'s `EngineRequest` (sample song, `cot=full` with ABC, 10 s, 8 steps, Q5_K_M + VAE F32, both SHA-256 verified against the manifest). Result `ok`: a 10.0 s, 48 kHz stereo MP3 (128 kbps), mean -14.1 dB; the spectrogram shows structured music, but nobody has listened to it. Timings: LM load 1.2 s, prefill 2.6 s, semantic 33 s (133 ms/token), NAR 4.9 s/step, VAE 10.8 s, 86 s in total. KV 224 MB at max_seq 2048. Peak RSS 3.27 GB (includes the JVM and mapped model pages). Cancel at 15 s stopped at AR step 88 with `{"ok":false,"stage":"cancelled"}`. Every line parsed to the expected stage. This was not run on Android. |
| On the phone | **Run 1 done** (build 7, see below): owner's own song, 30 s, 32 steps, Q5_K_M, CPU 4 threads: generated and played. |

### Physical evidence: first generation on the OnePlus 15 (build 7, session 20261214-230212-6cf1)

| Item | Result |
|---|---|
| Downloads | Q5_K_M: 2,622,936,832 bytes in 1,203 s (2.2 MB/s, one connection), SHA-256 verified in 2.0 s. VAE: 530 MB in 14.7 s (36 MB/s), verified in 0.34 s. Both were redirected to `us.aws.cdn.hf.co`. |
| Request | The owner's song (style 571, lyrics 2,088, ABC 3,715 chars), `cot=full` with its own ABC, 30 s, 32 steps, mp3, max_seq 5120 (KV 560 MB) |
| LM | Load 1.5 s. Prompt prefill: 3,731 tokens in 198 s (18.8 tokens/s). Semantic: 750 tokens at 204 ms/token |
| NAR | Chunk 1: 693 frames, 32 steps in 3,272 s (88 s per step, rising to 112 s). Chunk 2: 57 frames, 286 s (8.9 s per step). The LM was reloaded in between (3.1 s). Total 3,559 s = **89% of the run** |
| VAE | 2 tiles, 59.8 s |
| Total | **3,982 s (66 min) for 30.0 s of audio**; MP3 480,000 bytes, played. Result `ok`, `truncated: true`, `score_generated: false` |
| Diagnostics | Every stage was logged and parsed; no song text in the log |

Not measured in that run: memory use, thermal state, core clocks. Build 8 samples these every 30 s.

Owner's listening check (15 Dec 2026): the 30 s from their own lyrics and ABC followed **the proper
melody and chords**. This is the owner's own judgement, not a measurement; nobody else has
listened to the audio.

### Physical evidence: CPU thread comparison (build 8, session 20261215-011459-15b6)

Quick speed test: built-in sample, `cot=full` with ABC, 5 s, 8 steps, Q5_K_M, charging, screen on,
thermal status "none" throughout, battery 32.9 to 34.1 °C.

| Threads | Total | Prompt (268 tokens) | Token decode | NAR per step | VAE | Busy cores | Peak RSS |
|---|---|---|---|---|---|---|---|
| 4 (upstream default) | 112.7 s | 9.8 s (27.3/s) | 63 ms | 10.4 s | 7.6 s | 3.6 to 4.0 | 2,878 MB |
| 6 | 75.2 s | 7.0 s (38.5/s) | 50 ms | 6.6 s | 4.7 s | 5.2 to 6.0 | 2,882 MB |
| 8 | **67.1 s** | 5.6 s (47.8/s) | 61 ms | **5.6 s** | 4.3 s | 6.5 to 7.6 | 3,242 MB |

- 8 threads is fastest overall (1.68x faster than upstream's 4), because the NAR dominates.
  Token decode alone is best at 6 threads. The app default is now 8.
- Sampled clocks: the 6-core cluster ran at 2,227 to 2,361 MHz (max 3,628) and the 2-core
  cluster at 883 to 1,632 MHz (max 4,608), with thermal status "none". Under sustained all-core
  load the phone keeps clocks well below the peak. This is a power policy, not overheating.
- Estimate for the owner's 30 s run at 8 threads: about 40 min instead of 66. CPU alone will not
  get close to real time. That makes M4 (NPU/GPU) necessary.


## Milestone 1 record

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
| On the phone | Build 2 (`f2e0589`) installed and run by the owner on the OnePlus 15, session `20261214-212236-772e`; log pasted into the chat. See "Physical evidence" below. |

Nothing here shows NPU execution: the probe only reads capabilities.

### Physical evidence: OnePlus 15, build 2, 14 Dec 2026

The owner ran this on the phone. The values are FastRPC capability answers, not proof that
anything executed on the NPU.

| Item | Reported |
|---|---|
| SoC | `SM8850` (QTI), board `canoe`, soc_id 660, Android 16 / API 36, kernel 6.12.58 |
| CPU | 8 cores, max 6 x 3628 MHz + 2 x 4608 MHz |
| RAM | 15,111 MB total, **3,794 MB available at probe time**; memoryClass 256 / large 512 MB (Java heap only) |
| GPU | Vulkan 1.4.0; `libOpenCL.so` present |
| FastRPC | `libcdsprpc.so` loads from the app (declared via `uses-native-library`) |
| CDSP answers (rc 0 for all) | ARCH_VER `0x8081` (v81), UNSIGNED_PD 1, HVX_128B 8, VTCM page 8 MiB x 1, DOMAIN_SUPPORT **0**, HMX depth/spatial **0**, async FastRPC 0 |
| Song preflight | The owner's own song (native ABC with Vocal + Ins melodies and chords, about 163 s, `cot=full`) passed with no errors. Only the content-free summary is in the log. |

Corrections made after this evidence (Y-5):
- DOMAIN_SUPPORT = 0 does not mean "no cDSP", because the domain answers every other query.
- HMX = 0 means "not reported", not absent.
- Empty [Intro]/[Interlude]/[Outro] sections are informational, not warnings.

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

1. Decide whether a public APK may include the Hexagon-built DSP library (see Next action 2).

## Next action

1. M4: the bundled ggml (yue2.cpp's fork, 9b044a1) contains `ggml-hexagon` (HMX f16/w8a8 matmul,
   flash attention, Q5_K dequantisation to fp16) and `ggml-opencl` (Adreno). Build them with
   `ghcr.io/snapdragon-toolchain/arm64-android:v0.8` (NDK, Hexagon SDK 6.7, OpenCL SDK) in CI,
   then load `libggml-htp-v81.so` from the APK's native library directory (unsigned PD; the phone
   reports UNSIGNED_PD=1).
2. Distribution clearance for the Hexagon-built DSP library is a separate row and is still pending.
   Precedent: Qualcomm's GenieX (BSD-3) builds the same preset and ships `libggml-htp-v*.so` in
   its releases.
3. M4: build ggml's Hexagon backend with the Snapdragon toolchain image in CI and measure it per
   stage. Never label a run "NPU" unless that stage actually ran on the NPU.

# Development index

Where things are and where each kind of record lives. Branch: `claude/vibrant-clarke-k5bcr7`.

| Record | File |
|---|---|
| Rules for any agent working here | [AGENTS.md](AGENTS.md) |
| Latest state, exact results, next action | [AGENT_HANDOFF.md](AGENT_HANDOFF.md) |
| Plan, engine research, licences | [docs/ROADMAP.md](docs/ROADMAP.md) |
| Known bugs and open issues | [docs/BUGS.md](docs/BUGS.md) |
| Phone install / test / report steps | [docs/TESTING.md](docs/TESTING.md) |
| Using YuE2 as a module (host API) | [docs/MODULE.md](docs/MODULE.md) |
| Hexagon NPU licensing audit (per component) | [docs/licensing/HEXAGON.md](docs/licensing/HEXAGON.md), GenieX alternative: [docs/licensing/GENIEX.md](docs/licensing/GENIEX.md) |
| Third-party attribution | [NOTICE](NOTICE), [third_party/](third_party) |
| Dev signing key (public, dev only) | [keystore/README.md](keystore/README.md) |

## Modules

| Module | Role | Maps to the LODNARB reference's proposed shape |
|---|---|---|
| `yue2-core` | Pure Kotlin/JVM: YuE2 protocol, native-ABC toolkit, lyrics checks, preflight, diagnostics model | core-api + abc |
| `yue2-runtime` | Android library: NPU/device probe (JNI), diagnostics store, yue2.cpp engine (JNI, `:yue2engine` process service + client), model installer | android-engine + native-runtime |
| `third_party/yue2.cpp` | Pinned submodule (MIT); a build-time copy of `src/` gets small patches (threads, placement report) | native-runtime |
| `yue2-runtime` `studio/Yue2Studio` | The module's API: models, songs, queue, pause and continue, library, state; the host implements `Yue2Host` ([docs/MODULE.md](docs/MODULE.md)) | core-api (host adapter) |
| `yue2-runtime` `library/SongLibrary` | Finished songs on disk: list, details, load inputs back, delete | android-engine |
| `app` | Standalone test app "YuE2 Lab" (application id `com.postcog.yue2`) | standalone-app |
| `yue2-core/src/test/resources` | Parity fixtures generated from upstream's Python tool | test-fixtures |

## Milestone status

Status rows are kept separate, as the project's governance requires: source tests, native build,
APK build/signature, installed app, physical inference, resource acceptance, distribution
clearance and integration acceptance are different things.

| Milestone | Source tests | Native build | APK build | Installed on phone | Physical result |
|---|---|---|---|---|---|
| M1 foundation | pass (cloud, JDK 21) | pass (NDK 30) | pass, dev-signed (CI run #2) | build 2 installed on OnePlus 15 | capability probe and preflight ran; NPU v81 + unsigned PD reported (no NPU execution yet) |
| M2 ABC import | not started | | | | |
| M3 engine on CPU | pass (61 tests) | pass (yue2.cpp CPU, NDK 30, thread patch) | pass (CI) | build 7 and 8 installed | 30 s generated and played (66 min, 4 threads); speed test 67 s at 8 threads |
| M4 NPU | pass (63 tests); host CPU run checks fallback + placement | pass (ggml-hexagon + HTP v73–v81 skels, Hexagon SDK 6.7.0.1) | pass (CI run #11) | build 11 installed | speed test on HTP0: 11.2 s vs 67 s on CPU; LM 126/127, NAR 144/144, VAE 6/6 matmuls on the NPU |
| M4 fixes (build 15/16) | pass (69 tests) | pass (local, patched ggml with NPU sine) | pass (CI run #15 `ef000a9`, #16 `e975c9d`) | build 16 installed | speed test 10.5 s; 167 s Q8_0 song in 535 s (Sustained, moderate heat); LM head matmul still on CPU; ending repeats then cuts (Y-23) |
| M4 build 17+ (head window, VAE split, FLAC, ending fade, two NPU sessions) | pass (118 tests); host split check bit-identical; outro redraw keeps the outro in 40 of 40 on GPU (Y-23), score from a recording checked on one song on the host; both not tested on the phone | pass (local) | CI runs #17–#22 pass (`04da4a5`) | build 21, then local builds installed | speed test: one session 6.8–8.7 s, two sessions 6.7–8.4 s, no LM/NAR matmul on the CPU; FLAC 16/24 decode; 190 s Q8_0 song in 582 s on one session, thermal moderate, repeats the last chorus and two verses before ending (Y-23); 360 s on two sessions cancelled at thermal severe; with the first end push it ended at 165.2 s (score 162.6 s), chorus back at 162 s; stricter rule host-tested only |
| M5 | not started | | | | |

Distribution clearance of the Hexagon DSP libraries in the APK: **pending** (see docs/ROADMAP.md).
Resource acceptance and integration acceptance: not assessed.

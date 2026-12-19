# Roadmap

Goal: offline YuE2 on an Android Snapdragon phone (first target: OnePlus 15, CPH2749, Android 16,
SM8850 / Snapdragon 8 Elite Gen 5, Adreno 840, Hexagon v81), using the Hexagon NPU where it helps, with **lyrics + your own ABC melody** as a first-class
input, packaged so LODNARB can import it later. MIT for as long as we can.

## How YuE2 makes a song

1. **Language model (YuE2-3B, autoregressive).** It reads the style and lyrics. Then it either
   writes an ABC score or follows the score you supply. After that it writes semantic codec
   tokens, 25 per second.
2. **Flow-matching stage (NAR).** It turns the codes into latents (32 midpoint ODE steps).
3. **VAE decoder.** It turns the latents into 48 kHz stereo.

Supplying your ABC skips the planning part of step 1. The prompt is closed with your score
(`<abc> … </abc>` then music start), so the model sings your melody. Use `cot = full` for an
ABC with chords and `cot = melody` for one without. This is upstream behaviour, ported in
`yue2-core/.../protocol/YuE2Protocol.kt`.

## Milestones

- [x] **M1: pipeline, ABC toolkit, device check.** Builds on GitHub, installs from Releases,
  Kotlin port of upstream's ABC tools (parity-tested against the Python original), preflight
  checks of lyrics + ABC + mode, NPU capability probe, step-by-step diagnostics log with export.
- [ ] **M2: ABC import.** Convert ordinary ABC (single voice, `L:1/8`, titles, `M:C`, and so on)
  into YuE2's native two-voice dialect, with a clear report of anything that cannot be converted
  exactly. Also MIDI preview of a score and transposition.
- [x] **M3: engine on CPU** (30 s generated on the OnePlus 15, build 7). yue2.cpp (pinned submodule,
  MIT) is compiled into `libyue2engine.so` and runs in its own `:yue2engine` process. The app
  downloads or imports the pinned GGUF files (SHA-256 checked), generates with progress, cancel,
  playback and sharing, and logs every stage. Done when a song is generated on the OnePlus 15.
- [ ] **M4: NPU** (first phone runs in build 11: a 167 s song in 504 s; fixes in build 15). ggml-hexagon is built in CI with
  the Hexagon SDK from the Snapdragon toolchain image. The engine has a device choice: Automatic
  (NPU, else CPU with a FALLBACK line), NPU only (strict: fails at stage "device") and CPU only.
  Each stage logs a `[Placement]` line with its operations per backend, so a stage is called NPU
  only when its work ran there. Build 15: the VAE's sine runs on the NPU (our ggml patch,
  third_party/patches), an NPU power setting with a heat warning, a pre-flight check against the
  NPU memory window, and the CPU matmuls named in the log. Build 16 on the phone: 167 s at Q8_0
  in 535 s on Sustained, thermal moderate. Build 17: the music-token LM head and the long VAE
  broadcasts moved to the NPU (yue2 src patches), FLAC output, and a fade-out when the length cap
  cuts a song, and two NPU sessions (patch yue2-two-sessions: the backbone split by layer
  across HTP0 and HTP1, each with its own ~3.2 GB window; Automatic uses it only when one session
  is too small, so Q8_0 can reach 6 min). Next: confirm on the phone, then BF16/fp16 weights and
  the OpenCL GPU backend for comparison.
- [ ] **M5: LODNARB module.** A versioned, typed job API (probe capabilities, validate assets,
  create ABC / song jobs, observe, cancel, release, get result) that the host adapts; the host
  supplies storage, permission policy, resource admission and model-source adapters. Then an Expo/React Native module wrapping `yue2-runtime`, with a small
  JS/TS API: check, plan, generate, progress and cancel.

## Engine choice (research so far)

| Option | Licence | Fit |
|---|---|---|
| [yue2.cpp](https://github.com/ServeurpersoCom/yue2.cpp) | MIT | Full YuE2 in GGML (LM, NAR, VAE), already takes `abc` in the request. Can be built against another ggml tree. **Lead candidate for M3.** |
| llama.cpp ggml + Hexagon backend (`ggml-hexagon`) | MIT | NPU kernels for v73/v75/v79/v81. Built with the public Snapdragon toolchain image (`ghcr.io/snapdragon-toolchain/arm64-android`), so CI can build it without anyone downloading the Hexagon SDK by hand. yue2.cpp + this ggml is the **lead candidate for M4.** |
| [GenieX](https://github.com/qualcomm/GenieX) | BSD-3 | Easy NPU LLM runtime (`com.qualcomm.qti:geniex-android` on Maven Central). Officially SM8750/SM8850. Its Android API is text in, text out: it does not expose token ids or logits, which YuE2 needs (special tokens, codec-only sampling, two-branch CFG). It also does not cover the NAR and VAE stages. Good for LODNARB's chat models, but a weak fit for YuE2 unless its C++ SDK gives token-level control (to check). |
| Upstream YuE2 (Python/PyTorch) | Apache-2.0 | The reference: protocol, defaults and ABC tools are ported from it. Not runnable on a phone as is. |
| geode | AGPL-3.0 | **Reference only, no code taken.** Copying it would make this project and LODNARB AGPL. |

## Licences to keep in view

- **Hexagon DSP libraries: distribution clearance PENDING.** The public APK includes
  `libggml-htp-v73/v75/v79/v81.so`, built from MIT ggml-hexagon sources with Hexagon SDK Community Edition 6.7.0.0
  (owner's decision, 15 Dec 2026: "option 1"). The per-component audit (18 Dec 2026) is in
  [docs/licensing/HEXAGON.md](licensing/HEXAGON.md): the generated FastRPC glue is BSD-3-Clause-Clear (QAIC), the
  logging helper and the CPU-side headers have BSD-3-Clause equivalents in qualcomm/fastrpc, but a few inlined helpers
  from proprietary DSP headers, two compiler startup objects and the compiler's output terms still need the SDK
  agreement (stripped from the CI package) or Qualcomm's written permission. llama.cpp's and GenieX's public builds
  show normal usage, not permission. Needed before LODNARB or any store release.
- **The NPU is optional.** The app is for compatible arm64 Android phones of any make; without Qualcomm's FastRPC
  driver the engine falls back to the CPU (logged). Keep CPU, GPU and future vendors' backends possible.

- Code here: MIT. Ported upstream files keep Apache-2.0 notices (see `NOTICE`).
- **YuE2 model weights: CC BY-NC 4.0.** Songs made with them are for non-commercial use, and
  that applies to LODNARB too if it ships this model.

## Open questions

- Confirm on the OnePlus 15 that FastRPC reports v81 and unsigned PD to an ordinary app (the M1
  device check records this). Earlier research saw a second DSP with `max_sessions=0`; do not
  assume more than one NPU session.
- The Hexagon DSP is 32-bit: one session maps at most about 3.2 GB (ggml-hexagon's default
  `max_vmem`). The Q5_K_M language model plus cache fits one session; the 7.2 GB BF16 backbone
  would need several sessions (`GGML_HEXAGON_DEVICES`) and yue2.cpp uses one backend today.
- Memory headroom on the test phone. yue2.cpp's STRICT store keeps one half resident at a time:
  the language model (about 1.5 GB at Q5_K_M) plus its cache (sized per job, about 0.4 GB for a
  30 s test and about 0.9 GB for the owner's 163 s song), then the NAR and VAE (about 1.1 GB).
- CPU speed of each stage on the phone (first M3 run). yue2.cpp fixes its CPU thread count at
  half the cores (4 on the OnePlus 15); changing that would mean patching upstream.

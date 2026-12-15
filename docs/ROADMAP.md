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
- [ ] **M3: engine on CPU.** Integrate a YuE2 engine and produce audio on the phone, slowly but
  correctly. Download the model and verify its hashes. Log every stage.
- [ ] **M4: NPU.** Move the heavy matrix work to the Hexagon NPU, measure each stage, and fall
  back per stage to GPU/CPU.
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

- Code here: MIT. Ported upstream files keep Apache-2.0 notices (see `NOTICE`).
- **YuE2 model weights: CC BY-NC 4.0.** Songs made with them are for non-commercial use, and
  that applies to LODNARB too if it ships this model.

## Open questions

- Confirm on the OnePlus 15 that FastRPC reports v81 and unsigned PD to an ordinary app (the M1
  device check records this). Earlier research saw a second DSP with `max_sessions=0`; do not
  assume more than one NPU session.
- Memory headroom on the test phone for the LM plus NAR plus VAE at once, or staged loading.

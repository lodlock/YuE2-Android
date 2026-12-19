# GenieX's prebuilt ggml Hexagon libraries as an alternative

Question: can YuE2 ship Qualcomm's own prebuilt `libggml-htp-v73/v75/v79/v81.so` from GenieX instead of DSP libraries
we build with the Hexagon SDK Community Edition? Status: **not adopted; redistribution rights not established; not
directly compatible.** Audit date: 18 Dec 2026. See also [HEXAGON.md](HEXAGON.md).

## What was inspected

| Item | Value |
|---|---|
| Source | https://github.com/qualcomm/GenieX at `261ed5f3207739bc8ee19f55540a13bd8f44659f` (19 Dec 2026); `sdk/plugins/llama_cpp/CMakeLists.txt` builds ggml-hexagon from the `third-party/llama.cpp` submodule and installs the HTP skels |
| llama.cpp pin | `56354d960f6da37d0de1d52f3cc5254b24298423` (6 Dec 2026). Ours: ggml `9b044a1` (14 Dec 2026) inside yue2.cpp `1c5453a`, plus our patches |
| Android package | Maven Central `com.qualcomm.qti:geniex-android:0.13.0` (latest), `geniex-android-0.13.0.aar`, 95,441,574 bytes, SHA-1 `b645dc0fb71885a8dec5aa64f8740d1744989022` (matches Maven's `.sha1`). Inspected in a scratch folder only; nothing from it is in this repository or our APK |

## Two backends in GenieX: keep them apart

| | llama_cpp backend | QAIRT backend |
|---|---|---|
| Native libraries in the AAR | `libggml.so`, `libggml-base.so`, `libggml-cpu.so`, `libggml-opencl.so`, `libggml-hexagon.so`, `libggml-htp-v73/v75/v79/v81/v85.so`, `libllama.so`, `libllama-common.so`, `libmtmd.so`, `libgeniex_plugin_llama_cpp.so` | `libQnnHtp*.so`, `libQnnHtpV79/V81{,Skel,Stub,CalculatorStub}.so`, `libQnnSystem.so`, `libQnnIr.so`, `libQnnSaver.so`, `libQnnModelDlc.so`, `libQnnHta*.so`, `libhta_hexagon_runtime_{qnn,snpe}.so`, `libCalculator_skel.so`, `libcalculator.so`, `libPlatformValidatorShared.so`, `libgeniex_plugin_qairt.so` |
| Source | open (ggml, MIT; GenieX glue, BSD-3-Clause) | Qualcomm AI Engine Direct (QNN/QAIRT) runtime: proprietary, from Qualcomm's SDK, no source |
| Relevant to YuE2 | possibly | **no**: never take these |

Also in the AAR: `libgeniex*.so`, `libnpu_jni.so`, `libomp.so` (LLVM OpenMP) and `classes.jar`.

## Licences and notices

- The AAR contains **no LICENSE, NOTICE or third-party notice file** (checked the archive and `classes.jar`).
- Its POM lists two licences: "BSD 3-Clause License" (GenieX's repo `LICENSE`, Qualcomm copyright) and "Qualcomm Terms of
  Use" (https://www.qualcomm.com/site/terms-of-use). The POM description says the AAR is "Subject to Qualcomm Terms of
  Use". The repo README says: "Use of this project is also subject to Qualcomm's Terms of Use".
- The Terms of Use (revised 3 Nov 2026) are website terms. Their section 7.4 limits downloaded content to personal,
  non-commercial use on one device and forbids distributing it "for public or commercial purposes unless expressly
  allowed by applicable license agreements with Qualcomm". Section 7.2 forbids reverse engineering "the Platform".
  Whether BSD-3-Clause is that "applicable license agreement" for every file in the AAR is not stated.
- GenieX's `NOTICE` lists Go, Python and C++ dependencies (llama.cpp, ggml MIT, httplib, json...). It does not
  mention the Hexagon SDK pieces in the DSP libraries, nor the QNN/QAIRT runtime, nor LLVM OpenMP.
- GenieX's DSP libraries were built with the **same compiler as ours** (`.comment`: "QuIC LLVM Hexagon Clang version
  21.0.04", linker 21.0, LTO), from the same ggml-hexagon sources, and link the same way (`NEEDED libc.so, libgcc.so`).
  They are stripped, so symbols cannot be counted, but they almost certainly contain the same SDK-derived pieces as
  ours (`_HAP_debug_v2`, inlined HAP/QuRT helpers, `initS.o`/`finiS.o`; see HEXAGON.md).

**Conclusion on rights:** Qualcomm, the owner of the SDK pieces, publishes these exact binaries under metadata that
names BSD-3-Clause. That is stronger evidence than our own builds have, but it is not an explicit grant: the AAR
carries no licence text, the Terms of Use restrict distribution of downloaded content, and nothing names the DSP
libraries. Downstream redistribution rights for `libggml-htp-*.so` are **not established**. A short written answer
from Qualcomm would settle it, and the same answer would very likely cover our own builds too (same compiler, same
SDK pieces).

Suggested question (for the owner to send, e.g. as an issue on qualcomm/GenieX or through Qualcomm developer
support): "May a third-party Android app redistribute `libggml-htp-v73/v75/v79/v81.so` (and `libggml-hexagon.so`) from
the `com.qualcomm.qti:geniex-android` AAR, or equivalent libraries built from ggml-hexagon with the Hexagon SDK
Community Edition 6.7.0.0, under BSD-3-Clause? The binaries contain inlined code from Hexagon SDK headers and the
Hexagon tools' startup objects. Are any other terms or notices required?"

## Compatibility with YuE2's engine

| Layer | Ours vs GenieX | Effect |
|---|---|---|
| FastRPC interface (`htp_iface.idl`) | identical | the DSP library loads |
| Message/op numbering (`htp/htp-ops.h`) | **different**: GenieX inserts `HTP_OP_RMS_NORM_MUL_GLU` at position 13 (every later op shifts by one) and adds `HTP_OP_DSV4_HC_COMB`; ours adds `HTP_OP_SIN` (our patch) | our host code with GenieX's DSP libraries would run the **wrong operations**. Not usable directly |
| Tensor types (`HTP_TYPE_*`) | identical | |
| Other DSP sources | 30 files differ (matmul HMX/HVX, flash attention, fusion and lowering on the host, ...) | kernels differ in behaviour and speed |
| Public ggml headers (`ggml/include`) | **identical** | yue2.cpp could be compiled against GenieX's prebuilt ggml shared libraries |

So the only way to use GenieX's DSP libraries is together with GenieX's host backend: build `libyue2engine.so` against
the `ggml/include` headers and link it to GenieX's prebuilt `libggml-base.so`, `libggml.so`, `libggml-cpu.so` and
`libggml-hexagon.so`, instead of compiling ggml into our engine. The music pipeline (yue2.cpp and our yue2 patches:
LM-head window, two NPU sessions, VAE row split, checkpoints, song checks) stays as it is: those patches touch
yue2.cpp's `src/`, not ggml.

What would be lost or would need checking:
- `ggml-hexagon-sin.patch`: GenieX's backend has no SIN; the VAE's sine would go back to the CPU (slower, about the
  cost before build 15).
- Our ggml would no longer be ours to patch or pin: a new GenieX release could change ggml under us, and the engine
  would have to be rebuilt against each one.
- Two NPU sessions use `GGML_HEXAGON_DEVICES`, which GenieX's backend supports (string found in its library).
- The CPU backend and every non-Qualcomm phone would then depend on GenieX's `libggml-cpu.so` too, unless the CPU path
  keeps our own ggml (two ggml copies in one process are not workable). Non-Qualcomm support must not depend on
  shipping Qualcomm's AAR libraries.
- Same model correctness and NPU placement would need a full re-check (Y-26-style differences are likely: different
  kernels).

## Benchmark

**Not run.** The libraries are neither cleared nor directly compatible; the condition for benchmarking was both. A
private, unpublished test build linking GenieX's ggml set would be the next step if Qualcomm confirms redistribution.

## Verdict

- Using GenieX's prebuilt DSP libraries does not remove the licensing question; it moves it to Qualcomm's own
  binaries, which carry the same SDK pieces and no explicit grant.
- It would cost our ggml patches and pinning, and drag GenieX's whole ggml set into the engine.
- Best next step: ask Qualcomm the question above. A yes covers either path; with a yes, keeping our own build is
  simpler and keeps the SIN kernel and our pins.

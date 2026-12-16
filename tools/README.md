# Developer tools (ours, MIT)

None of these ship in the app. Models are never committed: download them with the app's
manifest (or from the pinned URLs in `yue2-core`), SHA-256 checked.

## host-harness: the engine on a desktop, no phone

Builds `yue2_engine_jni.cpp` with yue2.cpp for the desktop CPU (Linux; macOS untested), with
the same source patches as the Android build, and runs one job with the synthetic sample song
through the real Kotlin request code.

    tools/host-harness/run.sh <YuE2-3B-*.gguf> <YuE2-Vae-F32.gguf> <out_base> [seconds=5] [steps=4] [split_layer=0]

Needs JDK 21, CMake ≥ 3.22, a C++17 compiler, Python 3 and `patch`. Output: `<out_base>.mp3`,
`.abc`, `.json` and the engine log on stdout (the same lines the app logs).

Checks it was used for (see AGENT_HANDOFF.md):
- a patch changes nothing on the CPU: run before and after, `cmp` the MP3s (same seed);
- the two-session split: `split_layer` > 0 puts a second CPU backend in place of HTP1
  (env `YUE2_TEST_SPLIT_DEVICE=CPU`, a test hook in the JNI); the `[Split]` lines give the real
  per-session sizes and the MP3 must match `split_layer` 0 bit for bit. It cannot exercise the
  NPU itself or the copies between two real sessions.

`prepare_src.py` reads the backend.h string patches and the patch list from
`yue2-runtime/src/main/cpp/CMakeLists.txt`, so the two builds stay in step.

`java/tools/FlacCheck.java`: converts a WAV with the app's FLAC encoder
(`java -cp <build/classes:yue2-core.jar:kotlin-stdlib> tools.FlacCheck song.wav`); verify with
`ffmpeg -i song.flac -f s16le -` against the WAV's samples.

`ending_probe` (built with the harness): takes a song's replay request (`song.json`, kept by the app
with every song; it holds the song's text, so never commit one), keeps its music up to a time, and
draws the rest again with several seeds to see whether and where it ends, with or without the
engine's end push. Configure the harness with `-DGGML_CUDA=ON` to run it on an NVIDIA GPU. Prints only times and probabilities:

    tools/host-harness/build/ending_probe <backbone.gguf> <song.json> <keep_s> <score_end_s> <limit_s> <tries> [window_s=0.6]

## ggufsize.py

Sizes of a YuE2 GGUF by part (embedding, LM head, AR and NAR layers), the numbers behind
`NpuMemoryCheck`:

    python3 -I tools/ggufsize.py YuE2-3B-Q8_0.gguf

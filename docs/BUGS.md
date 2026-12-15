# Known bugs and open issues

| ID | Status | Summary |
|---|---|---|
| Y-1 | open (lower priority: owner's ABC is already native) | Ordinary ABC (single voice, `L:1/8`, title in `T:`, `M:C`, tuplets and so on) is rejected: only YuE2's native two-voice dialect is accepted. Conversion is planned for M2. |
| Y-2 | open | The app UI is a plain test bench (framework Views); not the final song-project editor. |
| Y-3 | watch | The CI release job deletes and recreates the `dev-latest` pre-release on every push; older APKs remain only as Actions artifacts (90-day retention). |
| Y-4 | watch | The NPU probe calls `remote_handle_control` in the app process. A vendor-side crash there would end the app; the next launch records the unfinished `npu_probe` step. Not yet seen. |
| Y-5 | fixed | Device verdict said "no compute DSP" because DOMAIN_SUPPORT returned 0 on the OnePlus 15, and "HMX no" from a zero HMX query; both were misreadings (see AGENT_HANDOFF.md). Lyrics check warned on empty instrumental sections. |
| Y-6 | watch | yue2.cpp ends its process (exit/abort) on some fatal paths, such as a broken model file or a backend failure. That is why it runs in the separate `:yue2engine` process: the app sees "engine process ended without a result" and logs `engine.died` with the last stage. |
| Y-7 | open | yue2.cpp prints AR progress only every 100 tokens, and against the token budget rather than the real length. The progress bar therefore moves in steps during the language-model stage and may end that stage before reaching 100%. The NAR stage reports every step. |
| Y-8 | fixed (build 8+) | CPU threads were fixed by upstream at half the cores (4 of 8 on the OnePlus 15). Now the build patches a copy of `backend.h` (the submodule stays pristine; the build fails if upstream changes that function), and the app lets you choose auto/4/6/8 threads. |
| Y-9 | watch | The native build targets `armv8.2-a+dotprod+fp16+i8mm`. A phone without int8 matrix-multiply instructions would crash with an illegal instruction in the engine process. The OnePlus 15 has them. |
| Y-10 | watch | Generation is protected by a foreground service and a wake lock, and the screen is kept on while the app is visible. If Android still kills the engine under memory pressure, the log shows `engine.died`. |
| Y-11 | fixed | The engine result reported `score_generated: true` for a supplied ABC, because upstream copies the supplied score into `song.score`. Found in the host run; it now reports true only when the model planned the score. |
| Y-12 | fixed (build 8+) | "Load sample song" and other buttons were off-screen to the right in a horizontally scrolling row, so they looked missing. Button rows now wrap. |
| Y-13 | improved (build 8+) | The backbone downloaded at 2.2 MB/s over one connection (20 min for 2.6 GB), while the VAE from the same CDN came at 36 MB/s. Large files now use 4 parallel Range connections, each resuming on its own. The log records the speed (`mb_per_s`). |
| Y-14 | open (CPU part measured) | CPU generation is very slow: 30 s of audio took 66 min on the OnePlus 15 (4 threads). 89% of that was the flow-matching (NAR) stage. Per-step time also rose from 88 s to 112 s during the run, which suggests thermal throttling. Build 8 logs thermal state, core clocks and busy cores every 30 s, so the next run can confirm it. NAR is the main target for M4. |
| Y-15 | note | A long song's full lyrics and ABC are always read, even for a 30 s test (3,731 prompt tokens for the owner's song: 198 s of prompt reading on the CPU, plus extra attention in every flow step). A shorter excerpt (fewer sections and bars) makes tests much faster. |
| Y-16 | note | Under all-core load the OnePlus 15 holds the 6-core cluster at about 2.3 GHz (max 3.6) and the 2-core cluster at 0.9 to 1.6 GHz (max 4.6), with thermal status "none". A possible experiment: Android's performance hint API (ADPF) for the engine threads. |

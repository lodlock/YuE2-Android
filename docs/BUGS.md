# Known bugs and open issues

| ID | Status | Summary |
|---|---|---|
| Y-1 | open (lower priority: owner's ABC is already native) | Ordinary ABC (single voice, `L:1/8`, title in `T:`, `M:C`, tuplets and so on) is rejected: only YuE2's native two-voice dialect is accepted. Conversion is planned for M2. |
| Y-2 | open | The app UI is a plain test bench (framework Views); not the final song-project editor. |
| Y-3 | watch | The CI release job deletes and recreates the `dev-latest` pre-release on every push; older APKs remain only as Actions artifacts (90-day retention). |
| Y-4 | watch | The NPU probe calls `remote_handle_control` in the app process. A vendor-side crash there would end the app; the next launch records the unfinished `npu_probe` step. Not yet seen. |
| Y-5 | fixed | Device verdict said "no compute DSP" because DOMAIN_SUPPORT returned 0 on the OnePlus 15, and "HMX no" from a zero HMX query; both were misreadings (see AGENT_HANDOFF.md). Lyrics check warned on empty instrumental sections. |

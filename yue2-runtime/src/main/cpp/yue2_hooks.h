#pragma once
// YuE2-Android addition (MIT), appended to the build's copy of yue2.cpp's backend.h: settings the
// engine passes to the patched yue2.cpp sources (third_party/patches). Plain inline variables, one
// copy for every translation unit; set before a job starts, read while models load.

// LM head vocabulary window to load instead of the full head; rows 0 loads the full head.
inline int yue2_lm_head_window_row0 = 0;
inline int yue2_lm_head_window_rows = 0;

// Split long VAE broadcast rows (patch yue2-vae-row-split); set for NPU jobs only.
inline bool yue2_vae_row_split = false;

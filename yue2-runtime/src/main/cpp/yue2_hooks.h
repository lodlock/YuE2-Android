#pragma once
// YuE2-Android addition (MIT), appended to the build's copy of yue2.cpp's backend.h: settings the
// engine passes to the patched yue2.cpp sources (third_party/patches). Plain inline variables, one
// copy for every translation unit; set before a job starts, read while models load.

// LM head vocabulary window to load instead of the full head; rows 0 loads the full head.
inline int yue2_lm_head_window_row0 = 0;
inline int yue2_lm_head_window_rows = 0;

// Split long VAE broadcast rows (patch yue2-vae-row-split); set for NPU jobs only.
inline bool yue2_vae_row_split = false;

// End a song with its score (patch yue2-end-push). Without it the end token of a song with a
// supplied score had a probability around 1e-8 to 1e-5 in the outro, and the model went back to an
// earlier chorus. From yue2_end_start (a music frame, after the last sung note) the token's score is raised,
// and from yue2_end_score (the end of the score) raised more, and more each second. A phrase end,
// where the model itself rates the token highest, is then where it is drawn. 0 turns it off.
inline int yue2_end_start = 0;
inline int yue2_end_score = 0;
inline float yue2_end_push(int frame) {
    if (yue2_end_start <= 0 || frame < yue2_end_start) return 0.0f;
    if (frame < yue2_end_score) return 8.0f;
    return 11.0f + 2.0f * (float) (frame - yue2_end_score) / 25.0f;
}

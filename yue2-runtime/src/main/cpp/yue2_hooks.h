#pragma once
// YuE2-Android addition (MIT), appended to the build's copy of yue2.cpp's backend.h: settings the
// engine passes to the patched yue2.cpp sources (third_party/patches). Plain inline variables, one
// copy for every translation unit; set before a job starts, read while models load.

// LM head vocabulary window to load instead of the full head; rows 0 loads the full head.
inline int yue2_lm_head_window_row0 = 0;
inline int yue2_lm_head_window_rows = 0;

// Split long VAE broadcast rows (patch yue2-vae-row-split); set for NPU jobs only.
inline bool yue2_vae_row_split = false;

// End a song with its score (patch yue2-end-push). When the model finishes a song with a supplied
// score by itself, it stops within about a second of the score's end. When it misses that moment it
// runs on into an earlier chorus. So from yue2_end_start (a music frame, 0.6 s before the stop,
// never before the last sung note) the end token's score is raised far enough to be
// drawn where the model itself rates it best, and at yue2_end_stop it is the only choice.
// Both 0: off. yue2_end_forced tells whether the last decision needed the push.
inline int  yue2_end_start  = 0;
inline int  yue2_end_stop   = 0;
inline bool yue2_end_forced = false;
inline float yue2_end_push(int frame) {
    if (yue2_end_start <= 0 || frame < yue2_end_start) return 0.0f;
    return frame < yue2_end_stop ? 10.0f : 1000.0f;
}
// Applies the push to one row of logits, where row[end] is the end token's.
inline void yue2_apply_end_push(float * row, int n, int end, int frame) {
    const float push = yue2_end_push(frame);
    if (push <= 0.0f) return;
    float top = row[0];
    for (int i = 1; i < n; i++) if (row[i] > top) top = row[i];
    yue2_end_forced = row[end] < top - 2.0f;
    row[end] += push;
}

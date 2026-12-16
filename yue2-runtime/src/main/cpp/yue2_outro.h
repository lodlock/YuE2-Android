// Keeps the instrumental outro of a score instrumental (ours, MIT; the table in yue2_sung_table.h has
// its own note). Used by patch yue2-end-push inside yue2_generate.
//
// The model often copies an earlier chorus into an outro whose score has no sung notes. The score says
// where the last sung note ends (yue2_outro_start, a music frame). After it, the average of a
// per-token "sung" score over the last two seconds tells when singing has come back. The music is then cut
// back and drawn again with another seed, and with a short memory: yue2_outro_prompt asks only for the last
// sung section and what follows it, and only the music from that section on (yue2_outro_from) is fed
// again, so there is no earlier chorus to copy. The cut is 2 to 6 seconds before the last sung note because
// the model has often turned to the chorus by then; the end of the last line is sung again.
// yue2_generate puts the whole song back into the KV cache at the end: the acoustic stage reads it.
// Without a short prompt the whole song stays in memory and later tries start further back: that
// works far less often. After the last try the song ends where the singing began.
//
// Do not steer the draw with the same scores (lowering "sung" tokens): tried, and the model sang in 7 of
// 10 outros with tokens the check no longer recognised.
#pragma once
#include "yue2_hooks.h"
#include "yue2_sung_table.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <vector>

static const int   YUE2_OUTRO_WINDOW = 50;   // frames averaged, 2 s
static const int   YUE2_OUTRO_LEAD   = 12;   // frames skipped after the last sung note
static const int   YUE2_OUTRO_TRIES  = 24;   // with the whole song in memory
static const int   YUE2_OUTRO_SHORT_TRIES = 12;
static const float YUE2_OUTRO_SUNG   = 0.0f; // average above this: singing

inline int     yue2_outro_start = 0;  // 0: off
inline int     yue2_outro_tries = 0;  // redraws so far in this job
inline int64_t yue2_outro_seed  = 0;  // added to the draw seed after a redraw

// Prompt and first music frame of the last sung section; empty: redraw with the whole song in memory
inline std::vector<int> yue2_outro_prompt;
inline int              yue2_outro_from = 0;

inline void yue2_outro_begin(int start) {
    yue2_outro_prompt.clear();
    yue2_outro_from  = 0;
    yue2_outro_start = start;
    yue2_outro_tries = 0;
    yue2_outro_seed  = 0;
}

// Average sung score of the last window of music tokens (token ids with the codec offset).
inline float yue2_sung_score(const std::vector<int> & tokens, int codec_offset) {
    int sum = 0;
    for (size_t i = tokens.size() - YUE2_OUTRO_WINDOW; i < tokens.size(); i++) {
        const int code = tokens[i] - codec_offset;
        if (code >= 0 && code < YUE2_SUNG_CODES) sum += yue2_sung_table[code];
    }
    return (float) sum / YUE2_OUTRO_WINDOW / YUE2_SUNG_SCALE;
}

// Called after each music token. Returns how many tokens to keep when the rest must be drawn
// again, or -1 to go on.
inline int yue2_outro_check(const std::vector<int> & tokens, int codec_offset) {
    const int n = (int) tokens.size();
    if (yue2_outro_start <= 0 || n < yue2_outro_start + YUE2_OUTRO_LEAD + YUE2_OUTRO_WINDOW) return -1;
    if (yue2_sung_score(tokens, codec_offset) <= YUE2_OUTRO_SUNG) return -1;
    yue2_outro_tries++;
    yue2_outro_seed += 1000003;
    const bool short_memory = !yue2_outro_prompt.empty();
    const int  tries        = short_memory ? YUE2_OUTRO_SHORT_TRIES : YUE2_OUTRO_TRIES;
    if (yue2_outro_tries > tries) {
        const int keep = std::max(yue2_outro_start, n - YUE2_OUTRO_WINDOW);
        fprintf(stderr, "[Ending] singing came back in the instrumental outro in every try: the song ends at %.1f s\n", keep / 25.0);
        yue2_outro_start = 0;
        yue2_end_start = yue2_end_stop = keep;
        return keep;
    }
    const int t    = yue2_outro_tries;
    const int lead = short_memory ? (t % 3 == 1 ? 100 : t % 3 == 2 ? 50 : 150)
                                  : t <= 2 ? 0 : t <= 5 ? 50 : t <= 9 ? 100 : 200;
    const int keep = std::max(yue2_outro_from + 1, yue2_outro_start - lead);
    fprintf(stderr, "[Ending] singing in the instrumental outro at %.1f s: drawing again from %.1f s (try %d of %d)\n",
            n / 25.0, keep / 25.0, t, tries);
    return keep;
}

// Keeps a song's singing where its score puts it (ours, MIT; the table in yue2_sung_table.h has its own
// note). Used by patch yue2-end-push inside yue2_generate. The table scores every music token as sung
// or instrumental; averages over a second or two tell the two apart well. Three checks:
//
// 1. An instrumental outro that sings. The model often copies an earlier chorus into an outro whose score
//    has no sung notes. The score says where the last sung note ends (yue2_outro_start, a music
//    frame). When singing comes back after it, the music is cut back and drawn again with another seed and a
//    short memory: yue2_outro_prompt asks only for the last sung section and what follows it, and only
//    the music from that section on (yue2_outro_from) is fed again, so there is no earlier chorus to copy.
//    yue2_generate puts the whole song back into the KV cache at the end: the acoustic stage reads it.
//    The cut is the most instrumental half second or so around the last sung note: the gap between the end of the
//    last line and the returning chorus. A fixed cut lands inside the last line and changes how it is sung.
//    Without a short prompt the whole song stays in memory, which works far less often. After the
//    last try the song ends where the singing began.
// 2. Singing that starts just before the song stops, too late for the two-second average.
// 3. An instrumental part that runs on: the model then has no time left for its last verse. When
//    nothing is sung for yue2_rest_limit (the longest rest in the score's vocal) plus four seconds, the
//    song is drawn again from just before the rest. Starting inside it does not help: the model goes on
//    playing (6 of 6 tries).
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

static const int   YUE2_OUTRO_WINDOW      = 50;    // frames averaged, 2 s
static const int   YUE2_OUTRO_LEAD        = 12;    // frames skipped after the last sung note
static const int   YUE2_OUTRO_TRIES       = 24;    // with the whole song in memory
static const int   YUE2_OUTRO_SHORT_TRIES = 12;
static const float YUE2_OUTRO_SUNG        = 0.0f;  // average above this: singing
static const int   YUE2_END_WINDOW        = 15;    // check 2
static const float YUE2_END_SUNG          = 0.05f;
static const int   YUE2_DIP_WINDOW        = 20;    // the gap after the last line
static const int   YUE2_REST_SLACK        = 100;   // check 3
static const int   YUE2_REST_TRIES        = 6;
static const float YUE2_REST_SUNG         = 0.1f;  // singing for sure: the rest is over

inline int     yue2_outro_start = 0;  // 0: off
inline int     yue2_outro_tries = 0;  // redraws so far in this job
inline int64_t yue2_outro_seed  = 0;  // added to the draw seed after a redraw
// Prompt and first music frame of the last sung section; empty: redraw with the whole song in memory
inline std::vector<int> yue2_outro_prompt;
inline int              yue2_outro_from  = 0;
inline bool             yue2_outro_short = false;  // the redraw just asked for uses the short memory
inline int              yue2_rest_limit  = 0;      // 0: check 3 off
inline int              yue2_rest_from   = -1;     // where the current instrumental stretch began
inline int              yue2_rest_tries  = 0;

inline void yue2_outro_begin(int start, int rest_limit) {
    yue2_outro_prompt.clear();
    yue2_outro_from  = 0;
    yue2_outro_short = false;
    yue2_outro_start = start;
    yue2_outro_tries = 0;
    yue2_outro_seed  = 0;
    yue2_rest_limit  = rest_limit;
    yue2_rest_from   = -1;
    yue2_rest_tries  = 0;
}

// Average sung score of the window of music tokens (ids with the codec offset) that ends before `end`.
inline float yue2_sung_score(const std::vector<int> & tokens, int codec_offset, int end, int window) {
    int sum = 0;
    for (int i = end - window; i < end; i++) {
        const int code = tokens[i] - codec_offset;
        if (code >= 0 && code < YUE2_SUNG_CODES) sum += yue2_sung_table[code];
    }
    return (float) sum / window / YUE2_SUNG_SCALE;
}

// The middle of the most instrumental window from 4 s before to 2 s after the last sung note.
inline int yue2_outro_gap(const std::vector<int> & tokens, int codec_offset) {
    const int half = YUE2_DIP_WINDOW / 2;
    int       best = yue2_outro_start;
    float     low  = 1e9f;
    for (int c = std::max({ half, yue2_outro_from + 1, yue2_outro_start - 100 });
         c <= yue2_outro_start + 50 && c + half <= (int) tokens.size(); c++) {
        const float s = yue2_sung_score(tokens, codec_offset, c + half, YUE2_DIP_WINDOW);
        if (s < low) {
            low  = s;
            best = c;
        }
    }
    return best;
}

// Called after each music token. Returns how many tokens to keep when the rest must be drawn
// again (yue2_outro_short says with which memory), or -1 to go on.
inline int yue2_outro_check(const std::vector<int> & tokens, int codec_offset) {
    const int n = (int) tokens.size();
    if (n < YUE2_OUTRO_WINDOW) return -1;

    if (yue2_rest_limit > 0 && yue2_rest_tries < YUE2_REST_TRIES && (yue2_outro_start <= 0 || n < yue2_outro_start)) {
        const float sung = yue2_sung_score(tokens, codec_offset, n, YUE2_OUTRO_WINDOW);
        if (sung >= YUE2_REST_SUNG) {
            yue2_rest_from = -1;
        } else if (yue2_rest_from < 0) {
            if (sung < YUE2_OUTRO_SUNG) yue2_rest_from = n - YUE2_OUTRO_WINDOW / 2;
        } else if (n - yue2_rest_from > yue2_rest_limit + YUE2_REST_SLACK) {
            yue2_rest_tries++;
            const int keep = std::max(1, yue2_rest_from - (yue2_rest_tries % 2 == 1 ? 25 : 100));
            yue2_rest_from = -1;
            yue2_outro_seed += 1000003;
            yue2_outro_short = false;
            fprintf(stderr, "[Ending] an instrumental part runs on at %.1f s: drawing again from %.1f s (try %d of %d)\n",
                    n / 25.0, keep / 25.0, yue2_rest_tries, YUE2_REST_TRIES);
            return keep;
        }
    }

    if (yue2_outro_start <= 0 || n < yue2_outro_start + YUE2_OUTRO_LEAD + YUE2_OUTRO_WINDOW) return -1;
    const bool ending = yue2_end_stop > 0 && n >= yue2_end_stop - 35 &&
                        yue2_sung_score(tokens, codec_offset, n, YUE2_END_WINDOW) > YUE2_END_SUNG;
    if (!ending && yue2_sung_score(tokens, codec_offset, n, YUE2_OUTRO_WINDOW) <= YUE2_OUTRO_SUNG) return -1;
    yue2_outro_tries++;
    yue2_outro_seed += 1000003;
    yue2_outro_short = !yue2_outro_prompt.empty();
    const int tries  = yue2_outro_short ? YUE2_OUTRO_SHORT_TRIES : YUE2_OUTRO_TRIES;
    const int t      = yue2_outro_tries;
    if (t > tries) {
        const int keep = std::max(yue2_outro_start, n - YUE2_OUTRO_WINDOW);
        fprintf(stderr, "[Ending] singing came back in the instrumental outro in every try: the song ends at %.1f s\n", keep / 25.0);
        yue2_outro_start = 0;
        yue2_end_start = yue2_end_stop = keep;
        return keep;
    }
    int keep;
    if (t % 2 == 1 && n > yue2_outro_start + 200) {
        keep = n - 100;  // most of the outro was good: keep it
    } else if (t <= 4) {
        keep = yue2_outro_gap(tokens, codec_offset);
    } else {
        const int lead = yue2_outro_short ? (t % 3 == 1 ? 100 : t % 3 == 2 ? 50 : 150) : t <= 5 ? 50 : t <= 9 ? 100 : 200;
        keep           = std::max(yue2_outro_from + 1, yue2_outro_start - lead);
    }
    fprintf(stderr, "[Ending] singing in the instrumental outro at %.1f s: drawing again from %.1f s (try %d of %d)\n",
            n / 25.0, keep / 25.0, t, tries);
    return keep;
}

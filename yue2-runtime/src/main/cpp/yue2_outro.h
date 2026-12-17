// Keeps a song's singing where its score puts it (ours, MIT; the table in yue2_sung_table.h has its own
// note). Used by patch yue2-end-push inside yue2_generate. The table scores every music token as sung
// or instrumental; averages over a second or two tell the two apart well. Five checks:
//
// 1. An instrumental outro that sings. The model often copies an earlier chorus into an outro whose score
//    has no sung notes. The score says where the last sung note ends (yue2_outro_start, a music
//    frame). When singing comes back after it, the music is cut back and drawn again with another seed and a
//    short memory: yue2_outro_prompt asks only for the last sung section and what follows it, and only
//    the music from that section on (yue2_outro_from) is fed again, so there is no earlier chorus to copy.
//    yue2_generate puts the whole song back into the KV cache at the end: the acoustic stage reads it.
//    The cut is the most instrumental half second or so around the last sung note: the gap between the end of the
//    last line and the returning chorus. A fixed cut lands inside the last line and changes how it is sung.
//    The lyrics are over at that gap even when the score has notes left: nothing may be sung after the cut
//    (4 of 38 redrawn songs filled the time up to the last note with a line of the model's own).
//    Without a short prompt the whole song stays in memory, which works far less often. After the
//    last try the song ends where the singing began.
// 2. Singing that starts just before the song stops, too late for the two-second average.
// 3. An instrumental part that runs on: the model then has no time left for its last verse. When
//    nothing is sung for yue2_rest_limit (the longest rest in the score's vocal) plus four seconds, the
//    song is drawn again from just before the rest. Starting inside it does not help: the model goes on
//    playing (6 of 6 tries).
// 4. A section that does not sing its own words: the model skipped a verse or sang one twice, and everything
//    after it runs late, so the last verse is lost. When a section's time is over, the model itself rates
//    its music under a prompt of only that section and under those of the two sung sections before it. An earlier
//    section fits better only when the song is behind (40 songs: -0.5 or lower in the two late ones, -0.14 or
//    higher in the others). The song is drawn again from the previous section, including an
//    instrumental part before it, where the skip usually happens: starting after that part worked in 0 of 6 tries,
//    before it in 5 of 6.
// 5. An interlude that moved: the model sings through it and rests in the section after it. The average sung score of
//    the interlude was 0.44 above that section's in such a song, and at least 0.13 below it in good ones.
//    Compare the two: a fixed limit fails, because a soft singer with long gaps scores below zero.
//
// Songs run up to 4 s early or late against their score, so the outro check first finds where the last verse really starts
// (yue2_outro_align) and expects its end as much later as in the score (7.6 to 8.1 s for 7.4 in 6 songs). A late song gets its outro
// and its end moved by as much; cutting at the scored time destroyed the last verse of two good songs.
//
// Do not steer the draw with the same scores (lowering "sung" tokens): tried, and the model sang in 7 of
// 10 outros with tokens the check no longer recognised.
#pragma once
#include "prompt.h"
#include "qwen3-lm.h"
#include "yue2_hooks.h"
#include "yue2_sung_table.h"

#include <algorithm>
#include <cmath>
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
static const float YUE2_SECTION_BEHIND    = -0.3f;  // check 4, log-likelihood per token against the best earlier section
static const float YUE2_REST_MOVED        = 0.2f;   // check 5
static const int   YUE2_SECTION_TRIES     = 6;

struct Yue2SectionCheck {
    std::vector<int> prompt;
    int              from = 0, to = 0, back = 0, words = 0;
};

inline int     yue2_outro_start = 0;  // 0: off
inline int     yue2_outro_tries = 0;  // redraws so far in this job
inline int64_t yue2_outro_seed  = 0;  // added to the draw seed after a redraw
// Prompt and first music frame of the last sung section; empty: redraw with the whole song in memory
inline std::vector<int> yue2_outro_prompt;
inline std::vector<int> yue2_outro_rested_prompt;       // without notes left in its last bars
inline bool             yue2_outro_rested = false;  // the redraw just asked for uses that one
inline int              yue2_outro_from  = 0;
inline bool             yue2_outro_short = false;  // the redraw just asked for uses the short memory
inline int              yue2_outro_cut   = 0;      // the gap found after the last line; 0: none yet
inline int              yue2_outro_quiet = 0;      // nothing may be sung from here; 0: from yue2_outro_start
inline int              yue2_outro_end   = 0;      // where the lyrics should end in this take; 0: not known
inline bool             yue2_outro_aligned = false;
inline int              yue2_rest_limit  = 0;      // 0: check 3 off
inline int              yue2_rest_from   = -1;     // where the current instrumental stretch began
inline int              yue2_rest_tries  = 0;

inline std::vector<Yue2SectionCheck> yue2_sections;
inline size_t                        yue2_section_next  = 0;
inline int                           yue2_section_tries = 0;

inline void yue2_outro_begin(int start, int rest_limit) {
    yue2_outro_prompt.clear();
    yue2_outro_rested_prompt.clear();
    yue2_outro_rested = false;
    yue2_sections.clear();
    yue2_section_next  = 0;
    yue2_section_tries = 0;
    yue2_outro_from  = 0;
    yue2_outro_short = false;
    yue2_outro_start = start;
    yue2_outro_tries = 0;
    yue2_outro_seed  = 0;
    yue2_outro_cut   = 0;
    yue2_outro_quiet = 0;
    yue2_outro_end   = 0;
    yue2_outro_aligned = false;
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

// The middle of the most instrumental window around where the lyrics should end, or, when that is not
// known, from 4 s before to 2 s after the last sung note.
inline int yue2_outro_gap(const std::vector<int> & tokens, int codec_offset) {
    const int half = YUE2_DIP_WINDOW / 2;
    int       best = yue2_outro_start;
    float     low  = 1e9f;
    const int from = yue2_outro_end > 0 ? yue2_outro_end - 25 : yue2_outro_start - 100;
    const int to   = yue2_outro_end > 0 ? yue2_outro_end + 37 : yue2_outro_start + 50;
    for (int c = std::max({ half, yue2_outro_from + 1, from });
         c <= to && c + half <= (int) tokens.size(); c++) {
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

    const int quiet_from = yue2_outro_quiet > 0 ? std::min(yue2_outro_quiet, yue2_outro_start) : yue2_outro_start;
    if (yue2_outro_start <= 0 || n < quiet_from + YUE2_OUTRO_LEAD + YUE2_OUTRO_WINDOW) return -1;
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
    yue2_outro_rested = false;
    if (t % 2 == 1 && n > yue2_outro_start + 200) {
        keep = n - 100;  // most of the outro was good: keep it
    } else if (t <= 8) {
        // The gap can lie just inside the model's own line, so later tries start up to 3 s earlier
        static const struct { int back; bool rested; } plan[8] = { { 0, false }, { 0, true }, { 25, true }, { 50, true },
                                                                   { 0, false }, { 25, false }, { 50, true }, { 75, true } };
        if (yue2_outro_cut == 0) yue2_outro_cut = yue2_outro_gap(tokens, codec_offset);
        keep              = std::max(yue2_outro_from + 1, yue2_outro_cut - plan[t - 1].back);
        yue2_outro_rested = plan[t - 1].rested && yue2_outro_short && !yue2_outro_rested_prompt.empty() && keep < yue2_outro_start - 25;
        yue2_outro_quiet  = yue2_outro_rested ? keep + 12 : yue2_outro_cut;
    } else {  // the gap may have been a pause inside the last line: allow singing up to the last note again
        yue2_outro_quiet = 0;
        const int lead = yue2_outro_short ? (t % 3 == 1 ? 100 : t % 3 == 2 ? 50 : 150) : t <= 5 ? 50 : t <= 9 ? 100 : 200;
        keep           = std::max(yue2_outro_from + 1, yue2_outro_start - lead);
    }
    fprintf(stderr, "[Ending] singing in the instrumental outro at %.1f s: drawing again from %.1f s (try %d of %d)\n",
            n / 25.0, keep / 25.0, t, tries);
    return keep;
}

// Log-likelihood of each music token in [from, to) after a section's prompt. Uses the free rows of the KV cache behind the
// song and leaves the song's own rows alone. Empty when they do not suffice.
inline std::vector<float> yue2_section_rate(Qwen3LM * lm, Qw3lmKvCache * kv, int set, const std::vector<int> & prompt,
                                            const std::vector<int> & tokens, int from, int to, int row0, int rows) {
    const int        song = kv->pos[set], n = to - from;
    std::vector<int> ids  = prompt;
    ids.insert(ids.end(), tokens.begin() + from, tokens.begin() + to - 1);
    if (song + (int) ids.size() > kv->cfg.max_seq_len) return {};
    std::vector<float> logits((size_t) n * rows), rate(n);
    qw3lm_forward(lm, kv, ids.data(), (int) ids.size(), set, logits.data(), row0, rows, song, n);
    qw3lm_kv_trim(kv, set, song);
    for (int t = 0; t < n; t++) {
        const float * row = logits.data() + (size_t) t * rows;
        const float   top = *std::max_element(row, row + rows);
        double        z   = 0;
        for (int i = 0; i < rows; i++) z += std::exp(row[i] - top);
        rate[t] = (float) (row[tokens[from + t] - row0] - top - std::log(z));
    }
    return rate;
}

inline float yue2_section_fit(Qwen3LM * lm, Qw3lmKvCache * kv, int set, const std::vector<int> & prompt,
                              const std::vector<int> & tokens, int from, int to, int row0, int rows) {
    const std::vector<float> rate = yue2_section_rate(lm, kv, set, prompt, tokens, from, to, row0, rows);
    if (rate.empty()) return NAN;
    double sum = 0;
    for (float r : rate) sum += r;
    return (float) (sum / rate.size());
}

// Finds where the last sung section starts in this take: the point where the music stops fitting the words of the
// section before it and starts fitting its own.
inline void yue2_outro_align(Qwen3LM * lm, Qw3lmKvCache * kv, int set, const std::vector<int> & tokens, int row0, int rows) {
    yue2_outro_aligned = true;
    const size_t count = yue2_sections.size();
    if (count < 2) return;
    const Yue2SectionCheck &before = yue2_sections[count - 2], &last = yue2_sections[count - 1];
    if (before.words == last.words || before.to != last.from) return;  // same words, or a rest between them
    const int                n    = (int) tokens.size();
    const int                from = std::max(1, before.from - 100);
    const std::vector<float> a    = yue2_section_rate(lm, kv, set, before.prompt, tokens, from, n, row0, rows);
    const std::vector<float> b    = yue2_section_rate(lm, kv, set, last.prompt, tokens, from, n, row0, rows);
    if (a.empty() || b.empty()) return;
    double sum = 0, top = -1e30;
    int    start = 0;
    for (int i = from; i <= n - 50; i++) {
        if (i >= last.from - 150 && sum > top) {
            top   = sum;
            start = i;
        }
        sum += a[i - from] - b[i - from];
    }
    if (start == 0) return;
    yue2_outro_end  = start + yue2_outro_start - last.from;
    yue2_outro_from = start;
    const int late  = std::max(0, yue2_outro_end - yue2_outro_start);
    yue2_outro_start += late;
    if (yue2_end_stop > 0) {
        yue2_end_start += late;
        yue2_end_stop += late;
    }
    fprintf(stderr, "[Ending] the last sung section starts at %.1f s (score %.1f s) and should end at %.1f s; outro moved by %.1f s\n",
            start / 25.0, last.from / 25.0, yue2_outro_end / 25.0, late / 25.0);
}

// Checks 4 and 5, called after each music token. Returns how many tokens to keep, or -1 to go on.
inline int yue2_section_check(Qwen3LM * lm, Qw3lmKvCache * kv, int set, const std::vector<int> & tokens, int row0, int rows) {
    if (yue2_outro_start > 0 && !yue2_outro_aligned && !yue2_sections.empty() &&
        (int) tokens.size() >= std::max(yue2_outro_start, std::min(yue2_sections.back().to + 1, yue2_outro_start + 50))) {
        yue2_section_next = yue2_sections.size();
        yue2_outro_align(lm, kv, set, tokens, row0, rows);
        return -1;
    }
    if (yue2_section_next >= yue2_sections.size() || (int) tokens.size() < yue2_sections[yue2_section_next].to) return -1;
    const size_t             k = yue2_section_next++;
    const Yue2SectionCheck & s = yue2_sections[k];
    const int                rest   = k > 0 ? s.from - yue2_sections[k - 1].to : 0;
    const bool               silent = rest >= YUE2_REST_SLACK &&
                        yue2_sung_score(tokens, YUE2_CODEC_OFFSET, s.from, rest) -
                                yue2_sung_score(tokens, YUE2_CODEC_OFFSET, s.to, s.to - s.from) > YUE2_REST_MOVED;
    float                    own = NAN, before = -1e9f;
    for (size_t j = k; j-- > 0 && k - j <= 2 && !silent;) {
        if (yue2_sections[j].words == s.words) continue;
        if (std::isnan(own)) own = yue2_section_fit(lm, kv, set, s.prompt, tokens, s.from, s.to, row0, rows);
        before = std::max(before, yue2_section_fit(lm, kv, set, yue2_sections[j].prompt, tokens, s.from, s.to, row0, rows));
    }
    if (!silent && (std::isnan(own) || before == -1e9f)) {
        if (k > 0) fprintf(stderr, "[Ending] section %zu of %zu not checked\n", k + 1, yue2_sections.size());
        return -1;
    }
    if (!silent) {
        fprintf(stderr, "[Ending] section %zu of %zu: own words %.2f, earlier words %.2f\n", k + 1, yue2_sections.size(), own, before);
        if (own - before >= YUE2_SECTION_BEHIND) return -1;
    }
    if (++yue2_section_tries > YUE2_SECTION_TRIES) {
        fprintf(stderr, "[Ending] the song does not follow its score in any try: it may lose words\n");
        yue2_section_next = yue2_sections.size();  // yue2_outro_align still needs them
        return -1;
    }
    const size_t back = k - std::min(k, (size_t) (yue2_section_tries <= 2 ? 1 : yue2_section_tries <= 4 ? 2 : 3) - (silent ? 1 : 0));
    const int    keep = yue2_sections[back].back;
    yue2_section_next = 0;
    while (yue2_sections[yue2_section_next].to <= keep) yue2_section_next++;
    yue2_rest_from = -1;
    yue2_outro_seed += 1000003;
    yue2_outro_short = false;
    fprintf(stderr, "[Ending] the song %s at %.1f s: drawing again from %.1f s (try %d of %d)\n",
            silent ? "sings through an interlude" : "sings an earlier section", tokens.size() / 25.0, keep / 25.0, yue2_section_tries, YUE2_SECTION_TRIES);
    return keep;
}

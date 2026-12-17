// Keeps a song's singing where its score puts it (ours, MIT; the table in yue2_sung_table.h has its own
// note). Used by patch yue2-end-push inside yue2_generate. The table scores every music token as sung
// or instrumental; averages over a second or two tell the two apart well. Six checks:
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
//    its music under a prompt of only that section and under those of the two sung sections before it and the one after it.
//    Another section fits better only when the song is off (behind: -0.37 or lower, good takes -0.15 or higher; ahead,
//    after a skipped verse: -0.53 or lower, good takes -0.08 or higher; two songs, over 60 takes). The song is drawn again from the previous section, including an
//    instrumental part before it, where the skip usually happens: starting after that part worked in 0 of 6 tries,
//    before it in 5 of 6.
// 5. An interlude that moved: the model sings through it and rests in the section after it. The average sung score of
//    the interlude was 0.44 above that section's in such a song, and at least 0.13 below it in good ones.
//    Compare the two: a fixed limit fails, because a soft singer with long gaps scores below zero.
// 6. A sung section played without its vocal. Such music fits a prompt with the section's notes as rests and no words
//    almost as well as its own: 0.09 or less apart in nine unsung sections, 0.12 or more in the sung ones of that song
//    and 0.29 or more in another (276 sections). The section itself is drawn again first.
//
// Songs run up to 4 s early or late against their score, so the outro check first finds where the last verse really starts
// (yue2_outro_align) and expects its end as much later as in the score (7.6 to 8.1 s for 7.4 in 6 songs). A late song gets its outro
// and its end moved by as much; cutting at the scored time destroyed the last verse of two good songs.
//
// What happens after a fault (yue2_song_check): either the part is drawn again at once, or (yue2_ask) the song is left as it
// is and the fault is only reported, so the user can choose. A fix is then a job of its own that starts from the
// finished song's tokens (yue2_redo_scan): it runs the same checks over them and draws again from the first
// fault, or only draws a new outro.
//
// Do not steer the draw with the same scores (lowering "sung" tokens): tried, and the model sang in 7 of
// 10 outros with tokens the check no longer recognised.
#pragma once
#include "prompt.h"
#include "qwen3-lm.h"
#include "yue2_checkpoint.h"
#include "yue2_hooks.h"
#include "yue2_sung_table.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <type_traits>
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
static const float YUE2_SECTION_OFF       = -0.3f;  // check 4, log-likelihood per token against the best other section
static const float YUE2_REST_MOVED        = 0.2f;   // check 5
static const float YUE2_UNSUNG            = 0.1f;   // check 6
static const int   YUE2_SECTION_TRIES     = 6;

struct Yue2SectionCheck {
    std::vector<int> prompt, unsung;  // unsung: the same section with no words and nothing to sing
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

struct Yue2Fault {
    const char * kind;  // outro, rest (an instrumental part runs on), section, interlude (sung through)
    int          at;    // the music frame where it was noticed
};

inline bool                   yue2_ask = false;  // report faults, change nothing
inline std::vector<Yue2Fault> yue2_faults;       // the first of each kind
inline std::vector<int>       yue2_redo_tokens;  // a finished song to fix, ids with the codec offset
inline bool                   yue2_redo_ending = false;  // draw a new outro, whatever the checks say
inline bool                   yue2_redo_clean  = false;  // out: there was nothing to fix

inline std::vector<Yue2SectionCheck> yue2_sections;
inline size_t                        yue2_section_next  = 0;
inline int                           yue2_section_tries = 0;  // for the section below
inline size_t                        yue2_section_wrong = 0;  // the latest section that failed

inline void yue2_fault(const char * kind, const char * what, int at, int keep, int t, int tries) {
    bool seen = false;
    for (const Yue2Fault & f : yue2_faults) seen = seen || strcmp(f.kind, kind) == 0;
    if (!seen) yue2_faults.push_back({ kind, at });
    if (yue2_ask) {
        fprintf(stderr, "[Ending] %s at %.1f s: left as it is\n", what, at / 25.0);
    } else {
        fprintf(stderr, "[Ending] %s at %.1f s: drawing again from %.1f s (try %d of %d)\n", what, at / 25.0, keep / 25.0, t, tries);
    }
}

inline void yue2_outro_begin(int start, int rest_limit) {
    yue2_ask = yue2_redo_ending = yue2_redo_clean = false;
    yue2_faults.clear();
    yue2_redo_tokens.clear();
    yue2_outro_prompt.clear();
    yue2_outro_rested_prompt.clear();
    yue2_outro_rested = false;
    yue2_sections.clear();
    yue2_section_next  = 0;
    yue2_section_tries = 0;
    yue2_section_wrong = 0;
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
            yue2_fault("rest", "an instrumental part runs on", n, keep, yue2_rest_tries, YUE2_REST_TRIES);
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
    yue2_fault("outro", "singing in the instrumental outro", n, keep, t, tries);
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

// Checks 4, 5 and 6, called after each music token. Returns how many tokens to keep, or -1 to go on.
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
    bool mute = false;
    if (!silent) {
        if (std::isnan(own)) own = yue2_section_fit(lm, kv, set, s.prompt, tokens, s.from, s.to, row0, rows);
        const float none = s.unsung.empty() ? NAN : yue2_section_fit(lm, kv, set, s.unsung, tokens, s.from, s.to, row0, rows);
        float after = NAN;
        if (k + 1 < yue2_sections.size() && yue2_sections[k + 1].words != s.words) {
            after = yue2_section_fit(lm, kv, set, yue2_sections[k + 1].prompt, tokens, s.from, s.to, row0, rows);
        }
        fprintf(stderr, "[Ending] section %zu of %zu: own words %.2f, earlier words %.2f, next words %.2f, no words %.2f\n", k + 1,
                yue2_sections.size(), own, before == -1e9f ? NAN : before, after, none);
        const bool other = own - before < YUE2_SECTION_OFF || own - after < YUE2_SECTION_OFF;
        mute             = !other && own - none < YUE2_UNSUNG;  // false without a prompt to compare with
        if (!other && !mute) return -1;
    }
    if (k > yue2_section_wrong) {  // another fault later in the song: it gets its own tries
        yue2_section_wrong = k;
        yue2_section_tries = 0;
    }
    if (++yue2_section_tries > YUE2_SECTION_TRIES) {
        fprintf(stderr, "[Ending] the song does not follow its score in any try: it may lose words\n");
        yue2_section_next = yue2_sections.size();  // yue2_outro_align still needs them
        return -1;
    }
    const size_t back = k - std::min(k, (size_t) (yue2_section_tries <= 2 ? 1 : yue2_section_tries <= 4 ? 2 : 3) - (silent || mute ? 1 : 0));
    const int    keep = yue2_sections[back].back;
    yue2_section_next = 0;
    while (yue2_sections[yue2_section_next].to <= keep) yue2_section_next++;
    yue2_rest_from = -1;
    yue2_outro_seed += 1000003;
    yue2_outro_short = false;
    yue2_fault(silent ? "interlude" : mute ? "unsung" : "section",
               silent ? "the song sings through an interlude" : mute ? "a sung section has no singing" : "the song sings another section",
               (int) tokens.size(), keep, yue2_section_tries, YUE2_SECTION_TRIES);
    return keep;
}

// All checks, called after each music token. Returns how many tokens to keep when the rest must be drawn again, or -1.
inline int yue2_song_check(Qwen3LM * lm, Qw3lmKvCache * kv, int set, const std::vector<int> & tokens, int row0, int rows) {
    const int64_t seed   = yue2_outro_seed;
    const int     outros = yue2_outro_tries, rests = yue2_rest_tries;
    int           keep   = yue2_outro_check(tokens, YUE2_CODEC_OFFSET);
    if (keep <= 0) keep = yue2_section_check(lm, kv, set, tokens, row0, rows);
    if (keep <= 0 || !yue2_ask) return keep;
    // Only report it. The seed goes back too, so the song is the one it would have been without the checks.
    yue2_outro_seed  = seed;
    yue2_outro_short = false;
    if (yue2_outro_tries > outros) {
        yue2_outro_start = 0;
    } else if (yue2_rest_tries > rests) {
        yue2_rest_limit = 0;
    } else {
        yue2_section_next = yue2_sections.size();
    }
    return -1;
}

// Puts the kept tokens in memory, all but the last one, which the caller forwards for its logits. `fed`: the song is
// in the KV cache already.
inline void yue2_redraw(Qwen3LM * lm, Qw3lmKvCache * kv, int set, const std::vector<int> & prefix, const std::vector<int> & tokens,
                        bool fed, float * logits, int row0, int rows) {
    const int keep = (int) tokens.size() - 1;
    if (yue2_outro_short) {  // only the last sung section in memory: no earlier chorus to copy
        std::vector<int> shorter = yue2_outro_rested ? yue2_outro_rested_prompt : yue2_outro_prompt;
        shorter.insert(shorter.end(), tokens.begin() + yue2_outro_from, tokens.end() - 1);
        qw3lm_kv_trim(kv, set, 0);
        qw3lm_forward(lm, kv, shorter.data(), (int) shorter.size(), set, logits, row0, rows);
        return;
    }
    if (fed) {
        qw3lm_kv_trim(kv, set, (int) prefix.size() + keep);
        return;
    }
    for (int at = 0; at < keep; at += 1024) {  // in parts: one graph would not fit the NPU
        qw3lm_forward(lm, kv, tokens.data() + at, std::min(1024, keep - at), set, logits, row0, rows);
    }
}

// A finished song to fix: runs the checks over its tokens without feeding them to the model, up to the first fault. Returns
// the tokens to keep in `tokens`, or false when there is nothing to fix.
inline bool yue2_redo_scan(Qwen3LM * lm, Qw3lmKvCache * kv, int set, std::vector<int> & tokens, int row0, int rows, int budget,
                           bool (*cancelled)(void *), void * cancel_data) {
    tokens.clear();
    if (yue2_redo_ending) {
        yue2_rest_limit   = 0;
        yue2_section_next = yue2_sections.size();
    }
    int keep = -1;
    for (int token : yue2_redo_tokens) {
        tokens.push_back(token);
        const int n = (int) tokens.size();
        if (n % 100 == 0) {
            fprintf(stderr, "[AR] Semantic %d/%d\n", n, budget);
            if (cancelled && cancelled(cancel_data)) return false;
        }
        if (!yue2_redo_ending) {
            keep = yue2_song_check(lm, kv, set, tokens, row0, rows);
            if (keep > 0) break;
        } else if (!yue2_outro_aligned) {
            yue2_section_check(lm, kv, set, tokens, row0, rows);
        }
    }
    if (yue2_redo_ending && yue2_outro_start > 0 && (int) tokens.size() > yue2_outro_start) {
        yue2_outro_tries++;
        yue2_outro_seed += 1000003;
        yue2_outro_short = !yue2_outro_prompt.empty();
        yue2_outro_cut   = yue2_outro_gap(tokens, YUE2_CODEC_OFFSET);
        yue2_outro_quiet = yue2_outro_cut;
        keep             = std::max(yue2_outro_from + 1, yue2_outro_cut);
        fprintf(stderr, "[Ending] a new outro from %.1f s\n", keep / 25.0);
    }
    if (keep <= 0 || keep >= budget) {
        yue2_redo_clean = true;
        fprintf(stderr, "[Ending] nothing to fix\n");
        return false;
    }
    tokens.resize(keep);
    return true;
}

// ---- Checkpoints (yue2_checkpoint.h) ----

// Everything the checks change while a song is drawn. The prompts and the plan are read again from the job.
template <typename F> inline void yue2_each_counter(F f) {
    f(yue2_outro_start), f(yue2_outro_tries), f(yue2_outro_seed), f(yue2_outro_rested), f(yue2_outro_short), f(yue2_outro_from);
    f(yue2_outro_cut), f(yue2_outro_quiet), f(yue2_outro_end), f(yue2_outro_aligned);
    f(yue2_rest_limit), f(yue2_rest_from), f(yue2_rest_tries);
    f(yue2_section_next), f(yue2_section_tries), f(yue2_section_wrong);
    f(yue2_end_start), f(yue2_end_stop), f(yue2_end_forced);
}

static const char * const YUE2_FAULT_KINDS[] = { "outro", "rest", "section", "interlude", "unsung" };

inline uint64_t yue2_tokens_key(const std::vector<int> & prefix, int64_t seed) {
    return yue2_hash(&seed, sizeof(seed), yue2_hash(prefix.data(), prefix.size() * sizeof(int)));
}

// `done`: 0 still drawing, 1 ended by its end token, 2 cut by the budget.
inline void yue2_tokens_save(bool music, uint64_t key, const std::vector<int> & tokens, int done, bool short_memory) {
    if (yue2_checkpoint_base.empty()) return;
    std::vector<int64_t> head = { done, short_memory };
    if (music) {
        yue2_each_counter([&](auto & v) { head.push_back((int64_t) v); });
        for (const Yue2Fault & fault : yue2_faults) {
            for (int k = 0; k < 5; k++) {
                if (strcmp(YUE2_FAULT_KINDS[k], fault.kind) == 0) head.push_back(k), head.push_back(fault.at);
            }
        }
    }
    yue2_checkpoint_write(music ? "music" : "score", key, head, tokens.data(), tokens.size() * sizeof(int));
}

// Returns `done`, or -1 without a usable checkpoint.
inline int yue2_tokens_load(bool music, uint64_t key, std::vector<int> & tokens, bool & short_memory) {
    std::vector<int64_t> head;
    std::vector<char>    data;
    if (!yue2_checkpoint_read(music ? "music" : "score", key, head, data)) return -1;
    size_t counters = 0, at = 2;
    yue2_each_counter([&](auto &) { counters++; });
    if (data.size() < sizeof(int) || head.size() < (music ? 2 + counters : 2)) return -1;
    tokens.resize(data.size() / sizeof(int));
    memcpy(tokens.data(), data.data(), tokens.size() * sizeof(int));
    short_memory = head[1] != 0;
    if (music) {
        yue2_each_counter([&](auto & v) { v = static_cast<std::remove_reference_t<decltype(v)>>(head[at++]); });
        yue2_faults.clear();
        for (; at + 1 < head.size(); at += 2) {
            if (head[at] >= 0 && head[at] < 5) yue2_faults.push_back({ YUE2_FAULT_KINDS[head[at]], (int) head[at + 1] });
        }
        fprintf(stderr, "[Checkpoint] the music goes on after %.1f s%s\n", tokens.size() / 25.0, head[0] ? " (complete)" : "");
    } else {
        fprintf(stderr, "[Checkpoint] the score goes on after %zu tokens%s\n", tokens.size(), head[0] ? " (complete)" : "");
    }
    return (int) head[0];
}

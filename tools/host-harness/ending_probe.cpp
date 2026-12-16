// ending_probe: how does a saved song end when its last part is drawn again? (ours, MIT)
//
//   ending_probe <backbone.gguf> <song.json> <keep_s> <score_end_s> <limit_s> <tries> [window_s=0.6]
//
// song.json is the replay request the app keeps with every song (it holds the song's text: never
// commit one). Keeps the song's own music tokens up to keep_s, then draws the rest again `tries`
// times with different seeds, up to limit_s, with the engine's end push (yue2_end_push) in the last
// window_s before score_end_s, or without it (window 0). keep_s 0 draws the whole song. Prints times and end-token probabilities only, no song text. No audio. Runs on the
// GPU when the harness is configured with -DGGML_CUDA=ON, else on the CPU.
#include "pipeline.h"
#include "request.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <unistd.h>

int main(int argc, char ** argv) {
    if (argc < 7) {
        fprintf(stderr, "usage: ending_probe <backbone.gguf> <song.json> <keep_s> <score_end_s> <limit_s> <tries> [window_s=0.6]\n");
        return 2;
    }
    const int  keep      = (int) lround(atof(argv[3]) * 25);
    const int  score_end = (int) lround(atof(argv[4]) * 25);
    const int  limit     = (int) lround(atof(argv[5]) * 25);
    const int  tries     = atoi(argv[6]);
    const int  window    = (int) lround((argc < 8 ? 0.6 : atof(argv[7])) * 25);

    std::ifstream     in(argv[2]);
    std::stringstream text;
    text << in.rdbuf();
    Yue2Request r;
    request_init(&r);
    std::vector<int> codes;
    if (!request_parse_json(&r, text.str().c_str()) || (keep > 0 && !pipeline_parse_tokens(r.semantic_tokens, &codes)) ||
        (int) codes.size() < keep) {
        fprintf(stderr, "song.json is not readable, or shorter than keep_s\n");
        return 1;
    }
    Yue2Cot cot;
    if (!yue2_cot_parse(r.cot, &cot)) return 1;
    yue2_cpu_threads_override = std::max(1u, std::thread::hardware_concurrency() * 3 / 4);
    yue2_phase_rows(YUE2_PHASE_SEMANTIC, &yue2_lm_head_window_row0, &yue2_lm_head_window_rows);
    yue2_end_start = window > 0 ? score_end - window : 0;
    yue2_end_stop  = window > 0 ? score_end : 0;

    ModelStore *       store = store_create(EVICT_STRICT);
    Yue2Pipeline       p;
    Yue2PipelineParams params;
    params.max_seq = 24576 / 2;
    p.store        = store;
    if (!pipeline_configure(&p, argv[1], argv[1], params)) return 1;
    BPETokenizer *   tok    = store_bpe(store, argv[1]);
    auto             encode = [tok](const std::string & s) { return bpe_encode(tok, s); };
    std::vector<int> abc    = encode(r.abc);
    std::vector<int> seq    = yue2_build_prompt_ids(encode, cot, r.style, r.lyrics, cot == YUE2_COT_OFF ? nullptr : &abc);
    const int        prompt = (int) seq.size();
    std::vector<int> kept;
    for (int i = 0; i < keep; i++) kept.push_back(codes[i] + YUE2_CODEC_OFFSET);
    seq.insert(seq.end(), kept.begin(), kept.end());

    Qwen3LM * lm = require_lm(&p, {});
    if (!lm || !qw3lm_kv_sets(&p.kv, 1)) return 1;
    int row0, rows;
    yue2_phase_rows(YUE2_PHASE_SEMANTIC, &row0, &rows);
    const int          end = YUE2_MUSIC_END - row0;
    std::vector<float> logits(rows), first;
    qw3lm_forward(lm, &p.kv, seq.data(), (int) seq.size(), 0, logits.data(), row0, rows);
    first = logits;

    int ended = 0, set = 0;
    for (int k = 0; k < tries; k++) {
        qw3lm_kv_trim(&p.kv, 0, prompt + keep);
        logits = first;
        std::vector<int>           history = kept;
        std::vector<Yue2Candidate> candidates;
        double                     best = 0;
        int                        best_at = keep, end_at = -1;
        for (int s = keep; s < limit; s++) {
            const double top = *std::max_element(logits.begin(), logits.end());
            double       sum = 0;
            for (float x : logits) sum += exp(x - top);
            const double pe = exp(logits[end] - top) / sum;  // the model's own, before the push
            if (pe > best) { best = pe; best_at = s; }
            yue2_apply_end_push(logits.data(), rows, end, s);
            yue2_distribution(logits.data(), r.semantic_sampling, history, s, YUE2_PHASE_SEMANTIC, candidates);
            int token = yue2_draw(candidates, r.lm_seed + 1000003LL * k, s);
            if (token == YUE2_MUSIC_END) { end_at = s; break; }
            history.push_back(token);
            qw3lm_forward_batch(lm, &p.kv, &token, &set, 1, logits.data(), row0, rows);
        }
        if (end_at >= 0) {
            ended++;
            printf("try %d: ended at %.2f s (%+.2f s from the score's end%s)", k, end_at / 25.0, (end_at - score_end) / 25.0,
                   end_at >= score_end - window && window > 0 && yue2_end_forced ? ", pushed" : "");
        } else {
            printf("try %d: did not end", k);
        }
        printf("; highest own P(end) %.2g at %.2f s\n", best, best_at / 25.0);
        fflush(stdout);
    }
    printf("%d of %d ended, push %s\n", ended, tries, window > 0 ? "on" : "off");
    fflush(stdout);
    _exit(0);  // skip teardown
}

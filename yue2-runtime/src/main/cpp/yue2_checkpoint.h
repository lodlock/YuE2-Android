// Checkpoints (ours, MIT): what a job has finished so far, so a job whose process ended can go on from there (patch
// yue2-checkpoint). Files next to the song: <base>.score.ckpt and <base>.music.ckpt (tokens and the checks' counters, every
// 100 tokens) and <base>.sound.ckpt (the half-shaped latents, after every flow step). Each starts with a hash of
// what it belongs to; a file that does not match is ignored. Each is written beside the old one and then renamed,
// so a process that ends while writing leaves the last good one. The app deletes them when the song is finished.
#pragma once
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

inline std::string yue2_checkpoint_base;  // "": off

static const uint32_t YUE2_CHECKPOINT_MAGIC = 0x314b4359;  // "YCK1"

inline uint64_t yue2_hash(const void * data, size_t bytes, uint64_t h = 1469598103934665603ull) {
    const unsigned char * p = (const unsigned char *) data;
    for (size_t i = 0; i < bytes; i++) h = (h ^ p[i]) * 1099511628211ull;
    return h;
}

inline void yue2_checkpoint_write(const char * name, uint64_t key, const std::vector<int64_t> & head, const void * data, size_t bytes) {
    if (yue2_checkpoint_base.empty()) return;
    const std::string path = yue2_checkpoint_base + "." + name + ".ckpt", temp = path + ".tmp";
    const uint64_t    sizes[2] = { head.size(), bytes };
    FILE *            f  = fopen(temp.c_str(), "wb");
    bool              ok = f && fwrite(&YUE2_CHECKPOINT_MAGIC, 4, 1, f) == 1 && fwrite(&key, 8, 1, f) == 1 && fwrite(sizes, 8, 2, f) == 2 &&
              fwrite(head.data(), 8, head.size(), f) == head.size() && (bytes == 0 || fwrite(data, 1, bytes, f) == bytes);
    if (f) ok = fclose(f) == 0 && ok;
    if (ok) {
        ok = rename(temp.c_str(), path.c_str()) == 0;
    }
    if (!ok) {
        remove(temp.c_str());
        fprintf(stderr, "[Checkpoint] could not save the %s: this job cannot be continued from here\n", name);
    }
}

inline bool yue2_checkpoint_read(const char * name, uint64_t key, std::vector<int64_t> & head, std::vector<char> & data) {
    if (yue2_checkpoint_base.empty()) return false;
    FILE * f = fopen((yue2_checkpoint_base + "." + name + ".ckpt").c_str(), "rb");
    if (!f) return false;
    uint32_t magic    = 0;
    uint64_t of       = 0;
    uint64_t sizes[2] = { 0, 0 };
    bool     ok = fread(&magic, 4, 1, f) == 1 && magic == YUE2_CHECKPOINT_MAGIC && fread(&of, 8, 1, f) == 1 && fread(sizes, 8, 2, f) == 2 &&
              sizes[0] < 4096 && sizes[1] < (64u << 20);
    if (ok) {
        head.resize((size_t) sizes[0]);
        data.resize((size_t) sizes[1]);
        ok = fread(head.data(), 8, head.size(), f) == head.size() && fread(data.data(), 1, data.size(), f) == data.size();
    }
    fclose(f);
    if (ok && of != key) {
        fprintf(stderr, "[Checkpoint] the saved %s belongs to another job: starting over\n", name);
        ok = false;
    }
    return ok;
}

// The flow solver's state after `step` of its steps.
inline int yue2_sound_load(uint64_t key, int steps, float * state, size_t count) {
    std::vector<int64_t> head;
    std::vector<char>    data;
    if (!yue2_checkpoint_read("sound", key, head, data) || head.size() != 1 || data.size() != count * sizeof(float)) return 0;
    if (head[0] < 1 || head[0] > steps) return 0;
    std::copy(data.begin(), data.end(), (char *) state);
    fprintf(stderr, "[Checkpoint] the sound goes on after step %d of %d\n", (int) head[0], steps);
    return (int) head[0];
}

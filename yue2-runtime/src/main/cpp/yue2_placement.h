#pragma once
// YuE2-Android addition, appended to the build's copy of yue2.cpp's backend.h (see CMakeLists.txt).
//
// Reports where each graph's operations were placed: after the scheduler assigns a graph, count
// its compute nodes per backend and name the operation types that stayed on the CPU. One
// "[Placement]" line per stage and graph shape, so a stage is called NPU only when its work ran
// there. Counting happens at allocation, outside the compute loop, so it does not slow it down.

#include <map>
#include <mutex>
#include <set>
#include <string>
#include <tuple>

// Stage name per scheduler: each model creates its scheduler right after backend_init(label).
// Plain inline (not static) so every translation unit shares one map: models load in
// model-store.cpp but run from the engine.
inline std::mutex & yue2_placement_mu() {
    static std::mutex mu;
    return mu;
}

inline std::map<ggml_backend_sched_t, std::string> & yue2_sched_labels() {
    static std::map<ggml_backend_sched_t, std::string> labels;
    return labels;
}

inline void yue2_placement_record(ggml_backend_sched_t sched, struct ggml_cgraph * graph) {
    static std::set<std::tuple<std::string, int, int>> seen;  // (stage, nodes, splits)
    const int   n      = ggml_graph_n_nodes(graph);
    const int   splits = ggml_backend_sched_get_n_splits(sched);
    std::string stage  = "?";
    {
        std::lock_guard<std::mutex> lock(yue2_placement_mu());
        auto it = yue2_sched_labels().find(sched);
        if (it != yue2_sched_labels().end()) {
            stage = it->second;
        }
        if (!seen.insert({ stage, n, splits }).second) {
            return;
        }
    }
    std::map<std::string, int> per_backend;
    std::map<std::string, int> cpu_ops;
    int                        mul_mat_total = 0;
    std::map<std::string, int> mul_mat_per_backend;
    for (int i = 0; i < n; i++) {
        struct ggml_tensor * node = ggml_graph_node(graph, i);
        switch (node->op) {
            case GGML_OP_NONE: case GGML_OP_VIEW: case GGML_OP_RESHAPE:
            case GGML_OP_PERMUTE: case GGML_OP_TRANSPOSE:
                continue;
            default:
                break;
        }
        ggml_backend_t b    = ggml_backend_sched_get_tensor_backend(sched, node);
        std::string    name = b ? ggml_backend_name(b) : "none";
        per_backend[name]++;
        if (node->op == GGML_OP_MUL_MAT || node->op == GGML_OP_MUL_MAT_ID) {
            mul_mat_total++;
            mul_mat_per_backend[name]++;
        }
        if (b && strcmp(ggml_backend_name(b), "CPU") == 0) {
            cpu_ops[ggml_op_desc(node)]++;
        }
    }
    std::string line = "[Placement] " + stage + ": " + std::to_string(n) + " nodes, " + std::to_string(splits) + " splits;";
    for (auto & kv : per_backend) {
        line += " " + kv.first + "=" + std::to_string(kv.second);
    }
    line += "; mul_mat";
    for (auto & kv : mul_mat_per_backend) {
        line += " " + kv.first + "=" + std::to_string(kv.second);
    }
    line += "/" + std::to_string(mul_mat_total);
    if (!cpu_ops.empty() && per_backend.size() > 1) {
        line += "; on CPU:";
        for (auto & kv : cpu_ops) {
            line += " " + kv.first + "x" + std::to_string(kv.second);
        }
    }
    fprintf(stderr, "%s\n", line.c_str());
}

inline bool yue2_sched_alloc_graph(ggml_backend_sched_t sched, struct ggml_cgraph * graph) {
    bool ok = ggml_backend_sched_alloc_graph(sched, graph);
    if (ok) {
        yue2_placement_record(sched, graph);
    }
    return ok;
}
#define ggml_backend_sched_alloc_graph yue2_sched_alloc_graph

inline ggml_backend_sched_t yue2_backend_sched_new(BackendPair bp, int max_nodes) {
    ggml_backend_sched_t sched = backend_sched_new(bp, max_nodes);
    if (sched) {
        std::lock_guard<std::mutex> lock(yue2_placement_mu());
        yue2_sched_labels()[sched] = yue2_current_label ? yue2_current_label : "?";
    }
    return sched;
}
#define backend_sched_new yue2_backend_sched_new

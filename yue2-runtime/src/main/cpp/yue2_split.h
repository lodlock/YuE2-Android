#pragma once
// YuE2-Android addition (MIT), appended to the build's copy of yue2.cpp's backend.h after
// yue2_placement.h (see CMakeLists.txt). Used by patch yue2-two-sessions.
//
// Two NPU sessions. One ggml-hexagon session maps at most ~3.2 GB (its DSP address space), and a
// long song at Q8_0 needs the LM weights plus the KV cache in that one window. With
// GGML_HEXAGON_DEVICES=2 ggml-hexagon opens a second session (HTP1) on the same DSP, with a window
// of its own. The engine then splits the backbone by layer: layers below yue2_split_layer (and
// their KV cache, and the token embedding) stay on HTP0; the layers from yue2_split_layer on (and
// their KV cache, the final norm and the LM head) go to HTP1. The NAR half follows the same
// split, since its layer l reads the KV cache of layer l. Every op then runs in the session that
// holds its weights and its cache; only activations cross, once per pass. A session that reads a
// tensor of the other maps that whole buffer into its own window, so nothing else may cross.

#include <cstdio>
#include <cstdlib>

// First layer on the second session; 0 keeps everything on one device (the default).
inline int          yue2_split_layer  = 0;
inline const char * yue2_split_device = "HTP1";

inline bool yue2_split_active() {
    return yue2_split_layer > 0;
}

// Device of the second session. The engine checks that it exists before a split job starts, so
// a missing one here is a bug: stop rather than quietly load everything on one session.
inline ggml_backend_dev_t yue2_split_dev() {
    ggml_backend_dev_t d = ggml_backend_dev_by_name(yue2_split_device);
    if (!d) {
        fprintf(stderr, "[Split] FATAL: device %s not available for the two-session split\n", yue2_split_device);
        exit(1);
    }
    return d;
}

// A backend on the second session for a module (LM, NAR), or null when the split is off.
inline ggml_backend_t yue2_split_backend(const char * label) {
    if (!yue2_split_active()) {
        return nullptr;
    }
    ggml_backend_t b = ggml_backend_dev_init(yue2_split_dev(), nullptr);
    if (!b) {
        fprintf(stderr, "[Split] FATAL: cannot open a backend on %s\n", yue2_split_device);
        exit(1);
    }
    fprintf(stderr, "[Split] %s: layers 0..%d on %s, layers %d.. on %s\n", label, yue2_split_layer - 1,
            g_backend_device ? g_backend_device : "?", yue2_split_layer, yue2_split_device);
    return b;
}

// Scheduler over both sessions and the CPU, labelled for the placement report. The first
// session comes first: an op whose inputs give no backend falls to it, as on one session.
inline ggml_backend_sched_t yue2_split_sched_new(BackendPair bp, ggml_backend_t second, int max_nodes) {
    ggml_backend_t             backends[3] = { bp.backend, second, bp.cpu_backend };
    ggml_backend_buffer_type_t bufts[3]    = { ggml_backend_get_default_buffer_type(bp.backend),
                                               ggml_backend_get_default_buffer_type(second), nullptr };
    ggml_backend_dev_t         dev0        = ggml_backend_get_device(bp.backend);
    ggml_backend_buffer_type_t host        = dev0 ? ggml_backend_dev_host_buffer_type(dev0) : nullptr;
    bufts[2] = host ? host : ggml_backend_get_default_buffer_type(bp.cpu_backend);
    ggml_backend_sched_t sched = ggml_backend_sched_new(backends, bufts, 3, max_nodes, false, true);
    if (!sched) {
        fprintf(stderr, "[Split] FATAL: failed to create the two-session scheduler\n");
        exit(1);
    }
    std::lock_guard<std::mutex> lock(yue2_placement_mu());
    yue2_sched_labels()[sched] = yue2_current_label ? yue2_current_label : "?";
    return sched;
}

// True for a layer that lives on the second session.
inline bool yue2_split_on_second(int layer) {
    return yue2_split_active() && layer >= yue2_split_layer;
}

// yue2_engine_jni.cpp - the JNI face of yue2.cpp's generation pipeline.
//
// One blocking call runs a whole request (plan or supplied score -> semantic tokens -> flow
// matching -> VAE -> audio file), the way yue2.cpp's yue-synth tool does, with three additions
// for Android:
//  - every line yue2.cpp writes to stderr (its progress and timing reports) is captured through a
//    pipe and handed to a Java listener, so it reaches the diagnostics log;
//  - a cancel flag that the pipeline polls between steps;
//  - errors come back as a result object instead of a process exit where yue2.cpp allows it.
//
// This library is meant to run in its own process (see Yue2EngineService): a few yue2.cpp paths
// still call exit() on fatal load errors, which must not take the app down.

#include <android/log.h>
#include <fcntl.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <exception>
#include <string>
#include <thread>
#include <vector>

#include "audio-io.h"
#include "yue2_ending.h"
#include "backend.h"
#include "pipeline.h"
#include "request.h"
#include "sheetsage.h"
#include "yue2_redraw_plan.h"
#include "version.h"

#define TAG "YuE2Engine"

static std::atomic<bool> g_cancel{false};
static std::atomic<bool> g_busy{false};
static std::atomic<bool> g_fresh{true};  // no step timed yet in this job
static JavaVM *          g_vm = nullptr;

// The pipeline asks between its steps (each music token, flow step and 20 s decoder tile) whether to stop. That is also where a hot phone gets
// its rest: a share of the time the step took, or a pause until the phone has cooled.
static std::atomic<int> g_rest{0};  // percent of the step's time; -1: pause
static double           g_rested_s = 0.0;

static bool is_cancelled(void *) {
    using clock = std::chrono::steady_clock;
    static clock::time_point last;
    static int               said = 0;
    static bool              waited = false;  // a full pause did not cool the phone
    const clock::time_point  start = clock::now();
    const double             busy  = g_fresh.exchange(false) ? 0.0 : std::chrono::duration<double>(start - last).count();
    if (busy == 0.0) said = 0, waited = false;
    auto elapsed = [&] { return std::chrono::duration<double>(clock::now() - start).count(); };
    for (bool held = false; !g_cancel.load();) {
        const int wanted  = g_rest.load();
        if (wanted >= 0) waited = false;
        const int percent = wanted < 0 && waited ? 100 : wanted;
        if (percent != said) {
            if (percent < 0) fprintf(stderr, "[Heat] the phone is very hot: pausing until it has cooled\n");
            else if (percent > 0) fprintf(stderr, "[Heat] the phone is hot: resting %d%% of each step's time\n", percent);
            else fprintf(stderr, "[Heat] cooled down: full speed again\n");
            said = percent;
        }
        if (percent >= 0 && held) break;
        // A phone that stays hot for ten minutes without work is not heated by this job: go on gently
        if (percent < 0 && elapsed() >= 600.0) {
            waited = true;
            continue;
        }
        if (percent >= 0 && elapsed() >= std::min(20.0, busy * percent / 100.0)) break;
        held = percent < 0;
        std::this_thread::sleep_for(std::chrono::milliseconds(held ? 250 : 5));
    }
    g_rested_s += elapsed();
    last = clock::now();
    return g_cancel.load();
}

JNIEXPORT jint JNI_OnLoad(JavaVM * vm, void *) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

// ---- stderr capture ---------------------------------------------------------------------------

class StderrCapture {
  public:
    StderrCapture(jobject listener, jmethodID on_line) : listener_(listener), on_line_(on_line) {}

    bool start() {
        if (pipe(fds_) != 0) return false;
        fflush(stderr);
        saved_ = dup(STDERR_FILENO);
        if (saved_ < 0 || dup2(fds_[1], STDERR_FILENO) < 0) return false;
        close(fds_[1]);
        setvbuf(stderr, nullptr, _IONBF, 0);
        reader_ = std::thread([this] { run(); });
        return true;
    }

    void stop() {
        fflush(stderr);
        if (saved_ >= 0) {
            dup2(saved_, STDERR_FILENO);  // the pipe loses its last writer: the reader sees EOF
            close(saved_);
            saved_ = -1;
        }
        if (reader_.joinable()) reader_.join();
        close(fds_[0]);
    }

  private:
    void emit(JNIEnv * env, const std::string & line) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "%s", line.c_str());
        jbyteArray bytes = env->NewByteArray((jsize) line.size());
        env->SetByteArrayRegion(bytes, 0, (jsize) line.size(), (const jbyte *) line.data());
        env->CallVoidMethod(listener_, on_line_, bytes);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(bytes);
    }

    void run() {
        JNIEnv * env = nullptr;
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        std::string pending;
        char        buf[4096];
        for (;;) {
            ssize_t n = read(fds_[0], buf, sizeof(buf));
            if (n <= 0) break;
            pending.append(buf, (size_t) n);
            size_t pos;
            while ((pos = pending.find_first_of("\r\n")) != std::string::npos) {
                std::string line = pending.substr(0, pos);
                pending.erase(0, pos + 1);
                if (!line.empty()) emit(env, line);
            }
        }
        if (!pending.empty()) emit(env, pending);
        g_vm->DetachCurrentThread();
    }

    jobject     listener_;
    jmethodID   on_line_;
    int         fds_[2] = { -1, -1 };
    int         saved_  = -1;
    std::thread reader_;
};

// ---- helpers ----------------------------------------------------------------------------------

static std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return "";
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string  out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

static std::string json_escape(const std::string & s) {
    std::string out;
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char b[8];
                    snprintf(b, sizeof(b), "\\u%04x", c);
                    out += b;
                } else {
                    out += (char) c;
                }
        }
    }
    return out;
}

static bool write_text(const std::string & path, const std::string & text) {
    FILE * f = fopen(path.c_str(), "wb");
    if (!f) return false;
    bool ok = fwrite(text.data(), 1, text.size(), f) == text.size();
    return fclose(f) == 0 && ok;
}

static std::string failure(const std::string & stage, const std::string & error) {
    return "{\"ok\":false,\"stage\":\"" + json_escape(stage) + "\",\"error\":\"" + json_escape(error) + "\"}";
}

// Picks the compute device for every stage before any model loads. mode is "cpu", "npu" (strict:
// fail when the Hexagon NPU cannot start) or "auto" (NPU when it starts, else CPU with a loud
// FALLBACK line). The NPU is probed with a trial session first, because yue2.cpp's backend_init
// exits the process when the chosen device fails. Returns an error for strict mode, else "".
static std::string select_device(const std::string & mode, std::string * chosen) {
    backend_load();
    std::string list;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        list += std::string(list.empty() ? "" : ", ") + ggml_backend_dev_name(ggml_backend_dev_get(i));
    }
    fprintf(stderr, "[Engine] device mode %s; devices: %s\n", mode.c_str(), list.empty() ? "none" : list.c_str());
    if (mode == "cpu") {
        backend_set_device("CPU");
        *chosen = "CPU";
        return "";
    }
    std::string        why;
    ggml_backend_dev_t htp = ggml_backend_dev_by_name("HTP0");
    if (!htp) {
#ifdef YUE2_HEXAGON
        why = "Hexagon NPU not available (FastRPC driver missing or DSP refused; see ggml-hex lines)";
#else
        why = "this build has no Hexagon NPU backend";
#endif
    } else {
        try {
            ggml_backend_t b = ggml_backend_dev_init(htp, nullptr);
            if (b) {
                ggml_backend_free(b);
            } else {
                why = "Hexagon NPU session returned no backend";
            }
        } catch (const std::exception & e) {
            why = std::string("Hexagon NPU session failed: ") + e.what();
        }
    }
    if (why.empty()) {
        backend_set_device("HTP0");
        *chosen = "HTP0";
        fprintf(stderr, "[Engine] device HTP0 (Hexagon NPU) session opened\n");
        return "";
    }
    if (mode == "npu") {
        fprintf(stderr, "[Engine] NPU required but unavailable: %s\n", why.c_str());
        return why;
    }
    fprintf(stderr, "[Engine] FALLBACK: NPU unavailable (%s); every stage runs on CPU\n", why.c_str());
    backend_set_device("CPU");
    *chosen = "CPU";
    return "";
}

// Runs one request. out_base is a path without extension: the audio goes to out_base.mp3/.wav,
// the score to out_base.abc and the replay request to out_base.json.
static std::string generate(const std::string & request_json,
                            const std::string & model_path,
                            const std::string & vae_path,
                            const std::string & out_base,
                            int                 max_seq,
                            const std::string & device_mode,
                            int                 split_layer,
                            int                 end_start,
                            int                 end_stop,
                            int                 outro_start,
                            const std::string & redraw_json,
                            int                 outro_from,
                            int                 rest_limit) {
    Yue2Request r;
    request_init(&r);
    if (!request_parse_json(&r, request_json.c_str())) return failure("request", "request JSON rejected by yue2.cpp");
    r.lm_batch_size    = 1;
    r.synth_batch_size = 1;
    request_resolve_seed(&r);

    bool      is_mp3  = true;
    WavFormat wav_fmt = WAV_S16;
    if (!audio_parse_format(r.output_format.c_str(), is_mp3, wav_fmt)) return failure("request", "unknown output format");

    std::string device;
    std::string device_error = select_device(device_mode, &device);
    if (!device_error.empty()) return failure("device", device_error);

    // Two NPU sessions (yue2_split.h, patch yue2-two-sessions): the app asks for it only when one
    // session's memory window is too small for the job, and the service then started ggml-hexagon
    // with GGML_HEXAGON_DEVICES=2. A missing second session fails the job: never a quiet single one.
    yue2_split_layer = 0;
    // Host tests only: YUE2_TEST_SPLIT_DEVICE=CPU runs the split code paths on a second CPU
    // backend, whose output must match an unsplit run bit for bit. The app never sets it.
    const char * test_split = getenv("YUE2_TEST_SPLIT_DEVICE");
    if (test_split && *test_split) {
        yue2_split_device = test_split;
        fprintf(stderr, "[Engine] TEST: split device %s\n", test_split);
    }
    if (split_layer > 0 && (device != "CPU" || (test_split && *test_split))) {
        if (!ggml_backend_dev_by_name(yue2_split_device)) {
            fprintf(stderr, "[Engine] two NPU sessions required but %s is not available\n", yue2_split_device);
            return failure("device", std::string("the second NPU session (") + yue2_split_device +
                                         ") did not open; see the ggml-hex lines");
        }
        yue2_split_layer = split_layer;
        fprintf(stderr, "[Engine] two NPU sessions: layers 0..%d on %s, %d.. on %s\n", split_layer - 1,
                device.c_str(), split_layer, yue2_split_device);
    } else if (split_layer > 0) {
        fprintf(stderr, "[Engine] two NPU sessions requested, but the job runs on the CPU: no split\n");
    }

    fprintf(stderr, "[Engine] yue2.cpp %s, max_seq %d, cot %s, duration %.1f s, steps %d, seeds %lld/%lld\n", YUE2_VERSION,
            max_seq, r.cot.c_str(), r.duration, r.steps, (long long) r.lm_seed, (long long) r.seed);

    // A job that never writes its own score samples only music tokens: load just that window of
    // the LM head (patch yue2-lm-head-window), which then runs on the NPU and needs less memory.
    Yue2Cot    cot_mode    = YUE2_COT_OFF;
    const bool plans_score = yue2_cot_parse(r.cot, &cot_mode) && cot_mode != YUE2_COT_OFF && r.abc.empty();
    if (plans_score) {
        yue2_lm_head_window_row0 = 0;
        yue2_lm_head_window_rows = 0;
    } else {
        yue2_phase_rows(YUE2_PHASE_SEMANTIC, &yue2_lm_head_window_row0, &yue2_lm_head_window_rows);
    }
    fprintf(stderr, "[Engine] LM head: %s\n", plans_score ? "full (the model writes its own score)" : "music-token window only");

    yue2_vae_row_split = device != "CPU";

    yue2_end_start = end_start;
    yue2_end_stop = end_stop;
    yue2_end_forced = false;
    yue2_outro_begin(outro_start, rest_limit);
    if (outro_start > 0) {
        fprintf(stderr, "[Ending] the score has no singing from %.1f s: an outro that sings is a fault\n", outro_start / 25.0);
    }
    if (end_start > 0) {
        fprintf(stderr, "[Ending] ending with the score: the end token is raised from %.2f s, and the song stops by %.2f s\n",
                end_start / 25.0, end_stop / 25.0);
    }

    ModelStore *       store = store_create(EVICT_STRICT);
    Yue2Pipeline       pipeline;
    Yue2PipelineParams params;
    params.max_seq = max_seq;
    pipeline.store = store;
    if (!pipeline_configure(&pipeline, model_path.c_str(), vae_path.c_str(), params)) {
        store_free(store);
        return failure("configure", "could not read the backbone (tokenizer or config)");
    }

    // Prompts for checking the sections and for drawing a singing outro again
    if (!redraw_json.empty() && cot_mode != YUE2_COT_OFF) {
        BPETokenizer * tok = store_bpe(store, model_path.c_str());
        yue2_load_redraw_plan(redraw_json, outro_from, cot_mode, [tok](const std::string & s) { return bpe_encode(tok, s); });
    }

    yue2_checkpoint_base = out_base;  // goes on from what an earlier run of this job left there
    std::vector<Yue2Song> songs;
    std::string           error;
    bool                  ok = pipeline_generate(&pipeline, r, &songs, &error, is_cancelled, nullptr);
    pipeline_free(&pipeline);
    store_free(store);
    if (!ok || songs.empty()) {
        if (g_cancel.load()) return failure("cancelled", "cancelled");
        if (yue2_redo_clean) return failure("nothing_to_fix", "nothing to fix");
        return failure("generate", error.empty() ? "generation failed (see log)" : error);
    }

    Yue2Song &  song       = songs[0];
    double faded_s = 0.0;
    if (song.truncated) {
        faded_s = yue2_fade_tail(song.audio.data(), song.T_audio, YUE2_SAMPLE_RATE, 3.0);
        fprintf(stderr, "[Ending] the length cap came before the model's end token: faded the last %.1f s of %.1f s\n",
                faded_s, (double) song.T_audio / YUE2_SAMPLE_RATE);
    } else if (yue2_end_forced) {
        faded_s = yue2_fade_tail(song.audio.data(), song.T_audio, YUE2_SAMPLE_RATE, 1.0);
        fprintf(stderr, "[Ending] ended with the score at %.1f s: faded the last %.1f s\n",
                (double) song.T_audio / YUE2_SAMPLE_RATE, faded_s);
    } else {
        fprintf(stderr, "[Ending] the model ended the song itself at %.1f s\n", (double) song.T_audio / YUE2_SAMPLE_RATE);
    }
    std::string audio_path = out_base + (is_mp3 ? ".mp3" : ".wav");
    if (!audio_write(audio_path.c_str(), song.audio.data(), song.T_audio, YUE2_SAMPLE_RATE, is_mp3, wav_fmt,
                     r.mp3_bitrate, r.peak_clip)) {
        return failure("write", "cannot write " + audio_path);
    }
    // song.score is the supplied ABC when one was given, else the model's own plan
    std::string score = song.score.empty() ? r.abc : song.score;
    if (!score.empty()) write_text(out_base + ".abc", score);
    Yue2Request replay = request_replay(r, score, pipeline_format_tokens(song.tokens), 0, 0);
    write_text(out_base + ".json", request_to_json(&replay) + "\n");

    char nums[256];
    snprintf(nums, sizeof(nums),
             "\"device\":\"%s\",\"seconds\":%.3f,\"frames\":%d,\"truncated\":%s,\"lm_seed\":%lld,\"seed\":%lld,\"score_generated\":%s,\"faded_s\":%.2f,\"rested_s\":%.1f",
             (yue2_split_layer > 0 ? device + "+" + yue2_split_device : device).c_str(), (double) song.T_audio / YUE2_SAMPLE_RATE, song.T_lat, song.truncated ? "true" : "false",
             (long long) replay.lm_seed, (long long) replay.seed,
             r.cot != "off" && r.abc.empty() && !song.score.empty() ? "true" : "false", faded_s, g_rested_s);
    std::string faults;  // what the checks found: fixed already, or only reported (yue2_ask)
    for (const Yue2Fault & f : yue2_faults) {
        char one[64];
        snprintf(one, sizeof(one), "%s{\"kind\":\"%s\",\"at\":%.1f}", faults.empty() ? "" : ",", f.kind, f.at / 25.0);
        faults += one;
    }
    return "{\"ok\":true," + std::string(nums) + ",\"faults\":[" + faults + "],\"faults_fixed\":" + (yue2_ask ? "false" : "true") +
           ",\"audio\":\"" + json_escape(audio_path) + "\",\"score\":\"" +
           json_escape(score.empty() ? "" : out_base + ".abc") + "\",\"replay\":\"" + json_escape(out_base + ".json") +
           "\"}";
}

// A recording (WAV or MP3) to an ABC score in YuE2's own two-voice format, with yue2.cpp's SheetSage2
// transcriber. CPU only: its graphs have not been tried on the NPU. Cannot be cancelled from inside;
// the service ends the process instead.
static std::string transcribe(const std::string & model_path, const std::string & audio_path, const std::string & out_path) {
    backend_load();
    backend_set_device("CPU");
    fprintf(stderr, "[Engine] transcriber on the CPU\n");
    int                T = 0, sr = 0;
    float *            planar = audio_read(audio_path.c_str(), &T, &sr);
    std::vector<float> audio;
    if (!planar || !mert_mono_24k(planar, T, sr, &audio)) return failure("audio", "the recording could not be read");
    SheetSage2 m;
    if (!ss2_load(&m, model_path.c_str())) return failure("load_transcriber", "the transcriber did not load (see log)");
    DebugDumper dump;
    debug_init(&dump, nullptr);
    std::string abc, error;
    const bool  ok = ss2_transcribe(&m, audio.data(), (int) audio.size(), false, &abc, &error, &dump);
    ss2_free(&m);
    if (!ok) return failure("transcribe", error.empty() ? "no score could be written (see log)" : error);
    if (!write_text(out_path, abc)) return failure("write", "cannot write the score");
    char nums[64];
    snprintf(nums, sizeof(nums), "\"seconds\":%.3f", (double) audio.size() / 24000.0);
    return "{\"ok\":true,\"device\":\"CPU\",\"score_generated\":true," + std::string(nums) + ",\"score\":\"" +
           json_escape(out_path) + "\"}";
}

// ---- JNI --------------------------------------------------------------------------------------

// Runs one job with its stderr going to the listener, and turns exceptions into a failure result.
template <typename Job> static jstring run_job(JNIEnv * env, jobject listener, int cpu_threads, Job job) {
    if (g_busy.exchange(true)) return env->NewStringUTF(failure("busy", "another job is already running").c_str());
    g_cancel   = false;
    g_fresh    = true;
    g_rested_s = 0.0;
    yue2_cpu_threads_override = cpu_threads > 0 ? cpu_threads : 0;  // see CMakeLists.txt

    jclass    cls     = env->GetObjectClass(listener);
    jmethodID on_line = env->GetMethodID(cls, "onLine", "([B)V");
    jobject   global  = env->NewGlobalRef(listener);

    StderrCapture capture(global, on_line);
    bool          capturing = capture.start();

    std::string result;
    try {
        result = job();
    } catch (const std::bad_alloc &) {
        result = failure("memory", "out of memory (std::bad_alloc)");
    } catch (const std::exception & e) {
        result = failure("exception", e.what());
    } catch (...) {
        result = failure("exception", "unknown C++ exception");
    }
    if (capturing) capture.stop();
    env->DeleteGlobalRef(global);
    g_busy = false;
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_postcog_yue2_runtime_engine_NativeEngine_nativeGenerate(JNIEnv * env, jclass, jstring request_json,
                                                                  jstring model_path, jstring vae_path,
                                                                  jstring out_base, jint max_seq, jint cpu_threads,
                                                                  jstring device_mode, jint split_layer,
                                                                  jint end_start, jint end_stop, jint outro_start,
                                                                  jstring redraw_json, jint outro_from, jint rest_limit,
                                                                  jobject listener) {
    return run_job(env, listener, (int) cpu_threads, [&] {
        return generate(jstr(env, request_json), jstr(env, model_path), jstr(env, vae_path), jstr(env, out_base),
                        (int) max_seq, jstr(env, device_mode), (int) split_layer, (int) end_start, (int) end_stop,
                        (int) outro_start, jstr(env, redraw_json), (int) outro_from, (int) rest_limit);
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_postcog_yue2_runtime_engine_NativeEngine_nativeTranscribe(JNIEnv * env, jclass, jstring model_path,
                                                                    jstring audio_path, jstring out_path,
                                                                    jint cpu_threads, jobject listener) {
    return run_job(env, listener, (int) cpu_threads, [&] {
        return transcribe(jstr(env, model_path), jstr(env, audio_path), jstr(env, out_path));
    });
}

extern "C" JNIEXPORT void JNICALL Java_com_postcog_yue2_runtime_engine_NativeEngine_nativeCancel(JNIEnv *, jclass) {
    g_cancel = true;
}

extern "C" JNIEXPORT void JNICALL Java_com_postcog_yue2_runtime_engine_NativeEngine_nativeRest(JNIEnv *, jclass, jint percent) {
    g_rest = (int) percent;
}

extern "C" JNIEXPORT jstring JNICALL Java_com_postcog_yue2_runtime_engine_NativeEngine_nativeVersion(JNIEnv * env,
                                                                                                    jclass) {
    return env->NewStringUTF(YUE2_VERSION);
}

// The only door between Kotlin and the engine. Settings travel as "name=value" strings, so a new
// model or option needs no change here unless the engine itself gets a new field.
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "stable-diffusion.h"

namespace {

constexpr const char* TAG = "hexposure";

// --- log: the last lines are kept so that the app can show why something failed ---
std::mutex g_log_mutex;
std::string g_log;

void log_line(int priority, const char* text) {
    __android_log_write(priority, TAG, text);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    g_log.append(text);
    if (g_log.empty() || g_log.back() != '\n') g_log.push_back('\n');
    if (g_log.size() > 256 * 1024) g_log.erase(0, g_log.size() - 192 * 1024);
}

void on_log(sd_log_level_t level, const char* text, void*) {
    if (text == nullptr) return;
    if (level == SD_LOG_DEBUG || level == SD_LOG_VERBOSE) {
        // These lines hold the user's words, so they stay out of the phone's log unless somebody asks:
        // adb shell setprop log.tag.hexposure DEBUG
        if (__android_log_is_loggable(ANDROID_LOG_DEBUG, TAG, ANDROID_LOG_INFO)) __android_log_write(ANDROID_LOG_DEBUG, TAG, text);
        return;
    }
    log_line(level == SD_LOG_ERROR ? ANDROID_LOG_ERROR : level == SD_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO, text);
}

// C++ errors must not travel into Java: that would end the whole process without a word.
template <typename R, typename F>
R safely(const char* what, R fallback, F&& work) {
    try {
        return work();
    } catch (const std::bad_alloc&) {
        log_line(ANDROID_LOG_ERROR, (std::string("ERROR ") + what + " - there is not enough memory").c_str());
    } catch (const std::exception& e) {
        log_line(ANDROID_LOG_ERROR, (std::string("ERROR ") + what + " - " + e.what()).c_str());
    } catch (...) {
        log_line(ANDROID_LOG_ERROR, (std::string("ERROR ") + what + " - unknown").c_str());
    }
    return fallback;
}

// --- heat: the NPU backend has these, and without an NPU there is nothing to call ---
template <typename... A>
void npu(const char* name, A... values) {
    ggml_backend_reg_t reg = ggml_backend_reg_by_name("HTP");
    auto* call             = reg ? reinterpret_cast<void (*)(A...)>(ggml_backend_reg_get_proc_address(reg, name)) : nullptr;
    if (call) call(values...);
}

// The system keeps the clocks up until it is told that the work is over, also while nothing is computed.
struct Rest {
    ~Rest() { npu("ggml_backend_hexagon_rest"); }
};

// Writes into the report where the NPU's time went, for everything between its making and its end.
struct Times {
    using Call = size_t (*)(char*, size_t, bool);
    static Call call() {
        ggml_backend_reg_t reg = ggml_backend_reg_by_name("HTP");
        return reg ? reinterpret_cast<Call>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_hexagon_times")) : nullptr;
    }
    Times() {
        if (Call times = call()) times(nullptr, 0, true);
    }
    ~Times() {
        Call times = call();
        if (!times) return;
        std::vector<char> text(12000);
        if (times(text.data(), text.size(), true) == 0) return;
        std::stringstream lines(text.data());
        std::string line;
        log_line(ANDROID_LOG_INFO, "Where the time went on the AI processor:");
        for (int i = 0; i < 40 && std::getline(lines, line); ++i) log_line(ANDROID_LOG_INFO, line.c_str());
    }
};

// --- settings ---
class Settings {
public:
    Settings(JNIEnv* env, jobjectArray pairs) {
        const jsize n = pairs ? env->GetArrayLength(pairs) : 0;
        for (jsize i = 0; i < n; ++i) {
            auto item = static_cast<jbyteArray>(env->GetObjectArrayElement(pairs, i));
            if (item == nullptr) continue;
            // UTF-8 bytes, because JNI strings would change emoji in prompts.
            std::string s(static_cast<size_t>(env->GetArrayLength(item)), '\0');
            env->GetByteArrayRegion(item, 0, static_cast<jsize>(s.size()), reinterpret_cast<jbyte*>(s.data()));
            env->DeleteLocalRef(item);
            const size_t eq = s.find('=');
            if (eq == std::string::npos) continue;
            values_[s.substr(0, eq)].push_back(s.substr(eq + 1));
        }
    }
    bool has(const char* key) const { return values_.count(key) != 0; }
    const char* text(const char* key) const {
        auto it = values_.find(key);
        return it == values_.end() || it->second.back().empty() ? nullptr : it->second.back().c_str();
    }
    const char* text_or_empty(const char* key) const {
        const char* v = text(key);
        return v ? v : "";
    }
    const std::vector<std::string>& all(const char* key) const {
        static const std::vector<std::string> none;
        auto it = values_.find(key);
        return it == values_.end() ? none : it->second;
    }
    int number(const char* key, int fallback) const {
        const char* v = text(key);
        return v ? static_cast<int>(strtol(v, nullptr, 10)) : fallback;
    }
    int64_t big(const char* key, int64_t fallback) const {
        const char* v = text(key);
        return v ? strtoll(v, nullptr, 10) : fallback;
    }
    float real(const char* key, float fallback) const {
        const char* v = text(key);
        return v ? strtof(v, nullptr) : fallback;
    }
    bool yes(const char* key, bool fallback) const {
        const char* v = text(key);
        return v ? (v[0] == '1' || v[0] == 't') : fallback;
    }
    std::vector<float> reals(const char* key) const {
        std::vector<float> out;
        const char* v = text(key);
        if (!v) return out;
        std::stringstream ss(v);
        std::string part;
        while (std::getline(ss, part, ',')) out.push_back(strtof(part.c_str(), nullptr));
        return out;
    }

private:
    std::map<std::string, std::vector<std::string>> values_;
};

// --- pictures: tightly packed RGB bytes in both directions ---
struct Picture {
    std::vector<uint8_t> bytes;
    sd_image_t image{0, 0, 3, nullptr};
};

bool read_picture(JNIEnv* env, jbyteArray rgb, int w, int h, Picture& out) {
    if (rgb == nullptr) return false;
    const auto need = static_cast<jsize>(static_cast<int64_t>(w) * h * 3);
    if (w <= 0 || h <= 0 || env->GetArrayLength(rgb) != need) return false;
    out.bytes.resize(static_cast<size_t>(need));
    env->GetByteArrayRegion(rgb, 0, need, reinterpret_cast<jbyte*>(out.bytes.data()));
    out.image = {static_cast<uint32_t>(w), static_cast<uint32_t>(h), 3, out.bytes.data()};
    return true;
}

jbyteArray write_picture(JNIEnv* env, const sd_image_t& image) {
    const size_t pixels = static_cast<size_t>(image.width) * image.height;
    jbyteArray out      = env->NewByteArray(static_cast<jsize>(pixels * 3));
    if (out == nullptr || image.data == nullptr) return out;
    if (image.channel == 3) {
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(pixels * 3), reinterpret_cast<const jbyte*>(image.data));
        return out;
    }
    std::vector<uint8_t> rgb(pixels * 3);
    for (size_t i = 0; i < pixels; ++i) {
        for (uint32_t c = 0; c < 3; ++c) rgb[i * 3 + c] = image.data[i * image.channel + (image.channel > 2 ? c : 0)];
    }
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(rgb.size()), reinterpret_cast<const jbyte*>(rgb.data()));
    return out;
}

// --- callbacks to Kotlin, only used on the thread that called run() ---
struct Listener {
    JNIEnv* env = nullptr;
    JavaVM* vm = nullptr;
    jobject target = nullptr;
    jmethodID progress = nullptr, preview = nullptr, frame = nullptr, sound = nullptr;
    sd_ctx_t* ctx = nullptr;

    Listener(JNIEnv* e, jobject t) : env(e), target(t) {
        env->GetJavaVM(&vm);
        jclass c = env->GetObjectClass(t);
        progress = env->GetMethodID(c, "onProgress", "(IIIF)V");
        preview  = env->GetMethodID(c, "onPreview", "(III[B)V");
        frame    = env->GetMethodID(c, "onFrame", "(IIII[B)V");
        sound    = env->GetMethodID(c, "onSound", "(II[F)V");
        env->DeleteLocalRef(c);
    }
    // A Kotlin exception must not stay pending while the engine goes on; stop the run instead.
    void check() const {
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
            if (ctx) sd_cancel_generation(ctx, SD_CANCEL_ALL);
        }
    }
    // The engine also reports progress from threads of its own, and those may not touch `env` at all.
    bool here() const {
        JNIEnv* current = nullptr;
        return vm->GetEnv(reinterpret_cast<void**>(&current), JNI_VERSION_1_6) == JNI_OK && current == env;
    }
};

void on_progress(int step, int steps, float seconds, void* data) {
    auto* l = static_cast<Listener*>(data);
    if (!l || !l->here()) return;
    l->env->CallVoidMethod(l->target, l->progress, static_cast<jint>(sd_get_progress_kind()), step, steps, seconds);
    l->check();
}

void on_preview(int step, int count, sd_image_t* frames, bool, void* data) {
    auto* l = static_cast<Listener*>(data);
    if (!l || !l->here() || count <= 0 || frames == nullptr) return;
    const sd_image_t& image = frames[count / 2];
    jbyteArray rgb          = write_picture(l->env, image);
    if (rgb) {
        l->env->CallVoidMethod(l->target, l->preview, step, static_cast<jint>(image.width), static_cast<jint>(image.height), rgb);
        l->env->DeleteLocalRef(rgb);
    }
    l->check();
}

// --- shared parts of picture and video settings ---
struct Loras {
    std::vector<sd_lora_t> items;
    // Each one is "weight|stage|path", stage 1 is the high noise model of two-part models.
    explicit Loras(const Settings& s) {
        for (const std::string& line : s.all("lora")) {
            const size_t a = line.find('|');
            const size_t b = a == std::string::npos ? a : line.find('|', a + 1);
            if (b == std::string::npos) continue;
            items.push_back({line[a + 1] == '1', strtof(line.c_str(), nullptr), line.c_str() + b + 1});
        }
    }
};

struct Sigmas {
    std::vector<float> main, hires;
    explicit Sigmas(const Settings& s) : main(s.reals("sigmas")), hires(s.reals("hires_sigmas")) {}
};

void fill_sampling(const Settings& s, const sd_ctx_t* ctx, sd_sample_params_t& p, std::vector<float>& sigmas) {
    p.guidance.txt_cfg            = s.real("cfg", 1.0f);
    p.guidance.distilled_guidance = s.real("guidance", p.guidance.distilled_guidance);
    p.sample_steps                = s.number("steps", p.sample_steps);
    if (const char* v = s.text("sampler")) p.sample_method = str_to_sample_method(v);
    if (p.sample_method == SAMPLE_METHOD_COUNT) p.sample_method = sd_get_default_sample_method(ctx);
    if (const char* v = s.text("scheduler")) p.scheduler = str_to_scheduler(v);
    if (p.scheduler == SCHEDULER_COUNT) p.scheduler = sd_get_default_scheduler(ctx, p.sample_method);
    p.flow_shift        = s.real("shift", p.flow_shift);
    p.eta               = s.real("eta", p.eta);
    p.extra_sample_args = s.text("sample_args");
    if (!sigmas.empty()) {
        p.custom_sigmas       = sigmas.data();
        p.custom_sigmas_count = static_cast<int>(sigmas.size());
        p.sample_steps        = static_cast<int>(sigmas.size()) - 1;
    }
}

void fill_tiling(const Settings& s, sd_tiling_params_t& t) {
    t.enabled = s.yes("vae_tiling", false);
    if (const char* v = s.text("vae_tile")) sscanf(v, "%dx%d", &t.tile_size_x, &t.tile_size_y);
    if (const char* v = s.text("vae_part")) sscanf(v, "%fx%f", &t.rel_size_x, &t.rel_size_y);
    t.target_overlap    = s.real("vae_overlap", t.target_overlap);
    t.temporal_tiling   = s.yes("vae_temporal_tiling", false);
    t.extra_tiling_args = s.text("vae_tiling_args");
}

void fill_hires(const Settings& s, sd_hires_params_t& h, std::vector<float>& sigmas) {
    h.enabled = s.yes("hires", false);
    if (!h.enabled) return;
    h.model_path         = s.text("hires_model");
    h.upscaler           = h.model_path ? SD_HIRES_UPSCALER_MODEL : SD_HIRES_UPSCALER_LANCZOS;
    h.scale              = s.real("hires_scale", 2.0f);
    h.steps              = s.number("hires_steps", 0);
    h.denoising_strength = s.real("hires_strength", h.denoising_strength);
    if (!sigmas.empty()) {
        h.custom_sigmas       = sigmas.data();
        h.custom_sigmas_count = static_cast<int>(sigmas.size());
    }
}

struct Callbacks {
    Callbacks(const Settings& s, Listener& l) {
        sd_set_progress_callback(on_progress, &l);
        const int every = s.number("preview_every", 0);
        if (every > 0) sd_set_preview_callback(on_preview, s.has("preview_tae") ? PREVIEW_TAE : PREVIEW_PROJ, every, true, false, &l);
    }
    ~Callbacks() {
        sd_set_progress_callback(nullptr, nullptr);
        sd_set_preview_callback(nullptr, PREVIEW_NONE, 1, false, false, nullptr);
    }
};

jstring to_java(JNIEnv* env, const std::string& s) {
    // Only ASCII goes this way (device names, versions, engine log).
    std::string clean;
    clean.reserve(s.size());
    for (char c : s) clean.push_back(static_cast<unsigned char>(c) < 0x80 ? c : '?');
    return env->NewStringUTF(clean.c_str());
}

}  // namespace

extern "C" {

// Must be the first call in the process: the NPU driver reads these variables only once.
JNIEXPORT void JNICALL Java_run_hexposure_engine_Native_start(JNIEnv* env, jclass, jobjectArray variables) {
    Settings s(env, variables);
    static const char* const names[] = {
        "ADSP_LIBRARY_PATH", "LD_LIBRARY_PATH", "GGML_HEXAGON_NDEV", "GGML_HEXAGON_VERBOSE", "GGML_HEXAGON_PROFILE",
        "GGML_HEXAGON_OPFUSION", "GGML_HEXAGON_OPBATCH", "GGML_HEXAGON_OPQUEUE", "GGML_HEXAGON_OPPOLL",
        "GGML_HEXAGON_HOSTBUF", "GGML_HEXAGON_ARCH", "GGML_HEXAGON_MBUF", "GGML_HEXAGON_VMEM", "GGML_HEXAGON_POWER"};
    for (const char* name : names) {
        if (const char* value = s.text(name)) setenv(name, value, 1);
    }
    sd_set_log_callback(on_log, nullptr);
}

JNIEXPORT jstring JNICALL Java_run_hexposure_engine_Native_devices(JNIEnv* env, jclass) {
    const std::string found = safely("devices", std::string(), [] {
        std::string buffer(sd_list_devices(nullptr, 0) + 1, '\0');
        sd_list_devices(buffer.data(), buffer.size());
        return std::string(buffer.c_str());
    });
    return to_java(env, found);
}

JNIEXPORT jstring JNICALL Java_run_hexposure_engine_Native_version(JNIEnv* env, jclass) {
    return to_java(env, std::string(sd_version()) + " " + sd_commit());
}

// Both may come from any thread, also in the middle of a picture.
JNIEXPORT void JNICALL Java_run_hexposure_engine_Native_power(JNIEnv*, jclass, jint level) {
    npu("ggml_backend_hexagon_set_power", static_cast<int>(level));
}
JNIEXPORT void JNICALL Java_run_hexposure_engine_Native_pause(JNIEnv*, jclass, jboolean pause) {
    npu("ggml_backend_hexagon_set_pause", static_cast<bool>(pause));
}

JNIEXPORT jstring JNICALL Java_run_hexposure_engine_Native_log(JNIEnv* env, jclass, jboolean clear) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    jstring out = to_java(env, g_log);
    if (clear) g_log.clear();
    return out;
}

JNIEXPORT jlong JNICALL Java_run_hexposure_engine_Native_open(JNIEnv* env, jclass, jobjectArray settings, jobject target) {
    Rest rest;
    Settings s(env, settings);
    Listener listener(env, target);
    if (env->ExceptionCheck()) return 0;
    sd_ctx_params_t p;
    sd_ctx_params_init(&p);
    p.model_path                      = s.text("model");
    p.diffusion_model_path            = s.text("diffusion");
    p.high_noise_diffusion_model_path = s.text("high_noise");
    p.uncond_diffusion_model_path     = s.text("uncond");
    p.clip_l_path                     = s.text("clip_l");
    p.clip_g_path                     = s.text("clip_g");
    p.clip_vision_path                = s.text("clip_vision");
    p.t5xxl_path                      = s.text("t5xxl");
    p.llm_path                        = s.text("llm");
    p.llm_vision_path                 = s.text("llm_vision");
    p.embeddings_connectors_path      = s.text("connectors");
    p.vae_path                        = s.text("vae");
    p.audio_vae_path                  = s.text("audio_vae");
    p.taesd_path                      = s.text("tae");
    p.tae_preview_only                = s.yes("tae_preview_only", false);
    p.control_net_path                = s.text("control_net");
    p.backend                         = s.text("backend");
    p.params_backend                  = s.text("params_backend");
    p.max_vram                        = s.text("max_vram");
    p.model_args                      = s.text("model_args");
    p.tensor_type_rules               = s.text("type_rules");
    p.n_threads                       = s.number("threads", 4);
    p.enable_mmap                     = s.yes("mmap", false);
    p.flash_attn                      = s.yes("flash_attn", true);
    p.diffusion_flash_attn            = s.yes("flash_attn", true);
    p.vae_conv_direct                 = s.yes("vae_conv_direct", true);
    p.diffusion_conv_direct           = s.yes("diffusion_conv_direct", false);
    p.disable_prefetch                = s.yes("no_prefetch", false);
    p.auto_fit                        = s.yes("auto_fit", p.auto_fit);
    p.rng_type                        = CPU_RNG;
    if (const char* v = s.text("weight_type")) p.wtype = str_to_sd_type(v);
    if (const char* v = s.text("lora_mode")) p.lora_apply_mode = str_to_lora_apply_mode(v);
    if (const char* v = s.text("prediction")) p.prediction = str_to_prediction(v);
    sd_set_progress_callback(on_progress, &listener);
    sd_ctx_t* ctx = safely("open", static_cast<sd_ctx_t*>(nullptr), [&] { return new_sd_ctx(&p); });
    sd_set_progress_callback(nullptr, nullptr);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL Java_run_hexposure_engine_Native_close(JNIEnv*, jclass, jlong handle) {
    if (handle) free_sd_ctx(reinterpret_cast<sd_ctx_t*>(handle));
}

// The caller makes sure that the handle isn't closed meanwhile, and asks again until the job has ended: the engine
// forgets every earlier signal when it begins a picture.
JNIEXPORT void JNICALL Java_run_hexposure_engine_Native_cancel(JNIEnv*, jclass, jlong handle) {
    if (handle) sd_cancel_generation(reinterpret_cast<sd_ctx_t*>(handle), SD_CANCEL_ALL);
}

JNIEXPORT jstring JNICALL Java_run_hexposure_engine_Native_family(JNIEnv* env, jclass, jlong handle) {
    return to_java(env, sd_get_model_version_name(reinterpret_cast<sd_ctx_t*>(handle)));
}

// images holds RGB bytes, sizes holds width and height of each, roles says what each one is for:
// 0 start picture, 1 end picture, 2 reference, 3 mask (white is redrawn), 4 control.
JNIEXPORT jint JNICALL Java_run_hexposure_engine_Native_run(JNIEnv* env, jclass, jlong handle, jobjectArray settings,
                                                            jobjectArray images, jintArray sizes, jintArray roles, jobject target) {
    auto* ctx = reinterpret_cast<sd_ctx_t*>(handle);
    if (!ctx || !target) return -1;
    Rest rest;
    Times times;
    Settings s(env, settings);
    Listener listener(env, target);
    listener.ctx = ctx;
    if (env->ExceptionCheck()) return -1;

    const jsize n = images ? env->GetArrayLength(images) : 0;
    if (n && (env->GetArrayLength(sizes) != n * 2 || env->GetArrayLength(roles) != n)) return -2;
    std::vector<jint> size(static_cast<size_t>(n) * 2), role(static_cast<size_t>(n));
    if (n) {
        env->GetIntArrayRegion(sizes, 0, n * 2, size.data());
        env->GetIntArrayRegion(roles, 0, n, role.data());
    }
    std::vector<Picture> pictures(static_cast<size_t>(n));
    std::vector<sd_image_t> references;
    sd_image_t start{}, end{}, mask{}, control{};
    std::vector<uint8_t> mask_bytes;
    for (jsize i = 0; i < n; ++i) {
        auto rgb     = static_cast<jbyteArray>(env->GetObjectArrayElement(images, i));
        const bool ok = read_picture(env, rgb, size[i * 2], size[i * 2 + 1], pictures[i]);
        env->DeleteLocalRef(rgb);
        if (!ok) return -2;
        const sd_image_t& image = pictures[i].image;
        switch (role[i]) {
            case 0: start = image; break;
            case 1: end = image; break;
            case 2: references.push_back(image); break;
            case 3:
                mask_bytes.resize(static_cast<size_t>(image.width) * image.height);
                for (size_t k = 0; k < mask_bytes.size(); ++k) mask_bytes[k] = image.data[k * 3];
                mask = {image.width, image.height, 1, mask_bytes.data()};
                break;
            case 4: control = image; break;
            default: return -2;
        }
    }

    Loras loras(s);
    Sigmas sigmas(s);
    Callbacks callbacks(s, listener);

    sd_image_t* out = nullptr;
    int count       = 0;
    bool ok         = false;
    if (s.yes("video", false)) {
        sd_vid_gen_params_t p;
        sd_vid_gen_params_init(&p);
        p.prompt           = s.text_or_empty("prompt");
        p.negative_prompt  = s.text_or_empty("negative");
        p.width            = s.number("width", p.width);
        p.height           = s.number("height", p.height);
        p.video_frames     = s.number("frames", 33);
        p.fps              = s.number("fps", 24);
        p.seed             = s.big("seed", -1);
        p.strength         = s.real("strength", 1.0f);
        p.clip_skip        = s.number("clip_skip", -1);
        p.moe_boundary     = s.real("moe_boundary", p.moe_boundary);
        p.init_image       = start;
        p.end_image        = end;
        p.ref_images       = references.empty() ? nullptr : references.data();
        p.ref_images_count = static_cast<int>(references.size());
        p.loras            = loras.items.data();
        p.lora_count       = static_cast<uint32_t>(loras.items.size());
        fill_sampling(s, ctx, p.sample_params, sigmas.main);
        fill_sampling(s, ctx, p.high_noise_sample_params, sigmas.main);
        p.high_noise_sample_params.sample_steps = s.number("high_noise_steps", -1);
        fill_tiling(s, p.vae_tiling_params);
        fill_hires(s, p.hires, sigmas.hires);
        sd_audio_t* audio = nullptr;
        ok                = safely("video", false, [&] { return generate_video(ctx, &p, &out, &count, &audio); });
        if (ok && audio && audio->data && audio->sample_count) {
            const auto total = static_cast<jsize>(audio->sample_count * audio->channels);
            jfloatArray pcm  = env->NewFloatArray(total);
            if (pcm) {
                env->SetFloatArrayRegion(pcm, 0, total, audio->data);
                env->CallVoidMethod(target, listener.sound, static_cast<jint>(audio->sample_rate), static_cast<jint>(audio->channels), pcm);
                env->DeleteLocalRef(pcm);
            }
            listener.check();
        }
        if (audio) free_sd_audio(audio);
    } else {
        sd_img_gen_params_t p;
        sd_img_gen_params_init(&p);
        p.prompt           = s.text_or_empty("prompt");
        p.negative_prompt  = s.text_or_empty("negative");
        p.width            = s.number("width", p.width);
        p.height           = s.number("height", p.height);
        p.seed             = s.big("seed", -1);
        p.strength         = s.real("strength", 0.75f);
        p.batch_count      = s.number("batch", 1);
        p.clip_skip        = s.number("clip_skip", -1);
        p.init_image       = start;
        p.mask_image       = mask;
        p.control_image    = control;
        p.control_strength = s.real("control_strength", 0.9f);
        p.ref_images       = references.empty() ? nullptr : references.data();
        p.ref_images_count = static_cast<int>(references.size());
        p.ref_image_args   = s.text("ref_args");
        p.loras            = loras.items.data();
        p.lora_count       = static_cast<uint32_t>(loras.items.size());
        fill_sampling(s, ctx, p.sample_params, sigmas.main);
        fill_tiling(s, p.vae_tiling_params);
        fill_hires(s, p.hires, sigmas.hires);
        ok = safely("picture", false, [&] { return generate_image(ctx, &p, &out, &count); });
    }

    // Some video models need a few pictures to settle. Those are made and not shown.
    const int skip = std::min(std::max(0, s.number("skip", 0)), std::max(0, count - 1));
    for (int i = 0; ok && i < skip; ++i) {
        free(out[i].data);
        out[i].data = nullptr;
    }
    for (int i = skip; ok && i < count; ++i) {
        if (out[i].data == nullptr) continue;
        jbyteArray rgb = write_picture(env, out[i]);
        if (rgb == nullptr) {
            listener.check();
            ok = false;
            break;
        }
        env->CallVoidMethod(target, listener.frame, i - skip, count - skip, static_cast<jint>(out[i].width), static_cast<jint>(out[i].height), rgb);
        env->DeleteLocalRef(rgb);
        free(out[i].data);  // 121 frames are heavy, so give each back as soon as it is handed over
        out[i].data = nullptr;
        listener.check();
    }
    if (out) free_sd_images(out, count);
    return ok ? count - skip : 0;
}

JNIEXPORT jint JNICALL Java_run_hexposure_engine_Native_upscale(JNIEnv* env, jclass, jstring model, jstring backend, jint threads,
                                                                jint tile, jbyteArray rgb, jint w, jint h, jobject target) {
    Picture in;
    if (!model || !target || !read_picture(env, rgb, w, h, in)) return -2;
    Rest rest;
    Listener listener(env, target);
    const char* path = env->GetStringUTFChars(model, nullptr);
    const char* where = backend ? env->GetStringUTFChars(backend, nullptr) : nullptr;
    upscaler_ctx_t* up = safely("upscaler", static_cast<upscaler_ctx_t*>(nullptr), [&] { return new_upscaler_ctx(path, true, threads, tile, where, nullptr); });
    env->ReleaseStringUTFChars(model, path);
    if (where) env->ReleaseStringUTFChars(backend, where);
    if (!up) return -1;
    sd_image_t* out = nullptr;
    int count       = 0;
    sd_set_progress_callback(on_progress, &listener);
    const bool ok = safely("upscale", false, [&] { return upscale(up, in.image, static_cast<uint32_t>(get_upscale_factor(up)), &out, &count); });
    sd_set_progress_callback(nullptr, nullptr);
    if (ok && count > 0) {
        jbyteArray big = write_picture(env, out[0]);
        if (big) env->CallVoidMethod(target, listener.frame, 0, 1, static_cast<jint>(out[0].width), static_cast<jint>(out[0].height), big);
        listener.check();
    }
    if (out) free_sd_images(out, count);
    free_upscaler_ctx(up);
    return ok ? count : 0;
}

}  // extern "C"

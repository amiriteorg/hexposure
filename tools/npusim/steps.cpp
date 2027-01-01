// Compares merged NPU steps, run by the phone's program in Qualcomm's simulator, with the plain CPU forms.
//   HEXDRY_SIM=build/npusim/v81 LD_LIBRARY_PATH=build/dryrun/bin build/npusim/steps [name]
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <random>
#include <string>
#include <vector>

#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "ggml.h"

static std::mt19937 rng(1);

struct Input {
    ggml_tensor* tensor;
    std::vector<uint8_t> data;
};

struct Graph {
    ggml_context* ctx;
    std::vector<Input> inputs;
    bool npu;

    ggml_tensor* add(ggml_tensor* t, std::vector<uint8_t> data) {
        ggml_set_input(t);
        inputs.push_back({t, std::move(data)});
        return t;
    }
    ggml_tensor* floats(ggml_type type, int64_t a, int64_t b = 1, int64_t c = 1, int64_t d = 1, float spread = 1.f) {
        auto* t = ggml_new_tensor_4d(ctx, type, a, b, c, d);
        std::normal_distribution<float> dist(0.f, spread);
        std::vector<float> v(size_t(ggml_nelements(t)));
        for (auto& x : v) x = dist(rng);
        std::vector<uint8_t> raw(ggml_nbytes(t));
        if (type == GGML_TYPE_F16) ggml_fp32_to_fp16_row(v.data(), reinterpret_cast<ggml_fp16_t*>(raw.data()), int64_t(v.size()));
        else memcpy(raw.data(), v.data(), raw.size());
        return add(t, std::move(raw));
    }
    ggml_tensor* angles(int64_t pairs, int64_t heads, int64_t tokens) {
        auto* t = ggml_new_tensor_4d(ctx, GGML_TYPE_F16, pairs, 2, heads, tokens);
        std::uniform_real_distribution<float> dist(-3.14f, 3.14f);
        std::vector<ggml_fp16_t> v(size_t(ggml_nelements(t)));
        for (int64_t cell = 0; cell < heads * tokens; ++cell)
            for (int64_t i = 0; i < pairs; ++i) {
                const float w = dist(rng);
                v[size_t(cell * 2 * pairs + i)]         = ggml_fp32_to_fp16(std::cos(w));
                v[size_t(cell * 2 * pairs + pairs + i)] = ggml_fp32_to_fp16(std::sin(w));
            }
        std::vector<uint8_t> raw(ggml_nbytes(t));
        memcpy(raw.data(), v.data(), raw.size());
        return add(t, std::move(raw));
    }
    ggml_tensor* weight8(int64_t k, int64_t n) {
        auto* t = ggml_new_tensor_2d(ctx, GGML_TYPE_I8, k, n);
        t->flags |= GGML_TENSOR_FLAG_W8_CONVROT;
        std::uniform_int_distribution<int> dist(-127, 127);
        std::vector<uint8_t> raw(size_t(k * n));
        for (auto& x : raw) x = uint8_t(int8_t(dist(rng)));
        return add(t, std::move(raw));
    }
    ggml_tensor* scales(int64_t n, float around) {
        auto* t = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, n);
        std::uniform_real_distribution<float> dist(0.5f * around, 1.5f * around);
        std::vector<float> v(static_cast<size_t>(n));
        for (auto& x : v) x = dist(rng);
        std::vector<uint8_t> raw(ggml_nbytes(t));
        memcpy(raw.data(), v.data(), raw.size());
        return add(t, std::move(raw));
    }
};

using Build = std::function<ggml_tensor*(Graph&)>;

static std::vector<float> run(ggml_backend_t backend, const Build& build, bool& supported) {
    rng.seed(1);
    ggml_init_params params{16 * 1024 * 1024, nullptr, true};
    Graph g{ggml_init(params), {}, !ggml_backend_is_cpu(backend)};
    auto* out   = build(g);
    supported   = ggml_backend_supports_op(backend, out);
    std::vector<float> result;
    if (supported) {
        auto* graph = ggml_new_graph(g.ctx);
        ggml_build_forward_expand(graph, out);
        // Weights live in the backend's weight buffers, like in the real engine.
        auto* buffer = ggml_backend_alloc_ctx_tensors(g.ctx, backend);
        if (!buffer) { printf("no memory\n"); exit(1); }
        ggml_backend_buffer_set_usage(buffer, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
        for (auto& in : g.inputs) ggml_backend_tensor_set(in.tensor, in.data.data(), 0, in.data.size());
        if (ggml_backend_graph_compute(backend, graph) != GGML_STATUS_SUCCESS) { printf("failed\n"); exit(1); }
        std::vector<uint8_t> raw(ggml_nbytes(out));
        ggml_backend_tensor_get(out, raw.data(), 0, raw.size());
        result.resize(size_t(ggml_nelements(out)));
        if (out->type == GGML_TYPE_F16) ggml_fp16_to_fp32_row(reinterpret_cast<ggml_fp16_t*>(raw.data()), result.data(), int64_t(result.size()));
        else memcpy(result.data(), raw.data(), raw.size());
        ggml_backend_buffer_free(buffer);
    }
    ggml_free(g.ctx);
    return result;
}

int main(int argc, char** argv) {
    ggml_backend_load_all();
    auto* cpu = ggml_backend_init_by_type(GGML_BACKEND_DEVICE_TYPE_CPU, nullptr);
    auto* npu = ggml_backend_init_by_name("HTP0", nullptr);
    if (!npu) { printf("no NPU device\n"); return 1; }

    std::vector<std::pair<std::string, Build>> steps;
    auto qk = [&](const char* name, int64_t dim, int64_t heads, int64_t tokens, bool weight, int theta, ggml_type type) {
        steps.emplace_back(std::string("qknorm ") + name, [=](Graph& g) {
            auto* x = g.floats(GGML_TYPE_F32, dim, heads, tokens, 1, 3.f);
            auto* w = weight ? g.scales(dim * heads, 1.f) : nullptr;
            auto* a = theta ? g.angles(dim / 2, theta == 2 ? heads : 1, tokens) : nullptr;
            return ggml_qknorm_rope_heads(g.ctx, x, w, a, 1e-6f, type);
        });
    };
    qk("video self, half", 128, 32, 70, true, 2, GGML_TYPE_F16);
    qk("video self, full", 128, 32, 70, true, 2, GGML_TYPE_F32);
    qk("audio self", 64, 32, 127, true, 2, GGML_TYPE_F16);
    qk("video to audio", 64, 32, 33, true, 1, GGML_TYPE_F16);
    qk("text keys", 128, 32, 40, true, 0, GGML_TYPE_F16);
    qk("connector, no weight", 128, 30, 17, false, 1, GGML_TYPE_F16);
    qk("one token", 64, 32, 1, true, 2, GGML_TYPE_F32);
    auto qe = [&](const char* name, int64_t dim, int64_t heads, int64_t tokens, bool weight, int theta, ggml_type type) {
        steps.emplace_back(std::string("qknorm each head, ") + name, [=](Graph& g) {
            auto* x = g.floats(GGML_TYPE_F32, dim, heads, tokens, 1, 3.f);
            auto* w = weight ? g.scales(dim, 1.f) : nullptr;
            auto* a = theta ? g.angles(dim / 2, theta == 2 ? heads : 1, tokens) : nullptr;
            return ggml_qknorm_rope_each_head(g.ctx, x, w, a, 1e-6f, type);
        });
    };
    qe("video, half", 64, 28, 130, true, 1, GGML_TYPE_F16);
    qe("video, full", 64, 28, 130, true, 1, GGML_TYPE_F32);
    qe("audio", 64, 14, 33, true, 1, GGML_TYPE_F16);
    qe("text keys", 64, 28, 40, true, 0, GGML_TYPE_F16);
    qe("wide", 128, 12, 17, false, 2, GGML_TYPE_F16);

    auto mm = [&](const char* name, int64_t k, int64_t n, int64_t m, ggml_type in, ggml_type out, int act, bool bias, float spread) {
        steps.emplace_back(std::string("convrot ") + name, [=](Graph& g) {
            auto* w = g.weight8(k, n);
            auto* s = g.scales(n, 0.02f / std::sqrt(float(k)));
            auto* b = bias ? g.floats(GGML_TYPE_F32, n, 1, 1, 1, 0.3f) : nullptr;
            auto* x = g.floats(in, k, m, 1, 1, spread);
            return ggml_mul_mat_convrot_ext(g.ctx, w, x, s, 256, nullptr, out, act, b);
        });
    };
    mm("full to full", 1024, 512, 65, GGML_TYPE_F32, GGML_TYPE_F32, GGML_CONVROT_ACT_NONE, true, 1.f);
    mm("full to half", 1024, 512, 65, GGML_TYPE_F32, GGML_TYPE_F16, GGML_CONVROT_ACT_NONE, false, 1.f);
    mm("half to full", 1024, 512, 65, GGML_TYPE_F16, GGML_TYPE_F32, GGML_CONVROT_ACT_NONE, true, 1.f);
    mm("gelu, half", 1024, 1024, 130, GGML_TYPE_F32, GGML_TYPE_F16, GGML_CONVROT_ACT_GELU, true, 2.f);
    mm("gelu, full", 1024, 1024, 130, GGML_TYPE_F32, GGML_TYPE_F32, GGML_CONVROT_ACT_GELU, true, 2.f);
    mm("swiglu", 1024, 1024, 66, GGML_TYPE_F32, GGML_TYPE_F32, GGML_CONVROT_ACT_SWIGLU, false, 2.f);
    mm("feed-forward up", 4096, 16384, 5, GGML_TYPE_F32, GGML_TYPE_F16, GGML_CONVROT_ACT_GELU, true, 2.f);
    mm("feed-forward down", 16384, 4096, 5, GGML_TYPE_F16, GGML_TYPE_F32, GGML_CONVROT_ACT_NONE, true, 1.f);
    mm("query", 4096, 4096, 5, GGML_TYPE_F32, GGML_TYPE_F32, GGML_CONVROT_ACT_NONE, true, 1.f);

    for (int ranges : {1, 2, 3})
        for (int norm : {0, 1, 2})
            steps.emplace_back("modulate " + std::to_string(ranges) + (norm == 2 ? " layer norm" : norm ? " norm" : ""), [=](Graph& g) {
                auto* x = g.floats(GGML_TYPE_F32, 4096, 50, 1, 1, 2.f);
                auto p  = [&] { return g.floats(GGML_TYPE_F32, 4096, 1, 1, 1, 0.5f); };
                ggml_tensor* s[6];
                for (auto& t : s) t = p();
                auto* out = ggml_modulate(g.ctx, x, s[0], s[1], ranges > 1 ? 20 : 0, ranges > 1 ? s[2] : nullptr, ranges > 1 ? s[3] : nullptr);
                if (ranges > 2) ggml_modulation_add_segment(out, 31, s[4], s[5]);
                if (norm == 1) ggml_modulate_set_rms_norm(out, 1e-6f);
                if (norm == 2) ggml_modulate_set_norm(out, 1e-5f);
                return out;
            });

    // Sound. Time is the fast dimension here, and the NPU counts with 16 bits inside the matrix unit.
    auto cv = [&](const char* name, int64_t time, int64_t in, int64_t out, int width, int stride, int pad, int dilation, bool transpose, bool bias) {
        steps.emplace_back(std::string("sound conv ") + name, [=](Graph& g) {
            auto* w = transpose ? g.floats(GGML_TYPE_F32, width, out, in, 1, 1.f / std::sqrt(float(width * in) / float(stride)))
                                : g.floats(GGML_TYPE_F32, width, in, out, 1, 1.f / std::sqrt(float(width * in)));
            auto* x = g.floats(GGML_TYPE_F32, time, in);
            auto* b = bias ? g.floats(GGML_TYPE_F32, out, 1, 1, 1, 0.3f) : nullptr;
            if (g.npu) return ggml_conv_1d_direct(g.ctx, w, x, b, stride, pad, dilation, transpose);
            auto* y = transpose ? ggml_conv_transpose_1d(g.ctx, w, x, stride, 0, 1) : ggml_conv_1d(g.ctx, w, x, stride, pad, dilation);
            if (transpose && pad > 0) y = ggml_cont(g.ctx, ggml_view_2d(g.ctx, y, y->ne[0] - 2 * pad, y->ne[1], y->nb[1], size_t(pad) * y->nb[0]));
            return b ? ggml_add(g.ctx, y, ggml_reshape_2d(g.ctx, b, 1, out)) : y;
        });
    };
    cv("first", 127, 32, 64, 7, 1, 3, 1, false, true);
    cv("narrow", 500, 24, 24, 3, 1, 1, 1, false, true);
    cv("dilated", 300, 16, 16, 7, 1, 15, 5, false, true);
    cv("wide", 300, 16, 16, 11, 1, 25, 5, false, true);
    cv("one channel", 333, 24, 1, 7, 1, 3, 1, false, false);
    cv("up 2", 100, 32, 16, 4, 2, 1, 1, true, true);
    cv("up 4", 100, 32, 16, 8, 4, 2, 1, true, true);
    cv("up 5", 65, 32, 16, 11, 5, 3, 1, true, true);
    auto sn = [&](const char* name, int64_t time, int64_t channels) {
        steps.emplace_back(std::string("sound snake ") + name, [=](Graph& g) {
            auto* x     = g.floats(GGML_TYPE_F32, time, channels);
            auto* alpha = g.floats(GGML_TYPE_F32, channels, 1, 1, 1, 0.5f);
            auto* beta  = g.floats(GGML_TYPE_F32, channels, 1, 1, 1, 0.5f);
            auto* up    = g.scales(12, 1.f / 12);
            auto* down  = g.scales(12, 1.f / 12);
            if (g.npu) return ggml_antialias_snake(g.ctx, x, alpha, beta, up, down, 1e-9f);
            // Each channel on its own, as the makers' code does it: repeat the ends, up by 2, sine, repeat the ends, down by 2.
            auto ends = [&](ggml_tensor* y, int left, int right) {
                auto* a = ggml_view_2d(g.ctx, y, 1, y->ne[1], y->nb[1], 0);
                auto* b = ggml_view_2d(g.ctx, y, 1, y->ne[1], y->nb[1], size_t(y->ne[0] - 1) * y->nb[0]);
                y       = ggml_concat(g.ctx, ggml_repeat_4d(g.ctx, a, left, y->ne[1], 1, 1), y, 0);
                return ggml_concat(g.ctx, y, ggml_repeat_4d(g.ctx, b, right, y->ne[1], 1, 1), 0);
            };
            auto* y = ends(x, 5, 5);
            ggml_tensor* all = nullptr;
            for (int64_t c = 0; c < channels; ++c) {
                auto* one = ggml_cont(g.ctx, ggml_view_2d(g.ctx, y, y->ne[0], 1, y->nb[1], size_t(c) * y->nb[1]));
                one       = ggml_conv_transpose_1d(g.ctx, up, one, 2, 0, 1);
                one       = ggml_cont(g.ctx, ggml_view_2d(g.ctx, one, 2 * time, 1, one->nb[1], 15 * one->nb[0]));
                all       = all ? ggml_concat(g.ctx, all, one, 1) : one;
            }
            y        = ggml_scale(g.ctx, all, 2.f);
            auto* a  = ggml_reshape_2d(g.ctx, ggml_exp(g.ctx, alpha), 1, channels);
            auto* b  = ggml_reshape_2d(g.ctx, ggml_exp(g.ctx, beta), 1, channels);
            auto* o  = ggml_sqr(g.ctx, ggml_sin(g.ctx, ggml_mul(g.ctx, y, a)));
            y        = ends(ggml_add(g.ctx, y, ggml_div(g.ctx, o, b)), 5, 6);
            auto* in = ggml_reshape_3d(g.ctx, y, y->ne[0], 1, channels);
            auto* z  = ggml_conv_1d(g.ctx, ggml_reshape_3d(g.ctx, down, 12, 1, 1), in, 2, 0, 1);
            return ggml_reshape_2d(g.ctx, z, time, channels);
        });
    };
    sn("short", 100, 8);
    sn("longer than a block", 9001, 5);

    // Pictures. The first step of a network has few channels, and the NPU takes them 32 at a time. Halving needs the border as a step of its own.
    for (const int64_t in : {3, 4, 16, 32, 45})
        steps.emplace_back("picture conv, " + std::to_string(in) + " channels", [=](Graph& g) {
            auto* w = g.floats(GGML_TYPE_F16, 3, 3, in, 32, 1.f / std::sqrt(9.f * float(in)));
            auto* x = g.floats(GGML_TYPE_F32, 34, 6, in, 2);
            auto* b = g.floats(GGML_TYPE_F32, 32, 1, 1, 1, 0.3f);
            if (g.npu) return ggml_conv_2d_direct_bias(g.ctx, w, x, b, 1, 1, 1, 1, 1, 1);
            return ggml_add(g.ctx, ggml_conv_2d_direct(g.ctx, w, x, 1, 1, 1, 1, 1, 1), ggml_reshape_4d(g.ctx, b, 1, 1, 32, 1));
        });
    for (const int64_t width : {3, 40, 64, 100}) {
        steps.emplace_back("to 32 bits, width " + std::to_string(width), [=](Graph& g) { return ggml_cast(g.ctx, g.floats(GGML_TYPE_F16, width, 3, 12, 32), GGML_TYPE_F32); });
        steps.emplace_back("to 16 bits, width " + std::to_string(width), [=](Graph& g) { return ggml_cast(g.ctx, g.floats(GGML_TYPE_F32, width, 3, 12, 32), GGML_TYPE_F16); });
    }
    for (const int64_t width : {34, 33})
        steps.emplace_back("picture halved, width " + std::to_string(width), [=](Graph& g) {
            auto* w = g.floats(GGML_TYPE_F16, 3, 3, 32, 32, 0.07f);
            auto* x = g.floats(GGML_TYPE_F32, width, 10, 32, 2);
            if (!g.npu) return ggml_conv_2d_direct(g.ctx, w, x, 2, 2, 1, 1, 1, 1);
            return ggml_conv_2d_direct(g.ctx, w, ggml_pad_ext(g.ctx, x, 1, int(width % 2), 1, 0, 0, 0, 0, 0), 2, 2, 0, 0, 1, 1);
        });

    // Each channel on its own. Widths and heights around one vector, two vectors and the size of the filter.
    struct Alone { int64_t size, width, height; };
    for (const Alone s : {Alone{7, 34, 46}, Alone{7, 3, 2}, Alone{7, 32, 5}, Alone{7, 65, 20}, Alone{7, 136, 9}, Alone{7, 97, 40}, Alone{3, 64, 7}, Alone{5, 1, 1}})
        steps.emplace_back("each channel alone, " + std::to_string(s.size) + " wide on " + std::to_string(s.width) + " x " + std::to_string(s.height), [=](Graph& g) {
            auto* w = g.floats(GGML_TYPE_F32, s.size, s.size, 1, 13, 1.f / float(s.size));
            auto* x = g.floats(GGML_TYPE_F32, s.width, s.height, 13, 2);
            return ggml_conv_2d_dw_direct(g.ctx, w, x, 1, 1, int(s.size / 2), int(s.size / 2), 1, 1);
        });
    // Four channels become two rows of two dots, as the super decoder enlarges.
    for (const int64_t width : {34, 68})
        steps.emplace_back("channels to dots, width " + std::to_string(width), [=](Graph& g) {
            auto* x = g.floats(GGML_TYPE_F32, width, 10, 2, 2 * 8 * 2);
            x       = ggml_cont(g.ctx, ggml_permute(g.ctx, x, 1, 2, 0, 3));
            x       = ggml_reshape_4d(g.ctx, x, 2 * width, 10, 2, 8 * 2);
            return ggml_reshape_4d(g.ctx, ggml_cont(g.ctx, ggml_permute(g.ctx, x, 0, 2, 1, 3)), 2 * width, 20, 8, 2);
        });

    int bad = 0;
    for (auto& [name, build] : steps) {
        if (argc > 1 && name.find(argv[1]) == std::string::npos) continue;
        bool on_cpu = false, on_npu = false;
        const auto want = run(cpu, build, on_cpu);
        const auto got  = run(npu, build, on_npu);
        if (!on_cpu || !on_npu) { printf("%-28s not supported (%s)\n", name.c_str(), on_cpu ? "NPU" : "CPU"); ++bad; continue; }
        double error = 0, power = 0, worst = 0;
        size_t where = 0;
        for (size_t i = 0; i < want.size(); ++i) {
            const double d = std::fabs(double(got[i]) - want[i]);
            error += d * d; power += double(want[i]) * want[i];
            if (!(d <= worst)) { worst = d; where = i; }
        }
        const double relative = std::sqrt(error / power);
        const bool ok = relative < 3e-3;
        bad += !ok;
        printf("%-28s %s  relative error %.2e, largest %.2e at %zu (%.4f instead of %.4f), typical value %.3f\n", name.c_str(), ok ? "ok " : "BAD",
               relative, worst, where, got[where], want[where], std::sqrt(power / double(want.size())));
        fflush(stdout);
    }
    printf("%s\n", bad ? "some steps differ" : "all steps agree");
    return bad != 0;
}

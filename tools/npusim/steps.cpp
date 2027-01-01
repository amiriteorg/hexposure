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
        for (bool norm : {false, true})
            steps.emplace_back("modulate " + std::to_string(ranges) + (norm ? " norm" : ""), [=](Graph& g) {
                auto* x = g.floats(GGML_TYPE_F32, 4096, 50, 1, 1, 2.f);
                auto p  = [&] { return g.floats(GGML_TYPE_F32, 4096, 1, 1, 1, 0.5f); };
                ggml_tensor* s[6];
                for (auto& t : s) t = p();
                auto* out = ggml_modulate(g.ctx, x, s[0], s[1], ranges > 1 ? 20 : 0, ranges > 1 ? s[2] : nullptr, ranges > 1 ? s[3] : nullptr);
                if (ranges > 2) ggml_modulation_add_segment(out, 31, s[4], s[5]);
                if (norm) ggml_modulate_set_rms_norm(out, 1e-6f);
                return out;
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

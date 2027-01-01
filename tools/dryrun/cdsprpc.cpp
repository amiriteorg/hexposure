// Stand-in for Qualcomm's libcdsprpc.so, to look at the NPU side of a model without a phone.
// It answers like a Snapdragon 8 Elite Gen 5 (Hexagon v81, one matrix unit, 8 MB of fast memory),
// takes every batch of work, computes nothing and writes down what it was asked to do.
// So pictures come out empty, but which step runs where, its size and its count are real.
//   HEXDRY_LOG=file   where the summary goes (default: hexdry.txt)
//   HEXDRY_ARCH=79    pretend to be another generation
//   HEXDRY_SIM=folder let Qualcomm's simulator do the work, with the phone's own program (tools/npusim).
//                     Exact, but only for tests: a small step takes seconds
#include <dspqueue.h>
#include <remote.h>
#include <rpcmem.h>
#include <AEEStdErr.h>

#include <atomic>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <string>
#include <unordered_map>

#include <unistd.h>

#include "htp-ops.h"

#define API extern "C" __attribute__((visibility("default")))

namespace {

std::mutex g_mutex;
std::unordered_map<void*, int> g_fds;
std::unordered_map<int, uint8_t*> g_mem;
int g_next_fd = 100;

struct Count {
    uint64_t times = 0;
    double macs = 0, bytes = 0;
};
std::map<std::string, Count> g_ops;
uint64_t g_batches = 0;

const char* op_name(uint32_t op) {
    static const char* const names[] = {
        "MUL", "ADD", "SUB", "DIV", "MUL_MAT", "MUL_MAT_ID", "MUL_MAT_NX", "MUL_MAT_ID_NX", "MUL_MAT_ADD", "RMS_NORM",
        "RMS_NORM_MUL", "SILU", "GELU", "SIGMOID", "EXP", "NEG", "SOFTPLUS", "TANH", "ABS", "LOG", "RELU", "SWIGLU",
        "SWIGLU_OAI", "GEGLU", "SOFTMAX", "ADD_ID", "ROPE", "FLASH_ATTN", "SET_ROWS", "GET_ROWS", "SCALE", "CPY",
        "CPY_FENCE", "ARGSORT", "SQR", "SQRT", "SUM_ROWS", "SSM_CONV", "REPEAT", "CUMSUM", "FILL", "DIAG", "SOLVE_TRI",
        "L2_NORM", "GATED_DELTA_NET", "TRI", "PAD", "NORM", "CONCAT", "CLAMP", "LEAKY_RELU", "IM2COL", "FENCE",
        "ALLREDUCE", "ALLREDUCE_ADD", "SWIGLU_CLAMP", "MDEV_GROUP", "QKNORM_ROPE", "CONV_2D", "GROUP_NORM",
        "MUL_MAT_SEGMENTED", "RMS_NORM_MUL_SILU", "MODULATE", "GATED_RESIDUAL", "MUL_MAT_CONVROT", "MEAN", "VSA",
        "CONV_1D_DIRECT", "ANTIALIAS_SNAKE", "CONV_2D_DW", "SIN", "COS"};
    static_assert(sizeof(names) / sizeof(*names) == HTP_OP_INVALID, "keep this list like enum htp_op_code");
    return op < HTP_OP_INVALID ? names[op] : "?";
}

const char* type_name(uint32_t t) {
    switch (t) {
        case HTP_TYPE_F32: return "f32";
        case HTP_TYPE_F16: return "f16";
        case HTP_TYPE_Q4_0: case HTP_TYPE_Q4_0_TILED: return "q4_0";
        case HTP_TYPE_Q4_1: case HTP_TYPE_Q4_1_TILED: return "q4_1";
        case HTP_TYPE_Q8_0: case HTP_TYPE_Q8_0_TILED: return "q8_0";
        case HTP_TYPE_I32: return "i32";
        case HTP_TYPE_MXFP4: case HTP_TYPE_MXFP4_TILED: return "mxfp4";
        case HTP_TYPE_F8_E4M3: case HTP_TYPE_F8_E4M3_TILED: return "fp8";
        default: return "other";
    }
}

std::string describe(const htp_tensor& t) {
    char b[96];
    snprintf(b, sizeof b, "%s[%u,%u,%u,%u]", type_name(t.type), t.ne[0], t.ne[1], t.ne[2], t.ne[3]);
    return b;
}

double macs_of(const htp_op_desc& o, const htp_tensor* t) {
    auto src = [&](int i) -> const htp_tensor* { return o.src[i] == 0xffff ? nullptr : &t[o.src[i]]; };
    const htp_tensor* d = o.dst[0] == 0xffff ? nullptr : &t[o.dst[0]];
    if (!d) return 0;
    const double out = double(d->ne[0]) * d->ne[1] * d->ne[2] * d->ne[3];
    switch (o.opcode) {
        case HTP_OP_MUL_MAT: case HTP_OP_MUL_MAT_ADD: return src(0) ? out * src(0)->ne[0] : 0;
        case HTP_OP_MUL_MAT_CONVROT: return src(1) ? out * src(1)->ne[0] : 0;
        case HTP_OP_FLASH_ATTN_EXT: {
            const htp_tensor *q = src(0), *k = src(1);
            return q && k ? 2.0 * q->ne[0] * q->ne[1] * q->ne[2] * q->ne[3] * k->ne[1] : 0;
        }
        case HTP_OP_CONV_2D: {
            const htp_tensor* k = src(0);
            if (!k) return 0;
            const double area = double(k->ne[0]) * k->ne[1];
            // Pictures: [w, h, in, out] gives [w, h, out, frames]. Video: [w, h, t, in * out] gives [w, h, frames, out].
            return out * area * (k->ne[3] == d->ne[2] ? k->ne[2] : double(k->ne[2]) * k->ne[3] / d->ne[3]);
        }
        case HTP_OP_CONV_2D_DW: return src(0) ? out * src(0)->ne[0] * src(0)->ne[1] : 0;
        default: return 0;
    }
}

void move(void* p, size_t size, FILE* f, bool out) {
    if ((out ? fwrite(p, 1, size, f) : fread(p, 1, size, f)) != size) { fprintf(stderr, "npusim: short file\n"); exit(3); }
}

// Runs a batch in the simulator and puts the results where the phone would put them.
bool simulate(const char* tool, const htp_opbatch_req& req, const dspqueue_buffer& msg, htp_opbatch_rsp& rsp) {
    const char* keep = getenv("HEXDRY_KEEP");
    std::string place = std::string(keep && *keep ? keep : "/tmp") + "/npusim-XXXXXX";
    char* dir = place.data();
    if (!mkdtemp(dir)) return false;
    const std::string folder = dir;
    auto* bufs = static_cast<const htp_buf_desc*>(msg.ptr);
    std::string copy(static_cast<const char*>(msg.ptr), msg.size);
    bufs = reinterpret_cast<const htp_buf_desc*>(copy.data());
    FILE* f = fopen((folder + "/batch.in").c_str(), "wb");
    move(const_cast<htp_opbatch_req*>(&req), sizeof req, f, true);
    uint32_t size = msg.size;
    move(&size, 4, f, true);
    move(copy.data(), size, f, true);
    for (uint32_t i = 0; i < req.n_bufs; ++i) {
        uint32_t fd = bufs[i].fd; uint64_t bytes = bufs[i].size;
        move(&fd, 4, f, true); move(&bytes, 8, f, true); move(g_mem.at(int(fd)), bytes, f, true);
    }
    fclose(f);
    const int code = system((std::string(tool) + "/sim " + folder + " > " + folder + "/log 2>&1").c_str());
    f = fopen((folder + "/batch.out").c_str(), "rb");
    if (code || !f) {
        fprintf(stderr, "npusim: failed (%d), see %s/log\n", code, dir);
        if (f) fclose(f);
        return false;
    }
    move(&rsp, sizeof rsp, f, false);
    move(msg.ptr, size, f, false);
    for (uint32_t i = 0; i < req.n_bufs; ++i) move(g_mem.at(int(bufs[i].fd)), bufs[i].size, f, false);
    fclose(f);
    auto* prof = reinterpret_cast<const htp_prof_desc*>(copy.data() + sizeof(htp_buf_desc) * req.n_bufs +
                                                        sizeof(htp_tensor) * req.n_tensors + sizeof(htp_op_desc) * req.n_ops);
    prof = reinterpret_cast<const htp_prof_desc*>(static_cast<const char*>(msg.ptr) + (reinterpret_cast<const char*>(prof) - copy.data()));
    for (uint32_t i = 0; i < req.n_ops; ++i)
        fprintf(stderr, "npusim: %s %.0f cycles\n", op_name(prof[i].opcode), double(prof[i].cycles_stop - prof[i].cycles_start));
    if (!keep || !*keep) for (const char* n : {"/batch.in", "/batch.out", "/log", "/pmu.txt"}) unlink((folder + n).c_str());
    rmdir(dir);
    return true;
}

struct Queue {
    std::deque<std::pair<htp_opbatch_rsp, dspqueue_buffer>> ready;
};

void take(const htp_opbatch_req& req, const uint8_t* p) {
    auto* t = reinterpret_cast<const htp_tensor*>(p + sizeof(htp_buf_desc) * req.n_bufs);
    auto* o = reinterpret_cast<const htp_op_desc*>(t + req.n_tensors);
    ++g_batches;
    for (uint32_t i = 0; i < req.n_ops; ++i) {
        std::string key = op_name(o[i].opcode);
        double bytes = 0;
        for (int s = 0; s < HTP_OP_MAX_INPUTS; ++s) {
            if (o[i].src[s] == 0xffff) continue;
            key += (s ? " " : "  ") + describe(t[o[i].src[s]]);
            bytes += t[o[i].src[s]].size;
        }
        if (o[i].dst[0] != 0xffff) key += " -> " + describe(t[o[i].dst[0]]);
        if (o[i].opcode == HTP_OP_MUL_MAT || o[i].opcode == HTP_OP_MUL_MAT_ADD) key += " kernel " + std::to_string(o[i].kernel_params[0]);
        Count& c = g_ops[key];
        ++c.times;
        c.macs += macs_of(o[i], t);
        c.bytes += bytes;
    }
}

struct AtExit {
    ~AtExit() {
        const char* path = getenv("HEXDRY_LOG");
        FILE* f = fopen(path ? path : "hexdry.txt", "w");
        if (!f) return;
        fprintf(f, "# batches %llu\n# times\tGMAC\tMB\toperation\n", (unsigned long long)g_batches);
        for (auto& [key, c] : g_ops) fprintf(f, "%llu\t%.2f\t%.1f\t%s\n", (unsigned long long)c.times, c.macs / 1e9, c.bytes / 1e6, key.c_str());
        fclose(f);
    }
} g_at_exit;

}  // namespace

// The power level that the engine asked for last and whether it asked to wait, for native/tests/pace.cpp.
static int g_power = -1;
static std::atomic<bool> g_hold{false};
API int hexdry_power() { return g_power; }

// Counts the memory that the phone would give to the NPU. HEXDRY_LIMIT is a limit in MB, to see what happens without enough.
static size_t g_used = 0, g_peak = 0, g_told = 0;
static std::map<void*, size_t> g_sizes;

API void* rpcmem_alloc2(int, uint32_t, size_t size) {
    static const size_t limit = getenv("HEXDRY_LIMIT") ? strtoull(getenv("HEXDRY_LIMIT"), nullptr, 10) << 20 : SIZE_MAX;
    void* p = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_used + size > limit) {
            fprintf(stderr, "hexdry: no memory, %zu MB in use and %zu MB wanted\n", g_used >> 20, size >> 20);
            return nullptr;
        }
    }
    if (posix_memalign(&p, 4096, (size + 4095) & ~size_t(4095))) return nullptr;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_sizes[p] = size;
    g_used += size;
    g_peak = std::max(g_peak, g_used);
    if (g_peak > g_told + (64 << 20)) fprintf(stderr, "hexdry: NPU memory %zu MB\n", (g_told = g_peak) >> 20);
    g_fds[p] = g_next_fd;
    g_mem[g_next_fd++] = static_cast<uint8_t*>(p);
    return p;
}
API void* rpcmem_alloc(int heap, uint32_t flags, int size) { return rpcmem_alloc2(heap, flags, size_t(size)); }
API void rpcmem_free(void* p) {
    std::lock_guard<std::mutex> lock(g_mutex);
    auto it = g_fds.find(p);
    if (it != g_fds.end()) { g_mem.erase(it->second); g_fds.erase(it); }
    if (auto s = g_sizes.find(p); s != g_sizes.end()) { g_used -= s->second; g_sizes.erase(s); }
    free(p);
}
API int rpcmem_to_fd(void* p) {
    std::lock_guard<std::mutex> lock(g_mutex);
    auto it = g_fds.find(p);
    return it == g_fds.end() ? -1 : it->second;
}
API int fastrpc_mmap(int, int, void*, int, size_t, enum fastrpc_map_flags) { return 0; }
API int fastrpc_munmap(int, int, void*, size_t) { return 0; }

API AEEResult dspqueue_create(int, uint32_t, uint32_t, uint32_t, dspqueue_callback_t, dspqueue_callback_t, void*, dspqueue_t* q) {
    *q = reinterpret_cast<dspqueue_t>(new Queue);
    return AEE_SUCCESS;
}
API AEEResult dspqueue_close(dspqueue_t q) { delete reinterpret_cast<Queue*>(q); return AEE_SUCCESS; }
API AEEResult dspqueue_export(dspqueue_t, uint64_t* id) { *id = 1; return AEE_SUCCESS; }
API AEEResult dspqueue_write(dspqueue_t q, uint32_t, uint32_t n, struct dspqueue_buffer* b, uint32_t len, const uint8_t* msg, uint32_t) {
    if (n != 1 || len != sizeof(htp_opbatch_req)) return AEE_EBADPARM;
    htp_opbatch_req req;
    memcpy(&req, msg, sizeof req);
    std::lock_guard<std::mutex> lock(g_mutex);
    take(req, static_cast<const uint8_t*>(b->ptr));
    htp_opbatch_rsp rsp{};
    rsp.seq = req.seq; rsp.status = HTP_STATUS_OK;
    if (const char* tool = getenv("HEXDRY_SIM"); tool && !simulate(tool, req, *b, rsp)) return AEE_EFAILED;
    rsp.n_bufs = req.n_bufs; rsp.n_tensors = req.n_tensors; rsp.n_ops = req.n_ops;
    reinterpret_cast<Queue*>(q)->ready.push_back({rsp, *b});
    return AEE_SUCCESS;
}
API AEEResult dspqueue_read(dspqueue_t q, uint32_t* flags, uint32_t, uint32_t* n, struct dspqueue_buffer* b, uint32_t, uint32_t* len, uint8_t* msg, uint32_t) {
    if (g_hold) { usleep(1000); return AEE_EEXPIRED; }
    std::lock_guard<std::mutex> lock(g_mutex);
    auto& ready = reinterpret_cast<Queue*>(q)->ready;
    if (ready.empty()) return AEE_EEXPIRED;
    memcpy(msg, &ready.front().first, sizeof(htp_opbatch_rsp));
    *b = ready.front().second; *n = 1; *len = sizeof(htp_opbatch_rsp); *flags = 0;
    ready.pop_front();
    return AEE_SUCCESS;
}
API AEEResult dspqueue_read_noblock(dspqueue_t q, uint32_t* f, uint32_t m, uint32_t* n, struct dspqueue_buffer* b, uint32_t ml, uint32_t* l, uint8_t* msg) {
    return dspqueue_read(q, f, m, n, b, ml, l, msg, 0);
}

API int remote_handle64_open(const char*, remote_handle64* h) { *h = 7; return 0; }
API int remote_handle64_close(remote_handle64) { return 0; }
API int remote_handle64_control(remote_handle64, uint32_t, void*, uint32_t) { return 0; }
API int remote_handle64_invoke(remote_handle64, uint32_t scalars, remote_arg* args) {
    if (REMOTE_SCALARS_METHOD(scalars) == 8) {  // hwinfo: threads, HVX units, HMX units, VTCM bytes
        auto* out = static_cast<uint8_t*>(args[0].buf.pv);
        const uint32_t threads = 8, hvx = 8, hmx = 1;
        const uint64_t vtcm = 8ull * 1024 * 1024;
        memcpy(out, &threads, 4); memcpy(out + 4, &hvx, 4); memcpy(out + 8, &hmx, 4); memcpy(out + 16, &vtcm, 8);
    }
    // start(session, queue, HVX, HMX, memory, power) and power(level)
    if (REMOTE_SCALARS_METHOD(scalars) == 2) memcpy(&g_power, static_cast<uint8_t*>(args[0].buf.pv) + 32, 4);
    if (REMOTE_SCALARS_METHOD(scalars) == 9) {
        uint32_t in[2];
        memcpy(in, args[0].buf.pv, sizeof in);
        g_power = int(in[0]), g_hold = in[1] != 0;
    }
    return 0;
}
API int remote_handle_control(uint32_t req, void* data, uint32_t) {
    if (req == DSPRPC_GET_DSP_INFO) {
        auto* c = static_cast<remote_dsp_capability*>(data);
        const char* arch = getenv("HEXDRY_ARCH");
        const int v = arch ? atoi(arch) : 81;
        if (c->attribute_ID == ARCH_VER) c->capability = uint32_t((v / 10) << 4 | v % 10);
    }
    return 0;
}
API int remote_session_control(uint32_t req, void* data, uint32_t) {
    if (req == FASTRPC_GET_URI) {
        auto* u = static_cast<remote_rpc_get_uri*>(data);
        snprintf(u->uri, u->uri_len, "%s", u->module_uri);
    } else if (req == FASTRPC_GET_EFFECTIVE_DOMAIN_ID) {
        static_cast<remote_rpc_effective_domain_id*>(data)->effective_domain_id = 3;
    }
    return 0;
}

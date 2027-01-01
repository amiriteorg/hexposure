// Does the engine ask for the right clocks, rest when it should and wait when it is told to? Uses the stand-in driver.
//   LD_LIBRARY_PATH=build/dryrun/bin build/dryrun/bin/pace
#include <dlfcn.h>

#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>

#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-hexagon.h"
#include "ggml.h"

static int failed = 0;
static void expect(const char* what, int got, int want) {
    printf("%s %s: %d%s\n", got == want ? "ok  " : "FAIL", what, got, got == want ? "" : (" instead of " + std::to_string(want)).c_str());
    failed += got != want;
}

int main() {
    setenv("GGML_HEXAGON_POWER", "0", 1);
    setenv("GGML_HEXAGON_PROFILE", "4", 1);
    auto* reg     = ggml_backend_hexagon_reg();
    auto* dev     = ggml_backend_reg_dev_get(reg, 0);
    auto* backend = ggml_backend_dev_init(dev, nullptr);
    if (!backend) return 1;
    auto* power = reinterpret_cast<int (*)()>(dlsym(dlopen("libcdsprpc.so", RTLD_NOW | RTLD_NOLOAD), "hexdry_power"));
    if (!power) return 1;
    for (const char* name : {"ggml_backend_hexagon_set_power", "ggml_backend_hexagon_set_pause", "ggml_backend_hexagon_rest", "ggml_backend_hexagon_times"})
        expect(name, ggml_backend_reg_get_proc_address(reg, name) != nullptr, 1);

    auto* ctx = ggml_init({16 << 20, nullptr, true});
    auto* a   = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, 1024, 64);
    auto* x   = a;
    for (int i = 0; i < 200; i++) x = ggml_mul_mat(ctx, ggml_new_tensor_2d(ctx, GGML_TYPE_F16, 1024, 1024), x);
    auto* graph = ggml_new_graph(ctx);
    ggml_build_forward_expand(graph, x);
    auto* buffer = ggml_backend_alloc_ctx_tensors(ctx, backend);
    if (!buffer) return 1;

    expect("rests before the first work", power(), 0);
    ggml_backend_hexagon_set_power(3);
    expect("does not wake up before there is work", power(), 0);
    expect("the work itself fails", ggml_backend_graph_compute(backend, graph) != GGML_STATUS_SUCCESS, 0);
    expect("works at the level that was asked for", power(), 3);
    ggml_backend_hexagon_set_power(1);
    expect("gets slower at once", power(), 1);
    ggml_backend_hexagon_rest();
    expect("rests when it is told to", power(), 0);

    std::atomic<bool> done{false};
    ggml_backend_hexagon_set_power(2);
    ggml_backend_hexagon_set_pause(true);
    std::thread work([&] { ggml_backend_graph_compute(backend, graph); done = true; });
    std::this_thread::sleep_for(std::chrono::milliseconds(700));
    expect("has ended although it should wait", done, 0);
    expect("rests while it waits", power(), 0);
    ggml_backend_hexagon_set_power(3);
    expect("still rests when only the level changes", power(), 0);
    ggml_backend_hexagon_set_pause(false);
    work.join();
    expect("goes on afterwards", done, 1);
    expect("at the new level", power(), 3);
    // In the middle of the work, where a batch of the real processor may take a minute
    for (int i = 0; i < 3; i++) {
        done = false;
        std::thread more([&] { for (int k = 0; k < 20; k++) ggml_backend_graph_compute(backend, graph); done = true; });
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
        ggml_backend_hexagon_set_pause(true);
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
        ggml_backend_hexagon_set_pause(false);
        more.join();
    }
    expect("survives pauses in the middle", done, 1);
    ggml_backend_hexagon_set_power(0);
    ggml_backend_graph_compute(backend, graph);
    expect("never works at rest", power(), 1);

    char text[2000], cut[8];
    ggml_backend_hexagon_times(nullptr, 0, true);
    expect("has no times after a reset", (int) ggml_backend_hexagon_times(text, sizeof(text), false), 0);
    ggml_backend_graph_compute(backend, graph);
    const size_t whole = ggml_backend_hexagon_times(text, sizeof(text), false);
    expect("counts every step of one kind", strstr(text, "200 x  MUL_MAT  1024:1024 x 1024:64 -> 1024:64") != nullptr, 1);
    expect("never writes more than it may", ggml_backend_hexagon_times(cut, sizeof(cut), true) == whole && strlen(cut) == 7, 1);
    printf("%s", text);

    ggml_backend_buffer_free(buffer);
    ggml_backend_free(backend);
    ggml_free(ctx);
    printf(failed ? "%d failed\n" : "all good\n", failed);
    return failed != 0;
}

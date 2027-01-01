// Checks the engine's way of putting a large picture together from pieces, without a model:
//   tools/test-native.sh
// Every piece is given another brightness. Where pieces overlap enough they blend, so neighbouring dots stay close.
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>

#include "runtime/tiling.cpp"

void log_printf(sd_log_level_t, const char*, int, const char*, ...) {}
void pretty_progress(int, int, float, sd_progress_kind_t) {}
extern "C" int64_t ggml_time_ms(void) { return 0; }
extern "C" void ggml_abort(const char* file, int line, const char*, ...) { printf("%s:%d\n", file, line); abort(); }

int main() {
    int failed = 0;
    struct Case { int w, h, tw, th; float overlap; };
    // The first is a Wan 2.2 video of 544 x 736 in halves, where a line showed on a real phone.
    for (Case c : {Case{34, 46, 17, 23, .5f}, {80, 44, 40, 22, .5f}, {26, 15, 13, 8, .5f}, {104, 60, 65, 38, .5f}, {128, 128, 32, 32, .5f},
                   {64, 64, 64, 64, .5f}, {100, 60, 33, 31, .25f}}) {
        const int scale = 4;
        sd::Tensor<float> input = sd::Tensor<float>::zeros({c.w, c.h, 1, 1});
        int piece = 0;
        auto out = process_tiles_2d(input, c.w * scale, c.h * scale, scale, std::min(c.tw, c.w), std::min(c.th, c.h), c.overlap, false, false,
                                    [&](const sd::Tensor<float>& in) {
                                        auto tile = sd::Tensor<float>::zeros({in.shape()[0] * scale, in.shape()[1] * scale, 1, 1});
                                        for (auto& v : tile.values()) v = piece % 2 ? 1.f : 0.f;
                                        ++piece;
                                        return tile;
                                    }, true);
        float jump = 0;
        const int w = c.w * scale, h = c.h * scale;
        for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
            const float v = out.data()[y * w + x];
            if (x + 1 < w) jump = std::max(jump, std::fabs(out.data()[y * w + x + 1] - v));
            if (y + 1 < h) jump = std::max(jump, std::fabs(out.data()[(y + 1) * w + x] - v));
        }
        const bool ok = jump < .25f;
        failed += !ok;
        printf("%-4s %3d x %3d in pieces of %2d x %2d: %2d pieces, largest jump %.3f\n", ok ? "ok" : "LINE", c.w, c.h, c.tw, c.th, piece, jump);
    }
    return failed != 0;
}

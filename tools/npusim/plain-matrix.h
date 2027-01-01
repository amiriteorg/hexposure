// Qualcomm's simulator boots its system without the matrix unit, so its first matrix instruction stops the program.
// For the simulator only, the one function that uses it is replaced by plain C. Everything around it (reading and
// rotating the input, the scales, corrections, activation functions and output) is the phone's own program.
//
// What the unit does here: accumulate 64 rows x 64 columns of unsigned input times signed weight over k, then store
// each byte of the 32-bit sum as a slice of its own. In its usual layout a 128-byte vector holds four rows of 32
// columns, interleaved per column. The 8-bit step asks for its result row by row instead (":cm").
#pragma once
#include <stdlib.h>

// bytes: 1 for 8-bit weights, 0 for two 4-bit weights per byte
static void plain_matrix(const uint8_t * a, const uint8_t * b, uint8_t * out, uint32_t mt, uint32_t rows, uint32_t nt, uint32_t k,
                         size_t a_stride, size_t b_stride, size_t out_row_stride, size_t out_stride, uint32_t slices, int bytes) {
    for (uint32_t i = 0; i < mt; ++i) for (uint32_t j = 0; j < nt; ++j) {
        const uint8_t * act = a + i * a_stride;
        uint8_t * to = out + i * out_row_stride + j * out_stride;
        for (uint32_t col = 0; col < 64; ++col) {
            int8_t w[32];
            int32_t sum[64] = { 0 };
            const uint32_t n = rows - i * 64 < 64 ? rows - i * 64 : 64, lane = col % 32, half = col / 32;
            for (uint32_t t = 0; t < k / 32; ++t) {
                for (uint32_t q = 0; q < 32; ++q) {
                    if (bytes) {
                        w[q] = (int8_t) b[j * b_stride + t * 2048 + half * 1024 + q / 4 * 128 + lane * 4 + q % 4];
                    } else {
                        const uint8_t v = b[j * b_stride + t * 1024 + q / 4 * 128 + lane * 4 + q % 4];
                        w[q] = (int8_t) (half ? v : v << 4) >> 4;
                    }
                }
                for (uint32_t row = 0; row < n; ++row) {
                    const uint8_t * x = act + t * 2048 + row / 4 * 128 + row % 4;
                    int32_t s = 0;
                    for (uint32_t q = 0; q < 32; ++q) s += x[q * 4] * w[q];
                    sum[row] += s;
                }
            }
            for (uint32_t row = 0; row < 64; ++row) for (uint32_t s = 0; s < slices; ++s) {
                const uint32_t shift = bytes ? 8 * s : (s == 3 ? 20 : 8 * s);
                to[s * 4096 + half * 2048 + (bytes ? row * 32 + lane : row / 4 * 128 + lane * 4 + row % 4)] = (uint8_t) (sum[row] >> shift);
            }
        }
    }
}
#define hmx_queue_make_desc(f, d) (hmx_queue_make_desc)(plain_panel, d)
static void plain_panel(void * arg);

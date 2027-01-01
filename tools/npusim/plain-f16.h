// The sound steps multiply on the matrix unit, and Qualcomm's simulator doesn't switch that on for us. This does the same sums in plain C, so
// that everything around them runs as on the phone: filters and windows being packed, results being stored.
#pragma once
#include "hmx-utils.h"

// Tiles hold 32 x 32 numbers of 16 bits, two rows woven together: number (row, column) is at row / 2 * 64 + column * 2 + row % 2.
static void plain_f16_mm_worker(void * data) {
    const struct hmx_f16_mm * job = data;
    for (unsigned i = 0; i < job->n; i++)
        for (unsigned j = 0; j < job->m; j++) {
            const __fp16 * w = job->w + i * job->k * HMX_FP16_TILE_N_ELMS;
            const __fp16 * a = job->a + j * job->k * HMX_FP16_TILE_N_ELMS;
            __fp16 * c = job->c + (i * job->m + j) * HMX_FP16_TILE_N_ELMS;
            for (int row = 0; row < 32; row++) {
                float sum[32] = {0};
                for (unsigned k = 0; k < job->k * 32; k++) {
                    const float l = w[k / 32 * HMX_FP16_TILE_N_ELMS + row / 2 * 64 + k % 32 * 2 + row % 2];
                    const __fp16 * r = a + k / 32 * HMX_FP16_TILE_N_ELMS + k % 32 / 2 * 64 + k % 2;
                    for (int column = 0; column < 32; column++) sum[column] += l * r[column * 2];
                }
                for (int column = 0; column < 32; column++) c[row / 2 * 64 + column * 2 + row % 2] = sum[column];
            }
        }
}
#define hmx_f16_mm_worker plain_f16_mm_worker

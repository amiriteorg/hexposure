#include "htp-ctx.h"
#include "plain-matrix.h"
#include "hmx-w8a8-gemm.c"
static void plain_panel(void * arg) {
    const struct w8a8_panel * p = arg;
    plain_matrix(p->a, p->b, p->digits, p->mt, p->rows, p->nt, p->k, 64 * p->k, 64 * p->k, p->output_nt * 4 * SLICE_BYTES, 4 * SLICE_BYTES, 4, 1);
}

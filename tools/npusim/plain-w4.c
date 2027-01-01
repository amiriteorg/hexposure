#include "htp-ctx.h"
#include "plain-matrix.h"
#include "hmx-w4a8-gemm.c"
static void plain_panel(void * arg) {
    const struct w4a8_panel * p = arg;
    plain_matrix(p->a, p->b, p->digits, p->mt, p->rows, p->nt, p->k, 64 * p->k, 32 * p->k, p->nt * p->nslices * SLICE_BYTES, p->nslices * SLICE_BYTES, p->nslices, 0);
}

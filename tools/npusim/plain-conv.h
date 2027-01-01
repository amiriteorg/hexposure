// The picture convolution multiplies on the matrix unit too, see plain-f16.h. build.sh puts this behind a copy of conv2d-ops.c, and sends the
// jobs here. Packing, windows, borders and storing stay the phone's own code.
static void plain_conv2d_tile(__fp16 * out, const float * sum) {
    for (int row = 0; row < 32; row++)
        for (int column = 0; column < 32; column++) out[row / 2 * 64 + column * 2 + row % 2] = sum[row * 32 + column];
}
static void plain_conv2d_add(float * sum, const __fp16 * a, const __fp16 * b, uint32_t tiles) {
    for (uint32_t k = 0; k < tiles * 32; k++) {
        const __fp16 * right = b + k / 32 * HTP_MM_HMX_TILE_N_ELMS + k % 32 / 2 * 64 + k % 2;
        for (int row = 0; row < 32; row++) {
            const float left = a[k / 32 * HTP_MM_HMX_TILE_N_ELMS + row / 2 * 64 + k % 32 * 2 + row % 2];
            for (int column = 0; column < 32; column++) sum[row * 32 + column] += left * right[column * 2];
        }
    }
}
static void plain_conv2d_worker(void * data) {
    const struct conv2d_hmx_job * job = data;
    static float sum[32 * 32];
    if (job->kh != 3 && job->taps <= 1) {
        for (uint32_t r = 0; r < job->mt; r++)
            for (uint32_t c = 0; c < job->nt; c++) {
                memset(sum, 0, sizeof(sum));
                plain_conv2d_add(sum, job->a + (size_t) r * job->kt * HTP_MM_HMX_TILE_N_ELMS, job->b + (size_t) c * job->kt * HTP_MM_HMX_TILE_N_ELMS, job->kt);
                plain_conv2d_tile(job->c + ((size_t) r * job->nt + c) * HTP_MM_HMX_TILE_N_ELMS, sum);
            }
        return;
    }
    const uint32_t k = job->kh * job->ic_blocks;
    const size_t pitch = (size_t) k * HTP_MM_HMX_TILE_N_ELMS;
    const size_t input_plane = ((job->tile_h - 1) * job->stride + job->kh) * job->x_tiles * pitch;
    for (uint32_t r = 0; r < job->mt; r++)
        for (uint32_t oy = 0; oy < job->tile_h; oy++)
            for (uint32_t tx = 0; tx < job->x_tiles; tx++) {
                memset(sum, 0, sizeof(sum));
                for (uint32_t t = 0; t < job->taps; t++)
                    for (uint32_t y = 0; y < job->kh; y++)
                        plain_conv2d_add(sum, job->a + t * job->mt * job->kh * pitch + (r * job->kh + y) * pitch,
                                         job->b + t * input_plane + ((oy * job->stride + y) * job->x_tiles + tx) * pitch, k);
                plain_conv2d_tile(job->c + ((size_t) r * job->nt + oy * job->x_tiles + tx) * HTP_MM_HMX_TILE_N_ELMS, sum);
            }
}

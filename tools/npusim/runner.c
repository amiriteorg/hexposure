// Runs one batch of NPU work in Qualcomm's simulator, with the same program that runs on the phone.
// The stand-in driver (tools/dryrun) writes batch.in, this program fills batch.out.
//   batch.in   request | size of the message | message | for each buffer: fd, size, bytes
//   batch.out  response | message | for each buffer: bytes
#include <AEEStdErr.h>
#include <HAP_compute_res.h>
#include <HAP_mem.h>
#include <HAP_perf.h>
#include <dspqueue.h>
#include <qurt.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "htp-ops.h"
#include "htp_iface.h"

#define MAX_BUFFERS 64

static struct htp_opbatch_req request;
static struct htp_opbatch_rsp response;
static struct dspqueue_buffer message;
static volatile int state; // 0 not taken, 1 taken, 2 answered
static struct { uint32_t fd; uint64_t size; void * data; } buffers[MAX_BUFFERS];

AEEResult dspqueue_import(uint64_t id, dspqueue_callback_t packet, dspqueue_callback_t error, void * context, dspqueue_t * queue) {
    *queue = (dspqueue_t) &request;
    return AEE_SUCCESS;
}
AEEResult dspqueue_close(dspqueue_t queue) { return AEE_SUCCESS; }
AEEResult dspqueue_peek(dspqueue_t queue, uint32_t * flags, uint32_t * n, uint32_t * size, uint32_t timeout) {
    if (state) { qurt_sleep(1000); return AEE_EEXPIRED; }
    *flags = 0; *n = 1; *size = sizeof(request);
    return AEE_SUCCESS;
}
AEEResult dspqueue_peek_noblock(dspqueue_t queue, uint32_t * flags, uint32_t * n, uint32_t * size) {
    return state ? AEE_EWOULDBLOCK : dspqueue_peek(queue, flags, n, size, 0);
}
AEEResult dspqueue_read(dspqueue_t queue, uint32_t * flags, uint32_t max_buffers, uint32_t * n, struct dspqueue_buffer * b,
                        uint32_t max_size, uint32_t * size, uint8_t * msg, uint32_t timeout) {
    if (state) { qurt_sleep(1000); return AEE_EEXPIRED; }
    state = 1;
    *flags = 0; *n = 1; *b = message; *size = sizeof(request);
    memcpy(msg, &request, sizeof(request));
    return AEE_SUCCESS;
}
AEEResult dspqueue_read_noblock(dspqueue_t queue, uint32_t * flags, uint32_t max_buffers, uint32_t * n, struct dspqueue_buffer * b,
                                uint32_t max_size, uint32_t * size, uint8_t * msg) {
    return state ? AEE_EWOULDBLOCK : dspqueue_read(queue, flags, max_buffers, n, b, max_size, size, msg, 0);
}
AEEResult dspqueue_write(dspqueue_t queue, uint32_t flags, uint32_t n, struct dspqueue_buffer * b, uint32_t size, const uint8_t * msg, uint32_t timeout) {
    memcpy(&response, msg, sizeof(response));
    state = 2;
    return AEE_SUCCESS;
}

static void * find(uint32_t fd) {
    for (int i = 0; i < MAX_BUFFERS; ++i) if (buffers[i].data && buffers[i].fd == fd) return buffers[i].data;
    return (void *) -1;
}
void * HAP_mmap(void * addr, int len, int prot, int flags, int fd, long offset) { return find(fd); }
void * HAP_mmap2(void * addr, size_t len, int prot, int flags, int fd, long offset) { return find(fd); }
int HAP_munmap(void * addr, int len) { return 0; }
int HAP_munmap2(void * addr, size_t len) { return 0; }

// Qualcomm's helper for the simulator wants these two from its own library.
unsigned int atomic_Add(unsigned int * target, unsigned int add) { return __atomic_fetch_add(target, add, __ATOMIC_SEQ_CST); }
uintptr_t atomic_CompareAndExchangeUP(uintptr_t * target, uintptr_t value, uintptr_t expected) {
    __atomic_compare_exchange_n(target, &expected, value, 0, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST);
    return expected;
}

static unsigned vtcm_kb = 8192, vtcm_base = 0xd9000000; // where the simulated system keeps 8 MB

// Size of the fast memory in KB, as on the phone. Without this the helper takes 256 KB.
int qurt_system_config_get(int index, unsigned int * value) {
    if (index != 0x3c && !(index == 0x38 && vtcm_base)) return -1;
    *value = index == 0x3c ? vtcm_kb : vtcm_base >> 16;
    return 0;
}

static void transfer(void * p, size_t size, FILE * f, int out) {
    const size_t done = out ? fwrite(p, 1, size, f) : fread(p, 1, size, f);
    if (done != size) { printf("npusim: file ended early\n"); exit(3); }
}

#define STAGE(...) do { printf("npusim: " __VA_ARGS__); printf("\n"); fflush(stdout); } while (0)

int main(int argc, char ** argv) {
    STAGE("started");
    FILE * v = fopen("vtcm", "r");
    if (v) { fscanf(v, "%u %x", &vtcm_kb, &vtcm_base); fclose(v); }
    FILE * f = fopen("batch.in", "rb");
    if (!f) { printf("npusim: no batch.in\n"); return 2; }
    uint32_t size = 0;
    transfer(&request, sizeof(request), f, 0);
    transfer(&size, 4, f, 0);
    message.size = size;
    message.ptr  = memalign(4096, (size + 4095) & ~4095u);
    transfer(message.ptr, size, f, 0);
    for (uint32_t i = 0; i < request.n_bufs; ++i) {
        transfer(&buffers[i].fd, 4, f, 0);
        transfer(&buffers[i].size, 8, f, 0);
        buffers[i].data = memalign(4096, ((size_t) buffers[i].size + 4095) & ~4095u);
        if (!buffers[i].data) { printf("npusim: no memory for %u bytes\n", (unsigned) buffers[i].size); return 4; }
        transfer(buffers[i].data, buffers[i].size, f, 0);
    }
    fclose(f);
    STAGE("read %u buffers, %u steps", (unsigned) request.n_bufs, (unsigned) request.n_ops);

    remote_handle64 handle = 0;
    int err = htp_iface_open("file:///npusim?htp_iface_skel_handle_invoke&_modver=1.0", &handle);
    if (!err) {
        htp_iface_pmu_conf pmu;
        memset(&pmu, 0, sizeof(pmu));
        STAGE("open");
        err = htp_iface_start(handle, 1, 1, 0, 1, 1ull << 31, 0);
        if (!err) err = htp_iface_profiler(handle, 1, &pmu);
    }
    if (err) { printf("npusim: start failed 0x%x\n", err); return 5; }
    unsigned total = 0, page = 0, pages = 0, avail = 0;
    compute_res_vtcm_page_t t_pages, a_pages;
    HAP_compute_res_query_VTCM(0, &total, &t_pages, &avail, &a_pages);
    STAGE("running, fast memory %u KB, free %u KB", total / 1024, avail / 1024);
    // Pauses now and then, because the phone does that too when it gets hot. The numbers must not change.
    unsigned answers = 0;
    for (int i = 0; i < 4 && state != 2; ++i) {
        answers |= htp_iface_power(handle, 0, 1);
        qurt_sleep(500);
        answers |= htp_iface_power(handle, 1 + i, 0);
        qurt_sleep(300);
    }
    STAGE("power levels answered 0x%x", answers);
    while (state != 2) qurt_sleep(1000);

    f = fopen("batch.out", "wb");
    transfer(&response, sizeof(response), f, 1);
    transfer(message.ptr, size, f, 1);
    for (uint32_t i = 0; i < request.n_bufs; ++i) transfer(buffers[i].data, buffers[i].size, f, 1);
    fclose(f);
    printf("npusim: status %u, %u steps\n", (unsigned) response.status, (unsigned) response.n_ops);
    exit(0);
}

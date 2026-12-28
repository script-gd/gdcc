#include <minicoro.h>
#include <stdint.h>

static void suspended(mco_coro *co) { (void)co; }

uint64_t probe_budget(void) {
    mco_desc desc = mco_desc_init(suspended, 0);
    mco_coro *co;
    if (mco_create(&co, &desc) != MCO_SUCCESS) return 0;
    uintptr_t top = (uintptr_t)co->stack_base + co->stack_size;
    // Keep the allocation live for the host to inspect both guard boundaries.
    return ((uint64_t)top << 32) | co->stack_size;
}

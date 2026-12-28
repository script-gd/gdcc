/* Include the implementation so the probe can inspect private bounds and guards and
   reduce logical bounds. The guard scenarios overwrite one byte inside each allocation's
   guard area without changing pointers or limits. */
#include <gdcc_coroutine.h>
#include <minicoro.c>

extern void probe_failure(int line);
extern int probe_asyncify_state(void);
extern void probe_error(const char *message);

#define CHECK(condition) do { if (!(condition)) probe_failure(__LINE__); } while (0)

typedef struct job {
    gdcc_coro_state_header state;
    int seed;
    int rounds;
    int resumed;
    int cleaned;
    volatile int *slot;
} job;

static void report_error(const char *message, const char *function, const char *file, int32_t line,
                         GDExtensionBool notify) {
    probe_error(message);
}

static MCO_NO_INLINE void clobber(int value) {
    volatile int scratch[256];
    for (int i = 0; i < 256; ++i) scratch[i] = value + i;
}

static void body(mco_coro *co) {
    job *j = mco_get_user_data(co);
    volatile int local[32];
    local[0] = j->seed;
    local[31] = -j->seed;
    j->slot = &local[0];
    CHECK((size_t)j->slot >= (size_t)co->stack_base);
    CHECK((size_t)&local[31] + sizeof(int) <= (size_t)co->stack_base + co->stack_size);
    for (int i = 0; i < j->rounds; ++i) {
        CHECK(local[0] == j->seed + i);
        CHECK(mco_running() == co);
        CHECK(mco_yield(co) == MCO_SUCCESS);
        if (j->state.cancel) break;
        /* Overwrites suspended locals if a rewind incorrectly starts at the stack top. */
        clobber(i);
        CHECK(local[0] == j->seed + i + 1);
        CHECK(local[31] == -j->seed);
        ++j->resumed;
    }
    CHECK(local[31] == -j->seed);
    ++j->cleaned;
}

/* Keep all 200 frames live across the yield, including under ThinLTO. */
static MCO_NO_INLINE __attribute__((disable_tail_calls)) int deep_yield(mco_coro *co, int depth) {
    if (depth > 0) return depth + deep_yield(co, depth - 1);
    CHECK(mco_yield(co) == MCO_SUCCESS);
    return 0;
}

static void deep_body(mco_coro *co) {
    CHECK(deep_yield(co, 200) == 20100);
    job *j = mco_get_user_data(co);
    ++j->cleaned;
}

static void stack_guard_body(mco_coro *co) {
    volatile unsigned char *byte = (volatile unsigned char *)co->stack_base - 1;
    *byte = 0x5a;
    job *j = mco_get_user_data(co);
    ++j->cleaned;
}

static void buffer_guard_body(mco_coro *co) {
    _mco_context *context = (_mco_context *)co->context;
    volatile unsigned char *byte = (volatile unsigned char *)context->stack_region.limit;
    *byte = 0x5a;
    job *j = mco_get_user_data(co);
    ++j->cleaned;
}

static void create(job *j, void (*fn)(mco_coro *)) {
    mco_desc desc = mco_desc_init(fn, GDCC_CORO_STACK_SIZE);
    desc.user_data = j;
    CHECK(mco_create(&j->state.co, &desc) == MCO_SUCCESS);
    mco_coro *co = j->state.co;
    _mco_context *context = co->context;
    size_t base = (size_t)co->stack_base;
    size_t top = base + co->stack_size;
    size_t limit = (size_t)context->stack_region.limit;
    CHECK(base % 16 == 0 && top % 16 == 0 && limit % 16 == 0);
    CHECK(base >= (size_t)co->storage + co->storage_size + 16);
    CHECK(co->stack_size == GDCC_WEB_CORO_STACK_BYTES);
    CHECK(top == context->saved_c_sp && top == (size_t)context->stack_region.start);
    CHECK(limit == top + GDCC_WEB_CORO_ASYNCIFY_BYTES);
    CHECK(limit + 16 <= (size_t)co + co->coro_size);
}

static MCO_NO_INLINE void resume(job *j, mco_state expected) {
    mco_coro *caller = mco_running();
    size_t sp = emscripten_stack_get_current();
    CHECK(mco_resume(j->state.co) == MCO_SUCCESS);
    CHECK(emscripten_stack_get_current() == sp);
    CHECK(probe_asyncify_state() == 0);
    CHECK(mco_running() == caller);
    CHECK(mco_status(j->state.co) == expected);
    if (caller) CHECK(mco_status(caller) == MCO_RUNNING);
}

static void finish(job *j) {
    CHECK(j->cleaned == 1);
    CHECK(mco_status(j->state.co) == MCO_DEAD);
    CHECK(mco_destroy(j->state.co) == MCO_SUCCESS);
}

static void interleave(void) {
    job a = {.seed = 10, .rounds = 32}, b = {.seed = 110, .rounds = 32};
    create(&a, body);
    create(&b, body);
    mco_coro *first = a.state.co, *second = b.state.co;
    CHECK((size_t)first + first->coro_size <= (size_t)second ||
          (size_t)second + second->coro_size <= (size_t)first);
    for (int i = 0; i < a.rounds; ++i) {
        resume(&a, MCO_SUSPENDED);
        resume(&b, MCO_SUSPENDED);
        CHECK(a.resumed == i && b.resumed == i);
        CHECK(*a.slot == 10 + i && *b.slot == 110 + i);
        ++*a.slot;
        ++*b.slot;
    }
    resume(&a, MCO_DEAD);
    resume(&b, MCO_DEAD);
    CHECK(a.resumed == 32 && b.resumed == 32);
    finish(&a);
    finish(&b);
}

/* Match a re-entrant engine callback rather than a direct edge on the suspension path. */
static void (*volatile callback)(job *, mco_state) = resume;

static void outer_body(mco_coro *co) {
    job *outer = mco_get_user_data(co);
    job inner = {.seed = 42, .rounds = 1};
    create(&inner, body);
    callback(&inner, MCO_SUSPENDED);
    CHECK(*inner.slot == 42);
    ++outer->resumed;
    CHECK(mco_yield(co) == MCO_SUCCESS);
    ++*inner.slot;
    callback(&inner, MCO_DEAD);
    CHECK(inner.resumed == 1);
    finish(&inner);
    ++outer->cleaned;
}

static void nested(void) {
    job outer = {0};
    create(&outer, outer_body);
    resume(&outer, MCO_SUSPENDED);
    CHECK(outer.resumed == 1 && outer.cleaned == 0);
    resume(&outer, MCO_DEAD);
    finish(&outer);
}

static void cancel(void) {
    job j = {.seed = 88, .rounds = 2};
    create(&j, body);
    resume(&j, MCO_SUSPENDED);
    size_t sp = emscripten_stack_get_current();
    gdcc_coro_cancel(&j.state);
    CHECK(emscripten_stack_get_current() == sp && probe_asyncify_state() == 0);
    CHECK(j.state.cancel && !j.state.done && j.resumed == 0 && j.cleaned == 1);
    gdcc_coro_cancel(&j.state);
    finish(&j);
}

size_t probe_size(void) {
    return mco_desc_init(body, GDCC_CORO_STACK_SIZE).coro_size;
}

void probe_run(int scenario) {
    gdcc_interface_print_error = report_error;
    if (scenario == 1) {
        mco_desc desc = mco_desc_init(body, GDCC_CORO_STACK_SIZE);
        mco_coro *co = (mco_coro *)1;
        CHECK(mco_create(&co, &desc) == MCO_OUT_OF_MEMORY && co == NULL);
        return;
    }
    if (scenario == 2 || scenario == 3) {
        job j = {.seed = 12, .rounds = 1};
        create(&j, body);
        resume(&j, MCO_SUSPENDED);
        mco_coro *co = j.state.co;
        _mco_context *context = co->context;
        if (scenario == 2) co->stack_base = (void *)(context->saved_c_sp + 16);
        else context->stack_region.limit = (char *)context->stack_region.start - 1;
        resume(&j, MCO_DEAD);
        probe_failure(__LINE__);
    }
    if (scenario == 4) {
        job j = {0};
        create(&j, deep_body);
        resume(&j, MCO_SUSPENDED);
        if (GDCC_WEB_CORO_ASYNCIFY_BYTES == 1024u) probe_failure(__LINE__);
        resume(&j, MCO_DEAD);
        finish(&j);
        return;
    }
    if (scenario == 5) {
        job j = {0};
        create(&j, stack_guard_body);
        resume(&j, MCO_DEAD);
        probe_failure(__LINE__);
        return;
    }
    if (scenario == 6) {
        job j = {0};
        create(&j, buffer_guard_body);
        resume(&j, MCO_DEAD);
        probe_failure(__LINE__);
        return;
    }
    job immediate = {.seed = 42};
    create(&immediate, body);
    resume(&immediate, MCO_DEAD);
    finish(&immediate);
    interleave();
    nested();
    cancel();
}

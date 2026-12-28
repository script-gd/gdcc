const assert = require('node:assert/strict');
const fs = require('node:fs');
const [, , wasm, bytes, stackKiB, asyncifyKiB] = process.argv;
const moduleUnderTest = new WebAssembly.Module(fs.readFileSync(wasm));
for (const entry of WebAssembly.Module.imports(moduleUnderTest)) {
    assert.notEqual(entry.module, 'asyncify', entry.name);
}

function run(scenario, failure) {
    const memory = new WebAssembly.Memory({initial: 128});
    const sp = new WebAssembly.Global({value: 'i32', mutable: true}, 2 << 20);
    const view = new Uint8Array(memory.buffer);
    const text = address => Buffer.from(view.subarray(address, view.indexOf(0, address))).toString();
    const live = new Set();
    let next = 3 << 20;
    let error, instance;
    const env = {
        memory, __stack_pointer: sp, __memory_base: 1024, __table_base: 1,
        __indirect_function_table: new WebAssembly.Table({initial: 1024, element: 'anyfunc'}),
        emscripten_stack_get_current: () => sp.value,
        _emscripten_stack_restore: value => { sp.value = value; },
        probe_failure: line => assert.fail(`wasm_minicoro_probe.c:${line}, scenario ${scenario}`),
        probe_asyncify_state: () => instance.exports.asyncify_get_state(),
        probe_error: address => {
            // The diagnostic must run on the caller's stack, below the coroutine allocations.
            assert.ok(sp.value <= (2 << 20));
            error = text(address);
        },
        snprintf: (out, capacity, format, args) => {
            const value = new DataView(memory.buffer).getUint32(args, true);
            const message = Buffer.from(text(format).replace('%u', String(value)) + '\0');
            assert.ok(message.length <= capacity);
            view.set(message, out);
            return message.length - 1;
        },
        calloc: (n, size) => {
            assert.equal(n * (size >>> 0), Number(bytes));
            if (scenario === 1) return 0;
            const address = next;
            next += n * size;
            assert.ok(next < view.length);
            live.add(address);
            return address;
        },
        free: ptr => assert.ok(live.delete(ptr)),
        puts: ptr => console.log(text(ptr)),
        fprintf: () => assert.fail('unexpected binding error'),
        vsnprintf: () => assert.fail('unexpected binding error'),
        __assert_fail: ptr => assert.fail(text(ptr)),
    };
    instance = new WebAssembly.Instance(moduleUnderTest, {
        env, 'GOT.mem': {stderr: new WebAssembly.Global({value: 'i32', mutable: true}, 512)},
    });
    const api = instance.exports;
    api.__wasm_apply_data_relocs?.();
    api.__wasm_call_ctors?.();
    assert.equal(api.probe_size() >>> 0, Number(bytes));
    if (scenario < 0) return;
    const caller = sp.value;
    if (failure) {
        assert.throws(() => api.probe_run(scenario), WebAssembly.RuntimeError);
        assert.equal(error, failure);
    } else {
        api.probe_run(scenario);
        assert.equal(error, undefined);
        assert.equal(sp.value, caller);
        assert.equal(api.asyncify_get_state(), 0);
        assert.equal(live.size, 0);
    }
}

if (Number(bytes) > 1 << 20) {
    run(-1);
    console.log('size only');
} else {
    run(0);
    run(1);
    const stackError = `Web coroutine C stack exhausted (${stackKiB} KiB); increase gdcc/build/web_coro_stack_kib and rebuild`;
    run(2, stackError);
    const overflow = `Web coroutine Asyncify buffer exhausted (${asyncifyKiB} KiB); increase gdcc/build/web_coro_asyncify_kib and rebuild`;
    run(3, overflow);
    // A separate memory with a single allocation leaves the bytes after its limit unused.
    run(4, Number(asyncifyKiB) === 1 ? overflow : undefined);
    run(5, stackError);
    run(6, overflow);
    console.log('switch, cancel, OOM, bounds, guards and deep yield passed');
}

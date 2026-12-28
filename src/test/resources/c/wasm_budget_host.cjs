const assert = require('node:assert/strict');
const fs = require('node:fs');
const [, , file, stackKiB, asyncifyKiB, allocation] = process.argv;
const moduleUnderTest = new WebAssembly.Module(fs.readFileSync(file));
const memory = new WebAssembly.Memory({initial: 128});
const sp = new WebAssembly.Global({value: 'i32', mutable: true}, 2 << 20);
const env = {
    memory, __stack_pointer: sp, __memory_base: 1024, __table_base: 1,
    __indirect_function_table: new WebAssembly.Table({initial: 4096, element: 'anyfunc'}),
    emscripten_stack_get_current: () => sp.value,
    _emscripten_stack_restore: value => { sp.value = value; },
    calloc: (count, size) => {
        assert.equal(count * size, Number(allocation));
        return 3 << 20;
    }
};
for (const entry of WebAssembly.Module.imports(moduleUnderTest)) {
    if (entry.kind === 'function' && !(entry.name in env)) {
        env[entry.name] = () => assert.fail(`unexpected call: ${entry.name}`);
    }
}
const {exports: api} = new WebAssembly.Instance(moduleUnderTest, {
    env, 'GOT.mem': {stderr: new WebAssembly.Global({value: 'i32', mutable: true}, 512)}
});
api.__wasm_apply_data_relocs?.();
api.__wasm_call_ctors?.();
const region = api.probe_budget();
const top = Number(region >> 32n);
const stack = Number(region & 0xffffffffn);
assert.equal(stack, Number(stackKiB) * 1024);
// The allocation starts zeroed. Asyncify grows up from the C stack top to the upper guard.
const bytes = new Uint8Array(memory.buffer);
const highGuard = bytes.indexOf(0xa5, top);
assert.equal(highGuard - top, Number(asyncifyKiB) * 1024);
for (const start of [top - stack - 16, highGuard]) {
    assert.deepEqual(bytes.slice(start, start + 16), new Uint8Array(16).fill(0xa5));
}

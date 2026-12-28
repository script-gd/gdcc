// This runs only in a fresh measurement page. The original exported files stay intact.
(() => {
    const {Module, Instance} = WebAssembly;
    const stack = 256 * 1024, buffer = 16 * 1024;
    const fault = '__FAULT__';

    // A nested helper reserves 4 KiB on top of the caller's 4 KiB, then both
    // restore their SP. Sampling only on return would report zero, not 8 KiB.
    const reserve = [0x23, 0, 0x41, 0x80, 0x20, 0x6b, 0x24, 0];
    const release = [0x23, 0, 0x41, 0x80, 0x20, 0x6a, 0x24, 0];
    const fixture = Uint8Array.of(0, 97, 115, 109, 1, 0, 0, 0,
        1, 4, 1, 0x60, 0, 0, 3, 3, 2, 0, 0,
        6, 6, 1, 0x7f, 1, 0x41, 0, 0x0b,
        7, 25, 2, 15, ...new TextEncoder().encode('__stack_pointer'), 3, 0, 3, 114, 117, 110, 0, 0,
        10, 41, 2, 20, 0, ...reserve, 0x10, 1, ...release, 0x0b,
        18, 0, ...reserve, ...release, 0x0b);
    const self = new Instance(new Module(instrument(fixture, [], 'low'))).exports;
    self.__stack_pointer.value = 65536;
    self.run();
    if (self.__stack_pointer.value !== 65536 || self.low.value !== 65536 - 8192) {
        throw Error('Stack self-check failed');
    }

    const lows = [], active = [], suspended = new Map();
    const log = console.log.bind(console);
    let current, measured;
    console.log = (...args) => {
        const line = String(args[0]);
        if (line.startsWith('GDCC_BEGIN ')) {
            current = line.slice(11);
            measured = {stack: 0, buffer: 0, exits: 0};
        }
        if (line.startsWith('GDCC_END ')) {
            if (lows.length !== 3 || active.length || !measured.exits || current !== line.slice(9)) {
                throw Error('Missing coroutine samples for ' + line);
            }
            log('GDCC_BYTES ' + current + ' ' + measured.stack + ' ' + measured.buffer + ' ' + measured.exits);
            current = null;
        }
        log(...args);
    };

    function observe(env) {
        const restore = env._emscripten_stack_restore;
        const memory = env.memory, sp = env.__stack_pointer;
        function switchStack(next) {
            const u32 = new Uint32Array(memory.buffer);
            const running = active.at(-1);
            if (running) {
                const min = Math.min(sp.value >>> 0, ...lows.map(g => g.value >>> 0));
                measured.stack = Math.max(measured.stack, running.top - min);
            }
            if (running && next === running.caller) {
                const {top, ctx} = active.pop();
                const cursor = u32[ctx + 1];
                if (!current || cursor < top || cursor > top + buffer || u32[ctx + 3] !== sp.value) {
                    throw Error('Invalid coroutine exit');
                }
                measured.buffer = Math.max(measured.buffer, cursor - top);
                measured.exits++;
                if (sp.value !== top) suspended.set(sp.value, top);
                // Force a boundary error on the caller stack, before the runtime's
                // own checks. Never write outside either allocation.
                if (fault === 'stack') u32[ctx + 3] = top - stack - 4;
                if (fault === 'buffer') u32[ctx + 1] = top + buffer + 4;
            } else {
                const top = suspended.get(next) ?? next;
                suspended.delete(next);
                // wasm32 _mco_context precedes 1024 bytes of storage and the low guard.
                const ctx = (top - stack - 16 - 1024 - 16) >>> 2;
                if (u32[ctx + 2] !== top + buffer || u32[ctx + 3] !== next) {
                    throw Error('Unexpected minicoro layout or budget: ' + next);
                }
                active.push({caller: sp.value, top, ctx});
            }
            restore(next);
            for (const g of lows) g.value = -1;
        }
        return new Proxy(env, {
            get(target, key) {
                return key === '_emscripten_stack_restore' ? switchStack : target[key];
            }
        });
    }

    // Chromium disallows synchronous compilation and instantiation of the engine
    // module (> 8 MiB) on the main thread. Keep both stages asynchronous.
    const instantiate = WebAssembly.instantiate.bind(WebAssembly);
    WebAssembly.instantiateStreaming = async (response, imports) =>
        WebAssembly.instantiate(await (await response).arrayBuffer(), imports);
    WebAssembly.instantiate = async (bytes, imports) => {
        if (bytes instanceof Module) return instantiate(bytes, imports);
        const original = await WebAssembly.compile(bytes);
        const label = '__gdcc_low_' + lows.length;
        const globals = Module.imports(original).filter(i => i.kind === 'global');
        const module = await WebAssembly.compile(instrument(new Uint8Array(bytes), globals, label));
        if (Module.exports(original).some(e => e.name === 'gdextension_entry')) {
            imports = {...imports, env: observe(imports.env)};
        }
        const instance = await instantiate(module, imports);
        lows.push(instance.exports[label]);
        return {instance, module};
    };
})();

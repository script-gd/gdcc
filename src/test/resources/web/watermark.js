// Append a private low-water global. Existing indices, stack traffic, and function
// signatures stay unchanged. All three Wasm modules write the shared stack pointer.
function instrument(bytes, globals, name) {
    const uleb = n => n < 128 ? [n] : [(n & 127) | 128, ...uleb(n >>> 7)];
    const output = new Uint8Array(2 * bytes.length + 256);
    let pos = 8, written = 0;
    const put = data => {
        output.set(data, written);
        written += data.length;
    };
    function read() {
        let n = 0, shift = 0;
        do {
            n |= (bytes[pos] & 127) << shift;
            shift += 7;
        } while (bytes[pos++] & 128);
        return n >>> 0;
    }
    // Wasm permits non-minimal five-byte u32s. Reserve the length before rewriting
    // nested bodies to avoid copying the large engine module for each function.
    function vector(body) {
        const offset = written;
        written += 5;
        body();
        let n = written - offset - 5;
        for (let i = 0; i < 4; i++, n >>>= 7) output[offset + i] = n | 128;
        output[offset + 4] = n;
    }
    let sp = globals.findIndex(g => g.name === '__stack_pointer');
    let low = -1;
    function appendGlobal(count, end) {
        low = globals.length + count;
        put([6]);
        vector(() => {
            put(uleb(count + 1));
            put(bytes.subarray(pos, end));
            put([0x7f, 1, 0x41, 0x7f, 0x0b]); // mutable i32, initially UINT32_MAX
        });
    }
    function exports(end) {
        const count = read(), start = pos, decoder = new TextDecoder();
        for (let i = 0; i < count; i++) {
            const length = read();
            const key = decoder.decode(bytes.subarray(pos, pos + length));
            pos += length;
            const kind = bytes[pos++], index = read();
            if (kind === 3 && key === '__stack_pointer') sp = index;
        }
        const label = new TextEncoder().encode(name);
        put([7]);
        vector(() => {
            put(uleb(count + 1));
            put(bytes.subarray(start, end));
            put([...uleb(label.length), ...label, 3, ...uleb(low)]);
        });
    }
    // Consume immediates rather than searching for opcode bytes inside constants.
    // Unsupported instruction sets fail closed instead of silently omitting samples.
    function instruction(op) {
        if (op === 0x24) return read() === sp;
        if (op === 0x0e) {
            for (let n = read() + 1; n > 0; n--) read();
        } else if ((op >= 2 && op <= 4) || (op >= 6 && op <= 9) || [12, 13, 16, 18, 24].includes(op) ||
                   (op >= 0x20 && op <= 0x26) || (op >= 0x3f && op <= 0x42) || op === 0xd0 || op === 0xd2) {
            read();
        } else if (op === 0x11 || op === 0x13 || (op >= 0x28 && op <= 0x3e)) {
            read(); read();
        } else if (op === 0x43) {
            pos += 4;
        } else if (op === 0x44) {
            pos += 8;
        } else if (op === 0xfd) {
            const sub = read();
            if (sub < 12 || (sub >= 84 && sub <= 93)) {
                read(); read();
            }
            if (sub === 12 || sub === 13) pos += 16;
            if ((sub >= 21 && sub <= 34) || (sub >= 84 && sub <= 91)) pos++;
        } else if (op === 0xfc) {
            const sub = read();
            if (sub > 17) throw Error('Unsupported misc op: ' + sub);
            if (sub >= 8) read();
            if ([8, 10, 12, 14].includes(sub)) read();
        } else if (op > 5 && ![0x0b, 0x0f, 0x19, 0x1a, 0x1b, 0xd1].includes(op) && (op < 0x45 || op > 0xc4)) {
            throw Error('Unsupported Wasm op: ' + op.toString(16));
        }
        return false;
    }
    let writes = 0;
    function code(end) {
        if (sp < 0 || low < 0) throw Error('Missing stack pointer');
        const sample = [0x23, ...uleb(sp), 0x23, ...uleb(low), 0x49, 0x04, 0x40,
                        0x23, ...uleb(sp), 0x24, ...uleb(low), 0x0b];
        const count = read();
        put(uleb(count));
        for (let index = 0; index < count; index++) {
            const length = read(), limit = pos + length;
            let start = pos;
            for (let n = read(); n > 0; n--) {
                read();
                pos++;
            }
            vector(() => {
                while (pos < limit) {
                    if (instruction(bytes[pos++])) {
                        put(bytes.subarray(start, pos));
                        put(sample);
                        writes++;
                        start = pos;
                    }
                }
                put(bytes.subarray(start, pos));
            });
            if (pos !== limit) throw Error('Malformed function ' + index);
        }
        if (pos !== end || !writes) throw Error('Missing stack assignments');
    }
    put(bytes.subarray(0, 8));
    while (pos < bytes.length) {
        const start = pos, id = bytes[pos++], size = read(), end = pos + size;
        if (id === 6) {
            appendGlobal(read(), end);
        } else if (id === 7) {
            if (low < 0) appendGlobal(0, pos);
            exports(end);
        } else if (id === 10) {
            put([10]);
            vector(() => code(end));
        } else {
            put(bytes.subarray(start, end));
        }
        pos = end;
    }
    return output.subarray(0, written);
}

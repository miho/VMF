import { requireValidText } from "./wire-json.js";

// Only the standard UTF-8 APIs are needed. Do not require Node or DOM typings from model consumers.
declare const TextEncoder: new () => { encode(value: string): Uint8Array };
declare const TextDecoder: new (label: string, options: { fatal: boolean; ignoreBOM: boolean }) =>
    { decode(value: Uint8Array): string };
const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true });

export const VARINT = 0, WIDE = 1, BLOCK = 2, WORD = 5;
export const REF = 2045, ID = 2046, CLEARED = 2047;

export function requireWire(ok: unknown, detail: string): asserts ok {
    if (!ok) throw new TypeError(detail);
}

export function encoding(kind: string): number {
    switch (kind) {
        case "boolean": case "char": case "int8": case "int16": case "int32": case "int64": return VARINT;
        case "float32": return WORD;
        case "float64": return WIDE;
        default: return kind.startsWith("enum:") ? VARINT : BLOCK;
    }
}

export class Output {
    private bytes: Uint8Array;
    private view: DataView;
    private length = 0;

    constructor(private readonly limit: number, private readonly depth: number) {
        this.bytes = new Uint8Array(Math.min(limit, 64));
        this.view = new DataView(this.bytes.buffer);
    }

    child(message = true): Output {
        requireWire(!message || this.depth > 1, "Protobuf depth limit exceeded");
        return new Output(this.limit - this.length, message ? this.depth - 1 : this.depth);
    }

    result(): Uint8Array { return this.bytes.subarray(0, this.length); }

    private reserve(count: number): number {
        const pos = this.length;
        requireWire(count <= this.limit - pos, "Protobuf size limit exceeded");
        this.length += count;
        if (this.length > this.bytes.length) {
            const next = new Uint8Array(Math.min(this.limit, Math.max(this.length, this.bytes.length * 2)));
            next.set(this.bytes);
            this.bytes = next;
            this.view = new DataView(next.buffer);
        }
        return pos;
    }

    // Shift the two unsigned words together. No conversion of a 64-bit value to a JS number.
    private words(low: number, high: number): void {
        while (high || low > 127) {
            const pos = this.reserve(1);
            this.bytes[pos] = (low & 127) | 128;
            low = ((low >>> 7) | (high << 25)) >>> 0;
            high >>>= 7;
        }
        const pos = this.reserve(1);
        this.bytes[pos] = low;
    }

    uint(value: number): void {
        requireWire(Number.isInteger(value) && value >= 0 && value <= 0xffffffff, "Expected uint32");
        this.words(value, 0);
    }

    int32(value: number): void { this.words(value >>> 0, value < 0 ? 0xffffffff : 0); }

    signed(value: bigint, zigzag = false): void {
        requireWire(typeof value === "bigint" && value >= -(1n << 63n) && value < 1n << 63n, "Expected int64");
        const lo = Number(value & 0xffffffffn), hi = Number((value >> 32n) & 0xffffffffn);
        if (zigzag) {
            const sign = hi >> 31;
            this.words(((lo << 1) ^ sign) >>> 0, (((hi << 1) | (lo >>> 31)) ^ sign) >>> 0);
        } else this.words(lo, hi);
    }

    tag(number: number, wire: number): void { this.uint(number * 8 + wire); }

    fixed32(bits: number): void {
        const pos = this.reserve(4);
        this.view.setUint32(pos, bits, true);
    }

    fixed64(bits: bigint): void {
        const pos = this.reserve(8);
        this.view.setBigUint64(pos, bits, true);
    }

    real(value: number, width: 4 | 8): void {
        if (Number.isNaN(value)) {
            if (width === 4) this.fixed32(0x7fc00000);
            else this.fixed64(0x7ff8000000000000n);
        } else {
            const pos = this.reserve(width);
            if (width === 4) this.view.setFloat32(pos, value, true);
            else this.view.setFloat64(pos, value, true);
        }
    }

    private block(data: Uint8Array): void {
        this.uint(data.length);
        const pos = this.reserve(data.length);
        this.bytes.set(data, pos);
    }

    text(value: unknown): void {
        requireWire(typeof value === "string", "Expected Protobuf string");
        requireWire(value.length <= this.limit - this.length, "Protobuf size limit exceeded");
        requireValidText(value, "$");
        this.block(encoder.encode(value));
    }

    message(tag: number, nested: Output): void {
        this.tag(tag, BLOCK);
        this.block(nested.result());
    }
}

export class Input {
    private readonly view: DataView;
    private pos = 0;
    private high = 0;

    constructor(private readonly data: Uint8Array, private readonly depth: number) {
        this.view = new DataView(data.buffer, data.byteOffset, data.byteLength);
    }

    get more(): boolean { return this.pos < this.data.length; }
    get first(): boolean { return this.pos === 0; }

    private take(count: number): number {
        requireWire(count <= this.data.length - this.pos, "Truncated Protobuf field");
        const pos = this.pos;
        this.pos += count;
        return pos;
    }

    private words(): number {
        let low = 0, high = 0;
        for (let shift = 0; shift < 64; shift += 7) {
            requireWire(this.more, "Truncated varint");
            const byte = this.data[this.pos++];
            requireWire(shift < 63 || byte <= 1, "Varint overflow");
            if (shift < 32) low |= (byte & 127) << shift;
            if (shift === 28) high |= (byte & 127) >>> 4;
            if (shift > 32) high |= (byte & 127) << (shift - 32);
            if (byte < 128) {
                this.high = high;
                return low;
            }
        }
        throw new TypeError("Invalid varint");
    }

    uint(): number {
        const low = this.words();
        requireWire(this.high === 0, "Unsigned varint exceeds uint32");
        return low >>> 0;
    }

    int32(): number {
        const low = this.words();
        requireWire(this.high === low >> 31, "Signed varint exceeds int32");
        return low;
    }

    flag(): boolean { return this.words() !== 0 || this.high !== 0; }

    signed(zigzag = false): bigint {
        let low = this.words(), high = this.high;
        if (zigzag) {
            const sign = -(low & 1);
            low = ((low >>> 1) | (high << 31)) ^ sign;
            high = (high >>> 1) ^ sign;
        }
        return (BigInt(high) << 32n) | BigInt(low >>> 0);
    }

    tag(): [number, number] {
        const value = this.uint(), wire = value & 7;
        requireWire(value >= 8 && (wire === VARINT || wire === BLOCK || wire === WIDE || wire === WORD),
            "Invalid Protobuf tag");
        return [value >>> 3, wire];
    }

    fixed32(): number { return this.view.getUint32(this.take(4), true); }
    fixed64(): bigint { return this.view.getBigUint64(this.take(8), true); }
    real(width: 4 | 8): number {
        return width === 4 ? this.view.getFloat32(this.take(4), true) : this.view.getFloat64(this.take(8), true);
    }

    private block(): Uint8Array {
        const offset = this.take(this.uint());
        return this.data.subarray(offset, this.pos);
    }

    text(): string { return decoder.decode(this.block()); }

    child(message = true): Input {
        requireWire(!message || this.depth > 1, "Protobuf depth limit exceeded");
        return new Input(this.block(), message ? this.depth - 1 : this.depth);
    }

    skip(wire: number): void {
        if (wire === VARINT) this.words();
        else this.take(wire === BLOCK ? this.uint() : wire === WORD ? 4 : 8);
    }
}

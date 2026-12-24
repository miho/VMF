export type Value = { kind: string; text: string | null };
export type Entry = ({ key: string } | { typedKey: Value }) & { value: Value };
export type Definition = {
    id: string; type: string; properties: Record<string, Value[]>;
    mapProperties?: { name: string; entries: Entry[] }[];
    typedMapProperties?: { name: string; entries: Entry[] }[];
    setProperties?: { name: string; values: Value[] }[];
};
type Subject = { target: string; property: string };
export type ValueEdit = Subject & {
    kind: string; indices: number[]; before: Value[]; after: Value[]; created: Definition[];
};
export type Edit = ValueEdit
    | Subject & { kind: "MAP_EDIT" | "TYPED_MAP_EDIT"; beforeEntries: Entry[]; afterEntries: Entry[] }
    | Subject & { kind: "SET_EDIT"; before: Value[]; after: Value[] };
export type Document = {
    format: string; version: number; model: { id: string; version: number };
    root: string; base: { checkpoint: string; sequence: number };
    transactions: { sequence: number; operations: Edit[] }[];
};

// Java's hexadecimal notation normalizes subnormals at the minimum exponent of the declared width.
export function hex(n: number, single: boolean): string {
    if (single && Number.isFinite(n)) {
        n = Math.fround(n);
        if (!Number.isFinite(n)) throw new TypeError("Float32 overflow");
    }
    if (!Number.isFinite(n)) return String(n);
    const bits = new DataView(new ArrayBuffer(8));
    bits.setFloat64(0, Math.abs(n));
    const exponent = (bits.getUint32(0) >>> 20) - 1023;
    const min = single ? -126 : -1022;
    const sub = exponent < min;
    const fraction = sub && single ? BigInt(Math.abs(n) * 2 ** 150)
        : bits.getBigUint64(0) & ((1n << 52n) - 1n);
    const digits = fraction.toString(16).padStart(sub && single ? 6 : 13, "0").replace(/0+$/, "") || "0";
    return (n < 0 || Object.is(n, -0) ? "-" : "") + (sub ? "0x0." : "0x1.") + digits
        + "p" + (n === 0 ? 0 : Math.max(exponent, min));
}

export function unhex(text: string): number {
    if (["NaN", "Infinity", "-Infinity"].includes(text)) return Number(text);
    const parts = /^(-?)0x([01])\.([a-f0-9]{1,13})p(-?\d{1,4})$/.exec(text);
    if (!parts) throw new TypeError("Invalid hexadecimal float");
    const mantissa = Number(parts[2]) + parseInt(parts[3], 16) / 16 ** parts[3].length;
    return (parts[1] ? -1 : 1) * mantissa * 2 ** Number(parts[4]);
}
